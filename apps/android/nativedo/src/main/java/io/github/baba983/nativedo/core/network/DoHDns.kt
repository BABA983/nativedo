package io.github.baba983.nativedo.core.network

import android.content.Context
import io.github.baba983.nativedo.core.session.SessionDiagnostics
import java.io.File
import java.net.InetAddress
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

/**
 * The reader's DoH choice: off by default, and read live on every lookup, so flipping the
 * setting reroutes the next connection without rebuilding any client or restarting the app.
 * Turning it on is deliberate: the WebView keeps resolving through the system resolver, so a
 * `cf_clearance` minted there can meet a native request resolved to a different edge address.
 */
object DohSettings {

    private const val PREFERENCES = "nativedo_settings"
    private const val KEY_ENABLED = "doh_enabled"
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
    private val dohFactory: (Context?, DohProvider) -> Dns = { ctx, provider -> buildProviderDns(ctx, provider) },
    private val pinnedIp: (String) -> InetAddress? = { null },
) : Dns {

    private val appContext: Context? = context?.applicationContext
    private val delegates = ConcurrentHashMap<String, Dns>()
    private val lookupExecutor = Executors.newCachedThreadPool { task ->
        Thread(task, "NativeDo-doh-lookup").apply { isDaemon = true }
    }
    private val lastFallbackAtMs = AtomicLong(0)

    override fun lookup(hostname: String): List<InetAddress> {
        if (!DohSettings.isEnabled(appContext)) {
            return systemDns.lookup(hostname)
        }
        pinnedIp(hostname)?.let { winner ->
            // The winner first; system answers after it are tried by OkHttp only if the
            // winner refuses, so a dead pin degrades instead of blackholing the host.
            val fallback = runCatching { systemDns.lookup(hostname) }
                .getOrDefault(emptyList())
                .filter { it != winner }
            return listOf(winner) + fallback
        }
        val provider = DohSettings.provider(appContext)
        val delegate = delegates.computeIfAbsent(provider.id) { dohFactory(appContext, provider) }
        val future = lookupExecutor.submit<List<InetAddress>> { delegate.lookup(hostname) }
        return try {
            future.get(LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (error: Exception) {
            future.cancel(true)
            noteFallback(provider)
            systemDns.lookup(hostname)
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

    companion object {
        private const val LOOKUP_TIMEOUT_MS = 2_500L
        private const val FALLBACK_LOG_INTERVAL_MS = 60_000L

        /** One provider's resolver, built to fail fast: short timeouts and no OkHttp-level retry. */
        internal fun buildProviderDns(context: Context?, provider: DohProvider): Dns {
            val bootstrapClient = OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .apply {
                    if (context != null) {
                        cache(Cache(File(context.cacheDir, "doh-${provider.id}"), 50 * 1024L))
                    }
                }
                .build()
            return DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url(provider.url.toHttpUrl())
                .apply {
                    // No bootstrap literals: the bootstrap client resolves the provider's own
                    // hostname through the system resolver, as browsers do for custom endpoints.
                    if (provider.bootstrapIps.isNotEmpty()) {
                        bootstrapDnsHosts(provider.bootstrapIps.map { InetAddress.getByName(it) })
                    }
                }
                .build()
        }
    }
}
