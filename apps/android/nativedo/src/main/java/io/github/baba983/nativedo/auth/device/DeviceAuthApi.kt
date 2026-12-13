package io.github.baba983.nativedo.auth.device

import io.github.baba983.nativedo.core.network.NetworkJson
import io.github.baba983.nativedo.core.network.RequestHeadersInterceptor
import io.github.baba983.nativedo.core.network.SessionCookieInterceptor
import io.github.baba983.nativedo.core.network.SessionRecoveryRequiredException
import io.github.baba983.nativedo.core.network.SessionResponseEvidence
import io.github.baba983.nativedo.core.session.KeyIdentity
import io.github.baba983.nativedo.core.session.SharedCookieJar
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Discourse's User API Key device authorization flow (`/login/device` on linux.do).
 *
 * The device POSTs an RSA public key and a nonce, shows the returned `user_code` to the reader,
 * the reader approves in a signed-in browser, and the device polls until the server hands it a
 * payload encrypted to that public key. The decrypted payload carries a User API Key - a header
 * credential, not a cookie session.
 *
 * Shapes: https://github.com/discourse/discourse/pull/40189 (core, 2026.6+), contract copy in
 * `contracts/discourse/device-authorization.md`.
 */
@Serializable
data class DeviceCreateRequest(
    val nonce: String,
    val scopes: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("application_name") val applicationName: String,
    @SerialName("public_key") val publicKey: String,
    val padding: String = "oaep",
)

@Serializable
data class DeviceCreateResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String,
    @SerialName("verification_uri_with_request") val verificationUriWithRequest: String? = null,
    @SerialName("expires_in") val expiresInSeconds: Int = 600,
    val interval: Int = 5,
)

@Serializable
data class DevicePollResponse(val status: String, val payload: String? = null)

/** The decrypted authorized payload. `nonce` is the client-chosen value from the create request. */
@Serializable
data class DeviceKeyPayload(
    val key: String,
    val nonce: String,
    val push: Boolean = false,
    val api: Int = 0,
    @SerialName("expires_at") val expiresAt: String? = null,
)

/** A create/poll/probe answer the server refused. Carries no secrets: status + error naming only. */
class DeviceAuthHttpException(
    val status: Int,
    val errorType: String?,
    val serverMessage: String?,
    val retryAfterSeconds: Int? = null,
) : IOException("device auth HTTP $status${errorType?.let { " ($it)" } ?: ""}")

sealed interface DevicePollOutcome {
    data object Pending : DevicePollOutcome
    data class Authorized(val encryptedPayload: String) : DevicePollOutcome
    data object Denied : DevicePollOutcome
    data object Expired : DevicePollOutcome
}

/** What one authenticated keyed request answered: status and identity only, never the key. */
data class KeyProbeResult(
    val status: Int,
    val username: String?,
    val errorType: String?,
    val displayName: String? = null,
    val avatarTemplate: String? = null,
    val challenge: Boolean = false,
    val loggedOut: Boolean = false,
) {
    /** Only a definite rejection may clear the stored reader. An inconclusive probe must retry. */
    fun identityForRestore(): KeyIdentity? {
        if (challenge) throw SessionRecoveryRequiredException(challenge = true)
        if (loggedOut || status == 401 || errorType.equals("not_logged_in", true) ||
            errorType.equals("logged_out", true)
        ) return null
        if (status !in 200..299 || username.isNullOrBlank() || !errorType.isNullOrBlank()) {
            throw IOException("Inconclusive key probe: HTTP $status")
        }
        return KeyIdentity(username, displayName, avatarTemplate)
    }
}

/** The identity behind the cookie session in the jar, as the site names it for the reader. */
data class CookieIdentity(
    val username: String,
    val displayName: String? = null,
    val avatarTemplate: String? = null,
)

interface DeviceAuthApi {
    suspend fun create(request: DeviceCreateRequest): DeviceCreateResponse

    suspend fun poll(deviceCode: String): DevicePollOutcome

    suspend fun probeSession(key: String, clientId: String): KeyProbeResult

    suspend fun revoke(key: String): Int

    /** The CSRF token the OTP redemption POST must carry; null when the site would not hand one out. */
    suspend fun fetchCsrfToken(): String?

    /**
     * Redeems a one-time password for a cookie session: `POST /session/otp/{token}` lands the
     * new `_t` in the shared jar (answered 302, deliberately not followed). True only when a
     * session token is in the jar afterwards that differs from the one before the exchange.
     */
    suspend fun redeemOtp(otp: String, csrfToken: String): Boolean

    /** The identity behind the cookie session currently in the jar, or null when there is none. */
    suspend fun probeCookieIdentity(): CookieIdentity?
}

/**
 * The real client. It shares the app's single cookie jar and interceptors, because the create and
 * poll calls sit behind the same Cloudflare clearance as every other native request.
 */
