package io.github.baba983.nativedo.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import io.github.baba983.nativedo.core.session.SessionDiagnostics
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import okhttp3.Dns
import org.json.JSONObject

/**
 * Picks one Cloudflare edge address for linux.do and pins it: every covered host, native and
 * (through the tunnel) WebView alike, dials the winner, so the egress the site's challenge
 * cookie was minted from is the egress every later request presents.
 *
 * Candidates are gathered from vendor and community domains hosted on Cloudflare plus the
 * site's own answers, all resolved through the public DoH providers and accepted only when
 * every answer sits inside Cloudflare's published ranges (the anti-poisoning cut); the
 * reader's own custom nodes are read the same way, and the rest is sampled from those
 * ranges. Each candidate is raced with a plain TLS probe whose
 * inner SNI is linux.do, asking `/cdn-cgi/trace` and requiring `h=linux.do`; the fastest
 * pass wins, subject to the family preference. A persisted winner is verified with one probe
 * on the next start instead of being trusted blind.
 *
 * Races never block a lookup: they run on a background executor, and while none has produced
 * a winner the DNS delegate simply uses the caller's provider path until one lands.
 */
class EdgeNodeSelector(
    context: Context?,
    private val publicDohFactory: (DohProvider) -> Dns =
        { provider -> DoHDns.buildProviderDns(context, provider) },
    private val probeSocketFactory: SSLSocketFactory =
        SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val probeExecutor: java.util.concurrent.ExecutorService =
        Executors.newFixedThreadPool(PROBE_CONCURRENCY) { task ->
            Thread(task, "NativeDo-edge-probe").apply { isDaemon = true }
        },
) {

    /** One raced winner: the pinned address, how long its probe took, and when it was picked. */
    data class Winner(
        val ip: InetAddress,
        val latencyMs: Long,
        val atMs: Long,
        val custom: Boolean,
    ) {
        val isV6: Boolean get() = ip is Inet6Address
    }

    private val appContext: Context? = context?.applicationContext
    private val preferences = appContext?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val raceExecutor = Executors.newCachedThreadPool { task ->
        Thread(task, "NativeDo-edge-race").apply { isDaemon = true }
    }
    private val racing = AtomicBoolean(false)

    @Volatile
    var winner: Winner? = loadPersistedWinner()
        private set

    /** When the last race finished, and whether it produced a winner; drives the settings status line. */
    @Volatile
    var lastRaceFinishedAtMs: Long = 0L
        private set

    @Volatile
    var lastRaceSucceeded: Boolean = false
        private set

    fun isRacing(): Boolean = racing.get()

    private val failureLock = Any()
    private val failureTimes = mutableListOf<Long>()
    @Volatile
    private var lastManualRaceAtMs = 0L

    fun winnerIp(): InetAddress? = winner?.ip

    fun clearWinner() {
        winner = null
        synchronized(failureLock) { failureTimes.clear() }
        preferences?.edit()?.remove(KEY_WINNER)?.apply()
    }

    /** Starts a race when none is running and no winner is pinned; the lookup path never waits for it. */
    fun ensureSelectionAsync() {
        if (winner != null) {
            return
        }
        reraceInternal(manual = false)
    }

    /** The settings screen's manual re-race, rate-limited so a tap cannot storm probes. */
    fun reraceNow() {
        val now = System.currentTimeMillis()
        if (now - lastManualRaceAtMs < MANUAL_RACE_COOLDOWN_MS) {
            return
        }
        lastManualRaceAtMs = now
        reraceInternal(manual = true)
    }

    /** Verifies a persisted winner with a single probe; a dead one is dropped and re-raced. */
    fun verifyPersistedAsync() {
        val persisted = winner ?: run {
            ensureSelectionAsync()
            return
        }
        raceExecutor.submit {
            val latency = probe(persisted.ip)
            if (latency == null && winner?.ip == persisted.ip) {
                clearWinner()
                reraceInternal(manual = false)
            }
        }
    }

    /**
     * A connection failure to a covered host. Two inside a minute mean the pinned address is
     * dead on this network: drop it and race again instead of failing every request until
     * the next network change.
     */
    fun noteConnectionFailure(host: String) {
        if (!DohSettings.isCoveredHost(host) || winner == null) {
            return
        }
        val now = System.currentTimeMillis()
        val shouldRerace = synchronized(failureLock) {
            failureTimes.removeAll { now - it >= FAILURE_WINDOW_MS }
            failureTimes += now
            failureTimes.size >= FAILURE_THRESHOLD
        }
        if (shouldRerace) {
            clearWinner()
            reraceInternal(manual = false)
        }
    }

    /** Retrigger on network change: the pinned address was chosen on the previous network. */
    fun startWatching() {
        val manager = appContext?.getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                clearWinner()
            }

            override fun onAvailable(network: Network) {
                if (DohSettings.isEnabled(appContext)) {
                    ensureSelectionAsync()
                }
            }
        }
        runCatching {
            manager.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
        }
    }

    private fun reraceInternal(manual: Boolean): Boolean {
        if (!racing.compareAndSet(false, true)) {
            return false
        }
        raceExecutor.submit {
            var candidateCount = 0
            var picked: Winner? = null
            try {
                val customEntries = DohSettings.customNodes(appContext)
                val (customCandidates, allCandidates) = gatherCandidates(customEntries)
                candidateCount = allCandidates.size
                picked = race(allCandidates, customCandidates.toSet())
                if (picked != null) {
                    winner = picked
                    persistWinner(picked)
                    SessionDiagnostics.record(
                        "doh_winner_selected", 0, if (picked.isV6) 6 else 4,
                    )
                }
            } catch (error: Exception) {
                // Fall through: the failed attempt is recorded below with its candidate count.
            } finally {
                lastRaceSucceeded = picked != null
                lastRaceFinishedAtMs = System.currentTimeMillis()
                if (picked == null) {
                    // Status carries how many candidates were probed: 0 means gathering found
                    // nothing, anything above means every probe failed on this network.
                    SessionDiagnostics.record("doh_race_failed", 0, candidateCount)
                }
                racing.set(false)
            }
        }
        return true
    }

    /**
     * Custom entries first (literals inside Cloudflare's ranges, domains resolved through the
     * public providers under the same check), then vendor/community answers, then samples.
     * Returns the custom subset alongside the full capped pool.
     */
    internal fun gatherCandidates(customEntries: List<String>): Pair<List<InetAddress>, List<InetAddress>> {
        val executor = Executors.newCachedThreadPool { task ->
            Thread(task, "NativeDo-edge-gather").apply { isDaemon = true }
        }
        try {
            val custom = customEntries.flatMap { entry -> resolveEntry(entry, executor) }
            val futures = mutableListOf<Future<List<InetAddress>>>()
            // The site itself first: while DoH is on and nothing is pinned yet, every real
            // request already resolves linux.do through the chosen provider, so asking the
            // same providers for its addresses (still all-Cloudflare-checked) leaks nothing
            // new, and they are the resolver's own nearest-edge answers.
            for (domain in listOf("linux.do") + VENDOR_DOMAINS + COMMUNITY_DOMAINS) {
                futures += executor.submit<List<InetAddress>> {
                    resolveThroughPublicDoh(domain)
                }
            }
            val deadline = System.currentTimeMillis() + GATHER_BUDGET_MS
            val gathered = mutableListOf<InetAddress>()
            for (future in futures) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) {
                    break
                }
                val answers = runCatching {
                    future.get(remaining, TimeUnit.MILLISECONDS)
                }.getOrDefault(emptyList())
                if (CfRanges.allCloudflare(answers)) {
                    gathered += answers.take(MAX_PER_DOMAIN)
                }
                if (gathered.size >= MAX_CANDIDATES) {
                    break
                }
            }
            val sampled = CfRanges.sampleV4(V4_SAMPLES) + CfRanges.sampleV6(V6_SAMPLES)
            val pool = (custom + gathered + sampled).distinct().filter { CfRanges.isCloudflare(it) }
            return custom.distinct().filter { CfRanges.isCloudflare(it) } to pool.take(MAX_CANDIDATES)
        } finally {
            executor.shutdownNow()
        }
    }

    /** One custom entry: a literal (port/brackets tolerated, range-checked) or a domain via public DoH. */
    private fun resolveEntry(entry: String, executor: java.util.concurrent.ExecutorService): List<InetAddress> {
        val literal = entry.removePrefix("[").substringBefore("]").substringBefore(":")
            .takeIf { it.contains('.') || it.contains(':') }
        if (literal != null) {
            val address = runCatching { InetAddress.getByName(literal) }.getOrNull()
            // getByName on a non-literal falls back to a real lookup; only literal text counts here.
            return if (address != null && isIpLiteral(literal) && CfRanges.isCloudflare(address)) {
                listOf(address)
            } else {
                emptyList()
            }
        }
        if (!entry.matches(Regex("[A-Za-z0-9.-]+"))) {
            return emptyList()
        }
        val future = executor.submit<List<InetAddress>> { resolveThroughPublicDoh(entry) }
        val answers = runCatching {
            future.get(ENTRY_RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(emptyList())
        return if (CfRanges.allCloudflare(answers)) answers.take(MAX_PER_DOMAIN) else emptyList()
    }

    private fun isIpLiteral(text: String): Boolean =
        text.all { it.isDigit() || it == '.' || it == ':' || it.lowercaseChar() in 'a'..'f' }

    /** First all-Cloudflare answer across the public providers, raced in parallel. */
    private fun resolveThroughPublicDoh(domain: String): List<InetAddress> {
        val executor = Executors.newCachedThreadPool { task ->
            Thread(task, "NativeDo-edge-doh").apply { isDaemon = true }
        }
        try {
            val futures = DohSettings.PROVIDERS.map { provider ->
                executor.submit<List<InetAddress>> {
                    runCatching { publicDohFactory(provider).lookup(domain) }
                        .getOrDefault(emptyList())
                }
            }
            val deadline = System.currentTimeMillis() + ENTRY_RESOLVE_TIMEOUT_MS
            for (future in futures) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) {
                    break
                }
                val answers = runCatching {
                    future.get(remaining, TimeUnit.MILLISECONDS)
                }.getOrDefault(emptyList())
                if (CfRanges.allCloudflare(answers)) {
                    return answers
                }
            }
            return emptyList()
        } finally {
            executor.shutdownNow()
        }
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
        val completion = java.util.concurrent.ExecutorCompletionService<Long?>(probeExecutor)
        val probedFor = mutableMapOf<Future<Long?>, InetAddress>()
        for (candidate in candidates) {
            probedFor[completion.submit(Callable { probe(candidate) })] = candidate
        }
        val passes = mutableListOf<Pair<InetAddress, Long>>()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RACE_BUDGET_MS)
        var firstPassAtNanos = 0L
        while (probedFor.isNotEmpty()) {
            val waitNanos = deadline - System.nanoTime()
            if (waitNanos <= 0) {
                break
            }
            val graceLimit = if (firstPassAtNanos > 0L) {
                firstPassAtNanos + TimeUnit.MILLISECONDS.toNanos(RACE_GRACE_MS)
            } else {
                deadline
            }
            if (System.nanoTime() >= graceLimit) {
                break
            }
            val future = completion.poll(
                minOf(waitNanos, graceLimit - System.nanoTime()),
                TimeUnit.NANOSECONDS,
            ) ?: break
            val ip = probedFor.remove(future) ?: continue
            val latency = runCatching { future.get() }.getOrNull()
            if (latency != null) {
                if (firstPassAtNanos == 0L) {
                    firstPassAtNanos = System.nanoTime()
                }
                passes += ip to latency
            }
        }
        probedFor.keys.forEach { it.cancel(true) }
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
        )
    }

    /**
     * One probe: TCP + TLS with inner SNI linux.do to [ip]:[port], then GET /cdn-cgi/trace.
     * Passes only on a 200 whose body declares `h=linux.do`. Returns elapsed milliseconds.
     */
    internal fun probe(ip: InetAddress, port: Int = 443): Long? {
        var socket: SSLSocket? = null
        val started = System.nanoTime()
        return try {
            socket = probeSocketFactory.createSocket() as SSLSocket
            socket.soTimeout = PROBE_TIMEOUT_MS
            val parameters = socket.sslParameters
            parameters.serverNames = listOf(SNIHostName("linux.do"))
            socket.sslParameters = parameters
            socket.connect(InetSocketAddress(ip, port), PROBE_TIMEOUT_MS)
            socket.startHandshake()
            // Endpoint identification would verify against the dialed IP literal, not the SNI
            // name; verify against linux.do ourselves instead (the trace check below is the
            // stronger proof, this keeps a wrong-zone certificate from passing the handshake).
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
            val ipText = json.optString("ip")
            if (!isIpLiteral(ipText)) {
                return null
            }
            val ip = InetAddress.getByName(ipText)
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
        private const val ENTRY_RESOLVE_TIMEOUT_MS = 3_000L
        private const val MAX_CANDIDATES = 32
        private const val MAX_PER_DOMAIN = 4
        private const val V4_SAMPLES = 12
        private const val V6_SAMPLES = 8
        private const val MANUAL_RACE_COOLDOWN_MS = 10_000L
        private const val FAILURE_WINDOW_MS = 60_000L
        private const val FAILURE_THRESHOLD = 2
        private const val V6_TOLERANCE_MIN_MS = 300L

        /** Vendor domains hosted on Cloudflare; linux.do itself is never asked to public DNS. */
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
