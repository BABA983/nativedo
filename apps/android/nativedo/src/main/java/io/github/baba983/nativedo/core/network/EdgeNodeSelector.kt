package io.github.baba983.nativedo.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import io.github.baba983.nativedo.core.session.SessionDiagnostics
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * Native and tunneled WebView connections prefer the same edge. Only addresses that
 * passed the same race can serve as backups, and only on the current network.
 *
 * Candidates are gathered from vendor and community domains hosted on Cloudflare plus the
 * site's own answers, all resolved through the selected DoH provider and accepted only when
 * every answer sits inside Cloudflare's published ranges (the anti-poisoning cut); the
 * reader's own custom nodes are read the same way, and the rest is sampled from those
 * ranges. Each candidate is raced with a TLS probe whose
 * inner SNI is linux.do, asking `/cdn-cgi/trace` and requiring `h=linux.do`; the fastest
 * pass wins, subject to the family preference. A persisted winner is verified with one probe
 * on the next start instead of being trusted blind.
 *
 * Races never block a lookup: they run on a background executor, and while none has produced
 * a winner the DNS delegate simply uses the caller's provider path until one lands.
 */
class EdgeNodeSelector(
    context: Context?,
    private val publicDohFactory: (DohProvider) -> Dns = DoHDns(context)::providerDns,
    private val probeSocketFactory: SSLSocketFactory =
        SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val probeExecutor: java.util.concurrent.ExecutorService =
        Executors.newFixedThreadPool(PROBE_CONCURRENCY) { task ->
            Thread(task, "NativeDo-edge-probe").apply { isDaemon = true }
        },
    private val onWinnerChanged: () -> Unit = {},
) {

    /** One raced winner: the pinned address, how long its probe took, and when it was picked. */
    data class Winner(
        val ip: InetAddress,
        val latencyMs: Long,
        val atMs: Long,
        val custom: Boolean,
        val backups: List<InetAddress> = emptyList(),
    ) {
        val isV6: Boolean get() = ip is Inet6Address
    }

    private val appContext: Context? = context?.applicationContext
    private val preferences = appContext?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val raceExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "NativeDo-edge-race").apply { isDaemon = true }
    }
    private val gatherExecutor = Executors.newFixedThreadPool(GATHER_CONCURRENCY) { task ->
        Thread(task, "NativeDo-edge-gather").apply { isDaemon = true }
    }
    private var generation = 0L
    private var active: Future<*>? = null

    @Volatile
    private var pinned = if (DohSettings.edgeEnabled(appContext)) loadPersistedWinner() else null
    val winner: Winner? get() = if (DohSettings.edgeEnabled(appContext)) pinned else null

    @Synchronized
    fun isRacing(): Boolean = active != null

    private val failureTimes = mutableListOf<Long>()
    private var lastManualRaceAtMs = 0L

    fun winnerIp(): InetAddress? = winner?.ip

    /** Invalidate even a probe that cannot be interrupted while inside the TLS stack. */
    @Synchronized
    fun reset() {
        generation++
        active?.cancel(true)
        active = null
        val changed = pinned != null
        pinned = null
        failureTimes.clear()
        lastManualRaceAtMs = 0L
        preferences?.edit()?.remove(KEY_WINNER)?.apply()
        ensureSelectionAsync()
        if (changed) onWinnerChanged()
    }

    /** Starts a race when none is running and no winner is pinned; the lookup path never waits for it. */
    @Synchronized
    fun ensureSelectionAsync() {
        if (pinned == null) reraceInternal()
    }

    /** The settings screen's manual re-race, rate-limited so a tap cannot storm probes. */
    @Synchronized
    fun reraceNow(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastManualRaceAtMs < MANUAL_RACE_COOLDOWN_MS || !reraceInternal()) return false
        lastManualRaceAtMs = now
        return true
    }

    /** Verifies a persisted winner with a single probe; a dead one is dropped and re-raced. */
    @Synchronized
    fun verifyPersistedAsync() {
        if (!DohSettings.edgeEnabled(appContext) || active != null) return
        val persisted = pinned ?: return ensureSelectionAsync()
        val token = generation
        active = raceExecutor.submit {
            val latency = probe(persisted.ip)
            synchronized(this) {
                if (token == generation) {
                    active = null
                    if (latency == null) reset()
                }
            }
        }
    }

    /**
     * A connection failure to a covered host. Two inside a minute mean the pinned address is
     * dead on this network: drop it and race again instead of failing every request until
     * the next network change.
     */
    @Synchronized
    fun noteConnectionFailure(host: String) {
        if (!DohSettings.isCoveredHost(host) || winner == null) {
            return
        }
        val now = System.currentTimeMillis()
        failureTimes.removeAll { now - it >= FAILURE_WINDOW_MS }
        failureTimes += now
        if (failureTimes.size >= FAILURE_THRESHOLD) {
            SessionDiagnostics.record("doh_pin_failed", 0, accepted = false)
            reset()
        }
    }

    /** Retrigger on network change: the pinned address was chosen on the previous network. */
    fun startWatching() {
        val manager = appContext?.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            // Registration immediately reports the current network, not a change.
            private var current = runCatching { manager.activeNetwork }.getOrNull()

            override fun onLost(network: Network) {
                if (network != current) return
                current = null
                reset()
            }

            override fun onAvailable(network: Network) {
                if (network == current) return
                current = network
                reset()
            }
        }
        runCatching {
            manager.registerDefaultNetworkCallback(callback)
        }
    }

    private fun reraceInternal(): Boolean {
        if (!DohSettings.edgeEnabled(appContext) || active != null) return false
        val token = generation
        active = raceExecutor.submit {
            var candidateCount = 0
            val picked = try {
                val customEntries = DohSettings.customNodes(appContext)
                val (customCandidates, allCandidates) = gatherCandidates(customEntries)
                if (Thread.currentThread().isInterrupted || !DohSettings.edgeEnabled(appContext)) {
                    throw InterruptedException()
                }
                candidateCount = allCandidates.size
                race(allCandidates, customCandidates.toSet())
            } catch (error: Exception) {
                null
            }
            synchronized(this) {
                if (token != generation) return@synchronized
                active = null
                if (!DohSettings.edgeEnabled(appContext)) return@synchronized
                if (picked != null) {
                    val changed = pinned?.ip != picked.ip
                    pinned = picked
                    persistWinner(picked)
                    if (changed) {
                        failureTimes.clear()
                        onWinnerChanged()
                    }
                    SessionDiagnostics.record(
                        "doh_winner_selected", 0, if (picked.isV6) 6 else 4,
                    )
                } else {
                    // The deadline can expire before every candidate has been probed.
                    SessionDiagnostics.record("doh_race_failed", 0, candidateCount, accepted = false)
                }
            }
        }
        return true
    }

    /**
     * Custom entries first (literals inside Cloudflare's ranges, domains resolved through the
     * selected provider under the same check), then vendor/community answers, then samples.
     * Returns the custom subset alongside the full capped pool.
     */
    internal fun gatherCandidates(customEntries: List<String>): Pair<List<InetAddress>, List<InetAddress>> {
        val custom = linkedSetOf<InetAddress>()
        val domains = linkedSetOf<String>()
        for (entry in customEntries.take(DohSettings.MAX_CUSTOM_NODES)) {
            if (!NODE_ENTRY.matches(entry)) continue
            // HttpUrl validates and normalizes IPv6 without resolving host names.
            val authority = if (!entry.startsWith('[') && entry.count { it == ':' } > 1) "[$entry]" else entry
            val host = "https://$authority".toHttpUrlOrNull()?.host ?: continue
            if (':' in host || host.all { it.isDigit() || it == '.' }) {
                literalAddress(host)?.takeIf { CfRanges.isCloudflare(it) }?.let { custom.add(it) }
            } else {
                domains.add(host)
            }
        }
        val dns = publicDohFactory(DohSettings.provider(appContext))
        val completion = ExecutorCompletionService<List<InetAddress>>(gatherExecutor)
        val pending = mutableMapOf<Future<List<InetAddress>>, String>()
        val gathered = linkedSetOf<InetAddress>()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(GATHER_BUDGET_MS)
        try {
            for (domain in domains + "linux.do" + VENDOR_DOMAINS + COMMUNITY_DOMAINS) {
                pending[completion.submit(Callable { dns.lookup(DohSettings.queryName(domain)) })] = domain
            }
            while (pending.isNotEmpty()) {
                val future = completion.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
                val domain = pending.remove(future) ?: continue
                val answers = runCatching { future.get() }.getOrNull() ?: continue
                if (!CfRanges.allCloudflare(answers)) continue
                val target = if (domain in domains) custom else gathered
                target.addAll(answers.take(MAX_PER_DOMAIN))
            }
        } finally {
            pending.keys.forEach { it.cancel(true) }
        }
        val pool = custom + gathered + CfRanges.sampleV4(V4_SAMPLES) + CfRanges.sampleV6(V6_SAMPLES)
        return custom.toList() to pool.take(MAX_CANDIDATES)
    }

    /** Never let getByName fall through to system DNS, even for malformed stored entries. */
    private fun literalAddress(host: String): InetAddress? {
        if (':' in host) {
            val numeric = "https://[$host]".toHttpUrlOrNull()?.host ?: return null
            if (':' !in numeric) return null
            return InetAddress.getByName(numeric)
        }
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = parts.map { part ->
            part.toIntOrNull()?.takeIf { it in 0..255 }?.toByte() ?: return null
        }
        return InetAddress.getByAddress(bytes.toByteArray())
    }

    /**
     * Races every candidate (bounded concurrency and wall-clock budget) and picks the fastest
     * pass under the family preference. When any custom candidate passes, only customs win.
     */
    internal fun race(
        candidates: List<InetAddress>,
        customs: Set<InetAddress>,
    ): Winner? {
        if (candidates.isEmpty()) {
            return null
        }
        val completion = ExecutorCompletionService<Long?>(probeExecutor)
        val probedFor = mutableMapOf<Future<Long?>, InetAddress>()
        for (candidate in candidates) {
            probedFor[completion.submit(Callable { probe(candidate) })] = candidate
        }
        val passes = mutableListOf<Pair<InetAddress, Long>>()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RACE_BUDGET_MS)
        var limit = deadline
        try {
            while (probedFor.isNotEmpty()) {
                val remaining = limit - System.nanoTime()
                if (remaining <= 0) break
                val future = completion.poll(remaining, TimeUnit.NANOSECONDS) ?: break
                val ip = probedFor.remove(future) ?: continue
                val latency = runCatching { future.get() }.getOrNull() ?: continue
                if (passes.isEmpty()) {
                    limit = minOf(deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RACE_GRACE_MS))
                }
                passes += ip to latency
            }
        } finally {
            probedFor.keys.forEach { it.cancel(true) }
        }
        if (passes.isEmpty()) {
            return null
        }
        val customPasses = passes.filter { it.first in customs }
        val pool = if (customPasses.isNotEmpty()) customPasses else passes
        val bestV4 = pool.filter { it.first !is Inet6Address }.minByOrNull { it.second }
        val bestV6 = pool.filter { it.first is Inet6Address }.minByOrNull { it.second }
        val picked = when (DohSettings.family(appContext)) {
            DohSettings.FAMILY_V4 -> bestV4 ?: bestV6
            DohSettings.FAMILY_V6 -> bestV6 ?: bestV4
            else -> {
                val v6Viable = bestV6 != null && CfRanges.localFamilySupport().second &&
                    !(bestV4 != null &&
                        bestV6.second > bestV4.second * 2 && bestV6.second - bestV4.second >= V6_TOLERANCE_MIN_MS)
                if (v6Viable) bestV6 else bestV4 ?: bestV6
            }
        } ?: return null
        return Winner(
            ip = picked.first,
            latencyMs = picked.second,
            atMs = System.currentTimeMillis(),
            custom = picked.first in customs,
            backups = pool.sortedBy { it.second }.map { it.first }.filterNot { it == picked.first }.take(2),
        )
    }

    /**
     * One probe: TCP + TLS with inner SNI linux.do to [ip]:[port], then GET /cdn-cgi/trace.
     * Passes only on a 200 whose body declares `h=linux.do`. Returns elapsed milliseconds.
     */
    internal fun probe(ip: InetAddress, port: Int = 443): Long? {
        val raw = Socket()
        var socket: SSLSocket? = null
        val started = System.nanoTime()
        return try {
            raw.connect(InetSocketAddress(ip, port), PROBE_TIMEOUT_MS)
            socket = probeSocketFactory.createSocket(raw, "linux.do", port, true) as SSLSocket
            socket.soTimeout = PROBE_TIMEOUT_MS
            socket.startHandshake()
            val hostnameVerifier = javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier()
            if (!hostnameVerifier.verify("linux.do", socket.session)) {
                return null
            }
            val request = "GET /cdn-cgi/trace HTTP/1.1\r\n" +
                "Host: linux.do\r\nConnection: close\r\nUser-Agent: NativeDo-EdgeProbe\r\n\r\n"
            socket.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            socket.outputStream.flush()
            // Headers and body need not arrive in one read; accumulate until the peer closes
            // (we asked for Connection: close) or the buffer fills.
            val buffer = ByteArray(2048)
            var readTotal = 0
            try {
                while (readTotal < buffer.size) {
                    val read = socket.inputStream.read(buffer, readTotal, buffer.size - readTotal)
                    if (read < 0) {
                        break
                    }
                    readTotal += read
                }
            } catch (error: java.net.SocketTimeoutException) {
                // Whatever arrived before the deadline is the answer we judge on.
            }
            if (readTotal <= 0) {
                null
            } else {
                val text = String(buffer, 0, readTotal, Charsets.US_ASCII)
                val statusOk = text.startsWith("HTTP/1.1 200") || text.startsWith("HTTP/1.0 200")
                val hostOk = text.lineSequence().any { it.trimEnd('\r') == "h=linux.do" }
                if (statusOk && hostOk) {
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                } else {
                    null
                }
            }
        } catch (error: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
            runCatching { raw.close() }
        }
    }

    private fun persistWinner(winner: Winner) {
        preferences?.edit()?.putString(
            KEY_WINNER,
            JSONObject()
                .put("ip", winner.ip.hostAddress)
                .put("latency", winner.latencyMs)
                .put("at", winner.atMs)
                .put("custom", winner.custom)
                .toString(),
        )?.apply()
    }

    private fun loadPersistedWinner(): Winner? {
        val stored = preferences?.getString(KEY_WINNER, null) ?: return null
        return runCatching {
            val json = JSONObject(stored)
            val ip = literalAddress(json.optString("ip")) ?: return null
            if (!CfRanges.isCloudflare(ip)) {
                return null
            }
            Winner(
                ip = ip,
                latencyMs = json.optLong("latency"),
                atMs = json.optLong("at"),
                custom = json.optBoolean("custom"),
            )
        }.getOrNull()
    }

    companion object {
        private const val PREFERENCES = "nativedo_edge"
        private const val KEY_WINNER = "winner"
        private const val PROBE_CONCURRENCY = 8
        private const val PROBE_TIMEOUT_MS = 2_000
        private const val RACE_BUDGET_MS = 4_000L
        private const val RACE_GRACE_MS = 400L
        private const val GATHER_BUDGET_MS = 4_500L
        private const val GATHER_CONCURRENCY = 4
        private val NODE_ENTRY = Regex("[A-Za-z0-9.:\\[\\]-]+")
        private const val MAX_CANDIDATES = 32
        private const val MAX_PER_DOMAIN = 4
        private const val V4_SAMPLES = 12
        private const val V6_SAMPLES = 8
        private const val MANUAL_RACE_COOLDOWN_MS = 10_000L
        private const val FAILURE_WINDOW_MS = 60_000L
        private const val FAILURE_THRESHOLD = 2
        private const val V6_TOLERANCE_MIN_MS = 300L

        /** Vendor domains hosted on Cloudflare. */
        private val VENDOR_DOMAINS = listOf(
            "www.visa.com.hk", "www.visa.com.sg", "www.visa.com.tw",
            "openai.com", "www.shopify.com", "www.digitalocean.com",
            "www.udemy.com", "icook.tw", "japan.com",
        )
        private val COMMUNITY_DOMAINS = listOf(
            "cf.090227.xyz", "skk.moe", "cloudflare.182682.xyz", "cf.877774.xyz",
        )
    }
}
