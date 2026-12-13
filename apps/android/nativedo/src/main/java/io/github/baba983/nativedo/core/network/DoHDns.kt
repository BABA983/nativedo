package io.github.baba983.nativedo.core.network

import android.content.Context
import io.github.baba983.nativedo.core.session.SessionDiagnostics
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Cache
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps

/**
 * One DNS-over-HTTPS provider the reader can point the native stack at. [bootstrapIps] are the
 * provider's own addresses as literals, so reaching the resolver never depends on the very DNS
 * it replaces (the same list the reference clients ship).
 */
data class DohProvider(
    val id: String,
    val name: String,
    val url: String,
    val bootstrapIps: List<String>,
)

/** Edge selection is a separate opt-in, including for existing DoH users. */
object DohSettings {

    private const val PREFERENCES = "nativedo_settings"
    private const val KEY_ENABLED = "doh_enabled"
    private const val KEY_EDGE = "doh_edge_enabled"
    private const val KEY_PROVIDER = "doh_provider"
    private const val KEY_FAMILY = "doh_ip_family"
    private const val KEY_CUSTOM_NODES = "doh_custom_nodes"

    /** Address-family preference when a race passes on both families. */
    const val FAMILY_AUTO = "auto"
    const val FAMILY_V4 = "v4"
    const val FAMILY_V6 = "v6"

    /** How many reader-supplied node entries the selector will consider. */
    const val MAX_CUSTOM_NODES = 8

    /** The site and its subdomains: the hosts node selection pins and the tunnel carries. */
    fun isCoveredHost(host: String): Boolean =
        host == "linux.do" || host.endsWith(".linux.do")

    // Only DNS changes. The request URL, SNI and certificate identity stay on the original host.
    internal fun queryName(host: String): String {
        val name = host.removeSuffix(".").lowercase()
        return if (isCoveredHost(name) || name == "ldstatic.com" || name.endsWith(".ldstatic.com")) {
            "cloudflare-ech.com"
        } else host
    }

    /** DNSPod first, the same default order the reference clients ship. */
    val PROVIDERS: List<DohProvider> = listOf(
        DohProvider("dnspod", "DNSPod", "https://doh.pub/dns-query", listOf("1.12.12.12", "120.53.53.53")),
        DohProvider("tencent", "腾讯 DNS", "https://dns.pub/dns-query", listOf("119.29.29.29", "119.28.28.28")),
        DohProvider(
            "cloudflare", "Cloudflare", "https://cloudflare-dns.com/dns-query",
            listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"),
        ),
        DohProvider(
            "alidns", "阿里 DNS", "https://dns.alidns.com/dns-query",
            listOf("223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1"),
        ),
        DohProvider("quad9", "Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
        DohProvider("google", "Google", "https://dns.google/dns-query", listOf("8.8.8.8", "8.8.4.4")),
        // The domestic trio the current mainland reachability lists keep passing (AliDNS and
        // DNSPod above, 360 here); the overseas three ahead of it are SNI-blocked on many
        // mainland networks and stay only as choices for networks where they answer.
        DohProvider("360", "360 安全 DNS", "https://doh.360.cn/dns-query", listOf("101.226.4.6")),
        // Shared by the site's admin Neo in the forum (topic 1150121): his personal Cloudflare
        // Zero Trust gateway (ECS-capable) and the oaifree serverless-dns instance on a
        // wildcard-cert domain. Both stay opt-in choices, never the default: a personal
        // endpoint is not public infrastructure, and he advises running your own if you can.
        DohProvider(
            "neo-gateway", "Neo Gateway（站长分享）",
            "https://i4cm5lqxfu.cloudflare-gateway.com/dns-query", emptyList(),
        ),
        DohProvider(
            "oaifree", "OAIFree（站长分享）",
            "https://aaa.ddd.oaifree.com/query-dns", emptyList(),
        ),
    )

    fun isEnabled(context: Context?): Boolean =
        context?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            ?.getBoolean(KEY_ENABLED, false) ?: false

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun edgeEnabled(context: Context?): Boolean = isEnabled(context) &&
        context?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)?.getBoolean(KEY_EDGE, false) == true

