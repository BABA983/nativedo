package io.github.baba983.nativedo.core.network

import io.github.baba983.nativedo.auth.device.DeviceKeyStore
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * The key-mode credential: when the reader entered the app with a device-flow User API Key,
 * requests carry it as headers and no cookie is sent (the cookie interceptor suppresses its
 * header under the same switch, so the two credentials never mix on one request). The key
 * rides only the routes its scopes can ever answer — session info, notifications and the
 * message bus; everything else goes out unauthenticated rather than with a credential the
 * scope gate would refuse wholesale, so public reads keep working in key mode. It never
 * leaves the site at [baseUrl]: a post can name a picture on any host under any path. With key
 * mode off this interceptor is a pass-through and cookies rule as before.
 */
class KeyAuthInterceptor(private val keyStore: DeviceKeyStore, baseUrl: String) : Interceptor {

    private val siteUrl = baseUrl.toHttpUrl()

    override fun intercept(chain: Interceptor.Chain): Response {
        val stored = if (keyStore.isKeyModeEnabled()) keyStore.load() else null
        val request = chain.request()
        val authenticated = if (stored == null || !isSite(request.url) || !isKeyRoute(request.url.encodedPath)) {
            request
        } else {
            request.newBuilder()
                .header(HEADER, stored.key)
                .header("User-Api-Client-Id", stored.clientId)
                .removeHeader("Cookie")
                .build()
        }
        return chain.proceed(authenticated)
    }

    private fun isSite(url: HttpUrl): Boolean =
        url.scheme == siteUrl.scheme && url.host == siteUrl.host && url.port == siteUrl.port

    private fun isKeyRoute(path: String): Boolean =
        path == "/session/current.json" ||
            path.contains("topic_tracking_state") ||
            path.startsWith("/notifications") ||
            path.startsWith("/message-bus/")

    companion object {
        /** On a request exactly when it was sent with the key. */
        const val HEADER = "User-Api-Key"
    }
}