class HttpDeviceAuthApi(
    baseUrl: String,
    userAgent: String,
    private val cookieJar: SharedCookieJar,
    transport: OkHttpClient = OkHttpClient(),
) : DeviceAuthApi {

    private val root = baseUrl.trimEnd('/') + "/"

    private val client: OkHttpClient = transport.newBuilder()
        // The key probe runs on the startup restore path: bounded so a dead network can
        // never hold the first frame hostage behind the default ten-second timeouts.
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .addNetworkInterceptor(SessionCookieInterceptor(cookieJar))
        .addInterceptor(
            RequestHeadersInterceptor(
                baseUrl = baseUrl,
                userAgent = userAgent,
                cookieJar = cookieJar,
            ),
        )
        .build()

    /** The OTP exchange answers 302 with the new `_t`; following it would re-POST to `/` and lose the verdict. */
    private val noRedirectClient: OkHttpClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun create(request: DeviceCreateRequest): DeviceCreateResponse {
        val body = NetworkJson.instance.encodeToString(DeviceCreateRequest.serializer(), request)
        val answer = postJson("user-api-key/device.json", body)
        if (answer.status != 200) throw answer.toException()
        return NetworkJson.instance.decodeFromString(DeviceCreateResponse.serializer(), answer.body)
    }

    override suspend fun poll(deviceCode: String): DevicePollOutcome {
        val body = buildJsonObject { put("device_code", deviceCode) }.toString()
        val answer = postJson("user-api-key/device/poll.json", body)
        if (answer.status != 200) throw answer.toException()
        val parsed = NetworkJson.instance.decodeFromString(DevicePollResponse.serializer(), answer.body)
        return when (parsed.status) {
            "authorization_pending" -> DevicePollOutcome.Pending
            "authorized" -> parsed.payload?.takeIf(String::isNotEmpty)
                ?.let(DevicePollOutcome::Authorized)
                ?: throw DeviceAuthHttpException(200, parsed.status, "authorized without payload")
            "access_denied" -> DevicePollOutcome.Denied
            "expired_token" -> DevicePollOutcome.Expired
            else -> throw DeviceAuthHttpException(200, parsed.status, "unknown poll status")
        }
    }

    override suspend fun probeSession(key: String, clientId: String): KeyProbeResult =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(root + "session/current.json")
                .header("User-Api-Key", key)
                .header("User-Api-Client-Id", clientId)
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val objectBody = runCatching {
                    NetworkJson.instance.parseToJsonElement(text).jsonObject
                }.getOrNull()
                val evidence = SessionResponseEvidence.classify(response.code, response.headers, text)
                val user = objectBody?.get("current_user")
                val currentUser = user as? JsonObject
                fun field(name: String): String? =
                    (currentUser?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
                KeyProbeResult(
                    status = response.code,
                    username = field("username"),
                    errorType = (objectBody?.get("error_type") as? JsonPrimitive)?.contentOrNull,
                    displayName = field("name"),
                    avatarTemplate = field("avatar_template"),
                    challenge = evidence == SessionResponseEvidence.Challenge,
                    loggedOut = evidence == SessionResponseEvidence.LoggedOut ||
                        (response.isSuccessful && user == JsonNull),
                )
            }
        }

    override suspend fun revoke(key: String): Int = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(root + "user-api-key/revoke")
            .header("User-Api-Key", key)
            .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response -> response.code }
    }

    override suspend fun fetchCsrfToken(): String? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(root + "session/csrf").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val text = response.body?.string().orEmpty()
                NetworkJson.instance.parseToJsonElement(text).jsonObject["csrf"]
                    ?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
            }
        }.getOrNull()
    }

    override suspend fun redeemOtp(otp: String, csrfToken: String): Boolean = withContext(Dispatchers.IO) {
        if (!OTP_TOKEN.matches(otp)) return@withContext false
        val siteUrl = root.toHttpUrl()
        val before = cookieJar.authToken(siteUrl)
        val request = Request.Builder()
            .url(root + "session/otp/" + otp)
            .header("X-CSRF-Token", csrfToken)
            .header("X-Requested-With", "XMLHttpRequest")
            .post(FormBody.Builder().build())
            .build()
        val exchanged = runCatching {
            noRedirectClient.newCall(request).execute().use { response -> response.code in 200..399 }
        }.getOrDefault(false)
        if (!exchanged) return@withContext false
        val after = cookieJar.authToken(siteUrl)
        !after.isNullOrBlank() && after != before
    }

    override suspend fun probeCookieIdentity(): CookieIdentity? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(root + "session/current.json").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val text = response.body?.string().orEmpty()
                val currentUser = NetworkJson.instance.parseToJsonElement(text).jsonObject["current_user"]
                    ?.jsonObject
                fun field(name: String): String? =
                    runCatching { currentUser?.get(name)?.jsonPrimitive?.contentOrNull }.getOrNull()
                val username = field("username")?.takeIf(String::isNotBlank)
                    ?: return@runCatching null
                CookieIdentity(username, field("name"), field("avatar_template"))
            }
        }.getOrNull()
    }

    private suspend fun postJson(path: String, body: String): HttpAnswer = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(root + path)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            HttpAnswer(
                status = response.code,
                body = response.body?.string().orEmpty(),
                retryAfterSeconds = response.header("Retry-After")?.toIntOrNull(),
            )
        }
    }

    private companion object {
        /** OTP tokens are hex; the route only accepts that shape, anything else cannot redeem. */
        val OTP_TOKEN = Regex("^[0-9a-f]+$")
    }

    private class HttpAnswer(
        val status: Int,
        val body: String,
        val retryAfterSeconds: Int?,
    ) {
        fun toException(): DeviceAuthHttpException {
            var errorType: String? = null
            var message: String? = null
            runCatching {
                val objectBody = NetworkJson.instance.parseToJsonElement(body).jsonObject
                errorType = objectBody["error_type"]?.jsonPrimitive?.contentOrNull
                message = (objectBody["errors"] as? JsonArray)
                    ?.joinToString("；") { it.jsonPrimitive.contentOrNull.orEmpty() }
                    ?.takeIf(String::isNotBlank)
            }
            return DeviceAuthHttpException(status, errorType, message, retryAfterSeconds)
        }
    }
}