    fun setEdgeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_EDGE, enabled).apply()
    }

    fun provider(context: Context?): DohProvider {
        val stored = context?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            ?.getString(KEY_PROVIDER, null)
        return PROVIDERS.firstOrNull { it.id == stored } ?: PROVIDERS.first()
    }

    fun setProvider(context: Context, provider: DohProvider) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(KEY_PROVIDER, provider.id).apply()
    }

    fun family(context: Context?): String {
        val stored = context?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            ?.getString(KEY_FAMILY, null)
        return stored?.takeIf { it == FAMILY_V4 || it == FAMILY_V6 } ?: FAMILY_AUTO
    }

    fun setFamily(context: Context, family: String) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(KEY_FAMILY, family).apply()
    }

    /** The reader's own node entries, one per line as typed, capped the way the selector reads them. */
    fun customNodes(context: Context?): List<String> {
        val stored = context?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            ?.getString(KEY_CUSTOM_NODES, null)
            ?: return emptyList()
        return stored.split(Regex("[,\\s]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(MAX_CUSTOM_NODES)
    }

    fun setCustomNodes(context: Context, nodes: List<String>) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putString(KEY_CUSTOM_NODES, nodes.take(MAX_CUSTOM_NODES).joinToString("\n"))
            .apply()
    }
}

/**
 * The app's DNS: the system resolver while DoH is off; while it is on, a pinned edge winner
 * for the site's hosts, the chosen provider for everything else, and the system resolver
 * whenever the encrypted path cannot answer in time. Each provider's delegate is built once
 * (its own cache, its bootstrap addresses as literals) and reused, so switching providers is
 * a map lookup, not a rebuild.
 *
 * The provider lookup runs under a hard deadline: a resolver that is blocked or slow in the
 * reader's network must not stall every connection behind its own timeouts (the failure the
 * first version shipped with — lookups could sit for tens of seconds before the fallback).
 * A timeout or failure falls back to the system resolver for that lookup and leaves a
 * throttled diagnostics event, so an export shows whether DoH ever answered.
 */
