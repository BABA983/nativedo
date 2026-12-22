package io.github.baba983.nativedo.core.network

import io.github.baba983.nativedo.core.session.SharedCookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Response

class RequestHeadersInterceptor(
    baseUrl: String = "https://linux.do/",
    private val userAgent: String = FALLBACK_USER_AGENT,
    private val acceptLanguage: String = resolveAcceptLanguage(),
    private val cookieJar: SharedCookieJar? = null,
) : Interceptor {
    private val siteUrl = baseUrl.toHttpUrl()
    private val siteOrigin = buildString {
        append(siteUrl.scheme)
        append("://")
        append(siteUrl.host)
        val shouldAppendPort =
            (siteUrl.scheme == "https" && siteUrl.port != 443) ||
                (siteUrl.scheme == "http" && siteUrl.port != 80)
        if (shouldAppendPort) {
            append(":")
            append(siteUrl.port)
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val acceptHeader = originalRequest.header("Accept")
        val isHtmlRequest = acceptHeader?.contains("text/html", ignoreCase = true) == true

        val request = originalRequest.newBuilder().apply {
            if (acceptHeader == null) {
                header("Accept", JSON_ACCEPT_HEADER)
            }
            if (originalRequest.header("Accept-Language") == null) {
                header("Accept-Language", acceptLanguage)
            }
            if (originalRequest.header("User-Agent") == null) {
                header("User-Agent", userAgent)
            }
            if (!isHtmlRequest && originalRequest.header("X-Requested-With") == null) {
                header("X-Requested-With", XHR_HEADER_VALUE)
            }
            if (!isHtmlRequest && isSiteHost(originalRequest.url.host)) {
                // The fetch metadata and client hints a Chromium page's own XHR carries.
                // Their absence is itself a fingerprint tell these requests are not the
                // browser's, which is part of why a WebView-minted clearance gets
                // challenged again when replayed from this stack.
                if (originalRequest.header("Sec-Fetch-Site") == null) {
                    header("Sec-Fetch-Site", "same-origin")
                }
                if (originalRequest.header("Sec-Fetch-Mode") == null) {
                    header("Sec-Fetch-Mode", "cors")
                }
                if (originalRequest.header("Sec-Fetch-Dest") == null) {
                    header("Sec-Fetch-Dest", "empty")
                }
                clientHints(userAgent)?.let { hints ->
                    if (originalRequest.header("Sec-CH-UA") == null) {
                        header("Sec-CH-UA", hints)
                    }
                    if (originalRequest.header("Sec-CH-UA-Mobile") == null) {
                        header("Sec-CH-UA-Mobile", if (userAgent.contains("Mobile")) "?1" else "?0")
                    }
                    if (originalRequest.header("Sec-CH-UA-Platform") == null) {
                        header("Sec-CH-UA-Platform", if (userAgent.contains("Android")) "\"Android\"" else "\"Linux\"")
                    }
                }
            }
            if (!isHtmlRequest) {
                // Same-origin GET/HEAD carries no Origin in a browser (Fetch
                // only adds it for unsafe methods); sending it is a mismatch.
                val sendsOrigin = originalRequest.method != "GET" && originalRequest.method != "HEAD"
                if (sendsOrigin && originalRequest.header("Origin") == null) {
                    header("Origin", siteOrigin)
                }
                if (originalRequest.header("Referer") == null) {
                    header("Referer", "$siteOrigin/")
                }
                if (cookieJar?.hasAuthenticatedCookies() == true) {
                    header("Discourse-Logged-In", "true")
                    // The site moves the reader's last-seen time by this; a background read says false.
                    if (originalRequest.header("Discourse-Present") == null) {
                        header("Discourse-Present", "true")
                    }
                }
            }
        }.build()
        return chain.proceed(request)
    }

    private fun isSiteHost(host: String): Boolean =
        host == siteUrl.host || host.endsWith(".${siteUrl.host}")

    private companion object {
        const val JSON_ACCEPT_HEADER: String = "application/json;q=0.9, text/plain;q=0.8, */*;q=0.5"
        const val XHR_HEADER_VALUE: String = "XMLHttpRequest"

        private val CHROME_VERSION = Regex("Chrome/(\\d+)")

        /** The Sec-CH-UA brand list for the UA's own Chrome major version, or null off-Chrome. */
        fun clientHints(userAgent: String): String? {
            val major = CHROME_VERSION.find(userAgent)?.groupValues?.get(1) ?: return null
            return "\"Chromium\";v=\"$major\", \"Google Chrome\";v=\"$major\", \"Not_A Brand\";v=\"24\""
        }
    }
}