class DoHDns(
    context: Context?,
    private val systemDns: Dns = Dns.SYSTEM,
    private val dohFactory: ((Context?, DohProvider) -> Dns)? = null,
    private val pinnedIps: (String) -> List<InetAddress> = { emptyList() },
) : Dns {

    private val appContext: Context? = context?.applicationContext
    private val cache by lazy { appContext?.let { Cache(File(it.cacheDir, "doh"), 512 * 1024L) } }
    private val delegates = ConcurrentHashMap<String, Dns>()
    private val lookupExecutor = Executors.newFixedThreadPool(8) { task ->
        Thread(task, "NativeDo-doh-lookup").apply { isDaemon = true }
    }
    private val lastFallbackAtMs = AtomicLong(0)
    private val generation = AtomicLong()

    @Volatile var lastLookup = ""
        private set

    fun resetStatus() {
        generation.incrementAndGet()
        lastLookup = ""
    }

    fun clearCache() {
        delegates.clear()
        cache?.evictAll()
    }

    internal fun echConfig(host: String): ByteArray? {
        if (!DohSettings.isEnabled(appContext) || DohSettings.queryName(host) == host) return null
        val resolver = providerDns(DohSettings.provider(appContext)) as? ProviderDns ?: return null
        return resolver.service.lookup()?.ech
    }

    internal fun providerDns(provider: DohProvider): Dns = delegates.computeIfAbsent(provider.id) {
        dohFactory?.invoke(appContext, provider) ?: buildProviderDns(cache, provider)
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (!DohSettings.isEnabled(appContext)) {
            return systemDns.lookup(hostname)
        }
        val current = generation.get()
        val start = System.nanoTime()
        fun record(source: String) {
            if (hostname == "linux.do" && current == generation.get()) {
                lastLookup = "$source · ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)} ms"
            }
        }
        if (DohSettings.edgeEnabled(appContext)) {
            val nodes = pinnedIps(hostname)
            if (nodes.isNotEmpty()) {
                record("优选节点")
                if (hostname == "linux.do") SessionDiagnostics.record("doh_nodes", 0, nodes.size)
                return nodes
            }
        }
        val provider = DohSettings.provider(appContext)
        val query = DohSettings.queryName(hostname)
        val shared = query != hostname
        val future = lookupExecutor.submit<List<InetAddress>> {
            val resolver = providerDns(provider)
            if (shared && resolver is ProviderDns) {
                val hints = resolver.service.lookup()?.addresses.orEmpty()
                if (hints.isNotEmpty()) return@submit hints
            }
            resolver.lookup(query)
        }
        val answers = try {
            future.get(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (error: Exception) {
            future.cancel(true)
            emptyList()
        }
        val usable = if (shared) answers.filter(CfRanges::isCloudflare) else answers
        val addresses = if (usable.isNotEmpty()) {
            if (hostname == "linux.do") SessionDiagnostics.record("doh_answer", 0, DohSettings.PROVIDERS.indexOf(provider))
            record("DoH · ${provider.name}" + if (shared) " · 公共入口" else "")
            usable
        } else {
            noteFallback(provider)
            val reason = if (answers.isEmpty()) "${provider.name} 失败" else "入口地址异常"
            record("$reason，回落系统 DNS")
            val fallback = try {
                systemDns.lookup(hostname)
            } catch (error: UnknownHostException) {
                record("$reason，系统 DNS 无可用地址")
                throw error
            }
            val valid = if (shared) fallback.filter { CfRanges.isCloudflare(it) || isFakeIp(it) } else fallback
            if (valid.isEmpty()) {
                record("$reason，系统 DNS 无可用地址")
                throw UnknownHostException(hostname)
            }
            record("$reason，已回落系统 DNS" + if (valid.all(::isFakeIp)) "（Fake-IP）" else "")
            valid
        }
        return when (DohSettings.family(appContext)) {
            DohSettings.FAMILY_V4 -> addresses.sortedBy { it is java.net.Inet6Address }
            DohSettings.FAMILY_V6 -> addresses.sortedBy { it is java.net.Inet4Address }
            else -> addresses
        }
    }

    private fun noteFallback(provider: DohProvider) {
        val now = System.currentTimeMillis()
        val last = lastFallbackAtMs.get()
        if (now - last >= FALLBACK_LOG_INTERVAL_MS &&
            lastFallbackAtMs.compareAndSet(last, now)
        ) {
            SessionDiagnostics.record("doh_fallback", 0, DohSettings.PROVIDERS.indexOf(provider))
        }
    }

    private class ProviderDns(val service: SiteService, delegate: Dns) : Dns by delegate

    companion object {
        private const val LOOKUP_TIMEOUT_MS = 2_500L
        private const val FALLBACK_LOG_INTERVAL_MS = 60_000L

        // System VPNs can route the original hostname via 198.18.0.0/15 or 2001:2::/48.
        private fun isFakeIp(address: InetAddress): Boolean {
            val b = address.address
            return if (b.size == 4) {
                b[0] == 198.toByte() && b[1].toInt() in 18..19
            } else {
                b[0] == 0x20.toByte() && b[1] == 1.toByte() && b[2] == 0.toByte() &&
                    b[3] == 2.toByte() && b[4] == 0.toByte() && b[5] == 0.toByte()
            }
        }

        /** The provider's own sockets must never recurse into the site resolver. */
        internal fun buildProviderDns(cache: Cache?, provider: DohProvider): Dns {
            val endpoint = provider.url.toHttpUrl()
            val ips = provider.bootstrapIps.map { InetAddress.getByName(it) }
            val bootstrap = object : Dns {
                override fun lookup(hostname: String) = if (hostname == endpoint.host && ips.isNotEmpty()) ips
                    else Dns.SYSTEM.lookup(hostname)
            }
            val bootstrapClient = OkHttpClient.Builder()
                .dns(bootstrap)
                .followRedirects(false)
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .callTimeout(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
            val addresses = DnsOverHttps.Builder()
                .client(bootstrapClient.newBuilder().cache(cache).build())
                .systemDns(bootstrap)
                .url(endpoint)
                .build()
            return ProviderDns(SiteService(bootstrapClient, endpoint), addresses)
        }
    }
}
