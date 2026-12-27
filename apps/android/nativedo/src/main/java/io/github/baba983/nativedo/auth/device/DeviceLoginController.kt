package io.github.baba983.nativedo.auth.device

import io.github.baba983.nativedo.core.network.NetworkJson
import io.github.baba983.nativedo.topic.TopicLoadFailure
import java.io.IOException
import java.security.PublicKey
import java.security.SecureRandom
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString

private const val DEVICE_LOGIN_APPLICATION_NAME = "NativeDo（linux.do 客户端）"

/**
 * Drives one device-code login: create the grant, show the code, poll until the browser's answer
 * arrives, open the payload with the device key, verify the nonce, store the key, then make one
 * authenticated request with it (status + username only).
 *
 * The controller is the only place that sees the device code and the key; it never writes either
 * to the log. Storing the key alone changes nothing: entering the app with it is the fragment's
 * explicit step, which flips [DeviceKeyStore] into key mode while the network layer and the
 * session coordinator read that switch live.
 */
class DeviceLoginController(
    private val api: DeviceAuthApi,
    private val keyStore: DeviceKeyStore,
    private val loginKey: DeviceLoginKey,
    private val clientId: String,
    private val applicationName: String = DEVICE_LOGIN_APPLICATION_NAME,
    private val now: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope,
) {

    sealed interface State {
        data object Idle : State

        data object Creating : State

        data class Waiting(
            val userCode: String,
            val verificationUri: String,
            val expiresAtMillis: Long,
        ) : State

        data class Authorized(
            val username: String?,
            val expiresAt: String?,
            val keyStorage: String,
            /** The scope set this grant was actually issued for, after any fallback. */
            val scopes: List<String> = emptyList(),
            val displayName: String? = null,
            val avatarTemplate: String? = null,
        ) : State

        data object Denied : State

        data object Expired : State

        data object Revoked : State

        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _hasStoredKey = MutableStateFlow(keyStore.hasKey())
    val hasStoredKey: StateFlow<Boolean> = _hasStoredKey.asStateFlow()

    private var loginJob: Job? = null
    private var revoking = false

    fun startLogin(scopes: List<String> = DEFAULT_LOGIN_SCOPES) {
        if (loginJob?.isActive == true) return
        loginJob = scope.launch {
            // A site may refuse a broad scope set wholesale (403 invalid_access on a scope its
            // allow list excludes); step down the ladder instead of failing the whole login.
            // An explicitly-requested set is tried as-is only.
            val attempts = if (scopes == DEFAULT_LOGIN_SCOPES) {
                listOf(scopes) + LOGIN_SCOPE_FALLBACKS
            } else {
                listOf(scopes)
            }
            var scopesParam = scopes.joinToString(",")
            var nonce = newNonce()
            var created: DeviceCreateResponse? = null
            for ((index, attemptScopes) in attempts.withIndex()) {
                scopesParam = attemptScopes.joinToString(",")
                _state.value = State.Creating
                DeviceLoginDiagnostics.record(
                    "create_attempt",
                    "scopes" to scopesParam,
                    "key_storage" to loginKey.storage,
                )
                nonce = newNonce()
                created = try {
                    api.create(
                        DeviceCreateRequest(
                            nonce = nonce,
                            scopes = scopesParam,
                            clientId = clientId,
                            applicationName = applicationName,
                            publicKey = publicKeyPem(loginKey.publicKey),
                        ),
                    )
                } catch (error: DeviceAuthHttpException) {
                    DeviceLoginDiagnostics.record(
                        "create_rejected",
                        "scopes" to scopesParam,
                        "status" to error.status,
                        "error_type" to error.errorType,
                    )
                    if (error.status == 403 && index < attempts.lastIndex) {
                        continue
                    }
                    _state.value = State.Failed(httpFailureText("申请授权码被拒绝", error))
                    return@launch
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    DeviceLoginDiagnostics.record(
                        "create_failed",
                        "scopes" to scopesParam,
                        "kind" to error.javaClass.simpleName,
                    )
                    _state.value = State.Failed(TopicLoadFailure.textOf(error))
                    return@launch
                }
                break
            }
            created ?: return@launch
            DeviceLoginDiagnostics.record(
                "create_succeeded",
                "scopes" to scopesParam,
                "verification_path" to verificationPath(created.verificationUri),
                "expires_in" to created.expiresInSeconds,
                "interval" to created.interval,
            )
            _state.value = State.Waiting(
                userCode = created.userCode,
                verificationUri = created.verificationUriWithRequest ?: created.verificationUri,
                expiresAtMillis = now() + created.expiresInSeconds * 1000L,
            )
            pollLoop(created, nonce, scopesParam)
        }
    }

    /** Stops a pending login; a grant already authorized is not touched. */
    fun cancel() {
        loginJob?.cancel()
        loginJob = null
    }

    /**
     * Revokes the stored key on the server (`POST /user-api-key/revoke` with the key header) and
     * clears it locally on success. A failure leaves it in place so the operation can be retried.
     */
    fun revokeStoredKey(stored: DeviceKeyStore.StoredKey, onResult: (Boolean) -> Unit) {
        if (revoking) return
        if (keyStore.load() != stored) {
            onResult(false)
            return
        }
        revoking = true
        scope.launch {
            val success = try {
                val status = api.revoke(stored.key)
                DeviceLoginDiagnostics.record("key_revoke", "status" to status)
                status in 200..299
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                DeviceLoginDiagnostics.record(
                    "key_revoke_failed",
                    "kind" to error.javaClass.simpleName,
                )
                false
            } finally {
                revoking = false
            }
            // A pending grant can replace the key while the revoke request is in flight.
            if (success && keyStore.clearIfCurrent(stored)) {
                _hasStoredKey.value = false
                if (_state.value is State.Authorized) _state.value = State.Revoked
                DeviceLoginDiagnostics.record("key_cleared")
            }
            onResult(success)
        }
    }

    private suspend fun pollLoop(created: DeviceCreateResponse, nonce: String, scopesParam: String) {
        var delayMillis = created.interval.coerceAtLeast(1) * 1000L
        var pendingLogged = false
        val deadline = now() + created.expiresInSeconds * 1000L
        while (currentCoroutineContext().isActive && now() < deadline) {
            delay(delayMillis)
            val outcome = try {
                api.poll(created.deviceCode)
            } catch (error: DeviceAuthHttpException) {
                if (error.status == 429) {
                    delayMillis = (error.retryAfterSeconds ?: 30).coerceAtLeast(5) * 1000L
                    DeviceLoginDiagnostics.record(
                        "poll_backoff",
                        "status" to 429,
                        "next_seconds" to delayMillis / 1000,
                    )
                    continue
                }
                DeviceLoginDiagnostics.record(
                    "poll_rejected",
                    "status" to error.status,
                    "error_type" to error.errorType,
                )
                _state.value = State.Failed(httpFailureText("轮询被拒绝", error))
                return
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                delayMillis = min(delayMillis * 2, MAX_BACKOFF_MILLIS)
                DeviceLoginDiagnostics.record(
                    "poll_backoff",
                    "kind" to error.javaClass.simpleName,
                    "next_seconds" to delayMillis / 1000,
                )
                continue
            }
            when (outcome) {
                DevicePollOutcome.Pending -> {
                    if (!pendingLogged) {
                        DeviceLoginDiagnostics.record("poll_pending")
                        pendingLogged = true
                    }
                    delayMillis = created.interval.coerceAtLeast(1) * 1000L
                }
                is DevicePollOutcome.Authorized -> {
                    DeviceLoginDiagnostics.record("poll_authorized")
                    authorize(outcome.encryptedPayload, nonce, scopesParam)
                    return
                }
                DevicePollOutcome.Denied -> {
                    DeviceLoginDiagnostics.record("poll_denied")
                    _state.value = State.Denied
                    return
                }
                DevicePollOutcome.Expired -> {
                    DeviceLoginDiagnostics.record("poll_expired")
                    _state.value = State.Expired
                    return
                }
            }
        }
        DeviceLoginDiagnostics.record("grant_expired")
        _state.value = State.Expired
    }

    private suspend fun authorize(encryptedPayload: String, nonce: String, scopesParam: String) {
        val opened = try {
            openPayload(encryptedPayload, nonce)
        } catch (error: CancellationException) {
            throw error
        } catch (error: PayloadRejected) {
            DeviceLoginDiagnostics.record(
                "payload_rejected",
                "reason" to error.reason,
                "detail" to error.detail,
                "chars" to encryptedPayload.length,
            )
            _state.value = State.Failed("授权结果没有通过校验，请重新登录")
            return
        }
        DeviceLoginDiagnostics.record(
            "payload_opened",
            "transform" to opened.transform,
            "chars" to encryptedPayload.length,
            "bytes" to opened.sealedBytes,
        )
        val payload = opened.payload
        val saved = keyStore.save(
            key = payload.key,
            clientId = clientId,
            scopes = scopesParam.split(","),
            expiresAt = payload.expiresAt,
            savedAtMillis = now(),
        )
        if (saved) _hasStoredKey.value = true
        DeviceLoginDiagnostics.record(
            "key_stored",
            "ok" to saved,
            "scopes" to scopesParam,
            "expires_at" to payload.expiresAt,
            "key_storage" to loginKey.storage,
        )
        val probe = try {
            api.probeSession(payload.key, clientId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            null
        }
        DeviceLoginDiagnostics.record(
            "probe_session",
            "status" to probe?.status,
            "username" to probe?.username,
            "error_type" to probe?.errorType,
        )
        // A revoke can also finish between storing the grant and receiving its identity.
        if (!saved || keyStore.load()?.key != payload.key) {
            _state.value = State.Failed("设备密钥不可用，请重新申请授权码。")
            return
        }
        _state.value = State.Authorized(
            username = probe?.username,
            scopes = scopesParam.split(","),
            expiresAt = payload.expiresAt,
            keyStorage = loginKey.storage,
            displayName = probe?.displayName,
            avatarTemplate = probe?.avatarTemplate,
        )
    }

    private fun openPayload(encryptedPayload: String, nonce: String): Opened {
        val compact = encryptedPayload.replace(WHITESPACE, "")
        val sealed = compact.decodeBase64()?.toByteArray()
            ?: throw PayloadRejected("base64")
        val opened = try {
            loginKey.open(sealed)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw PayloadRejected("decrypt", error)
        }
        val payload = try {
            NetworkJson.instance.decodeFromString(
                DeviceKeyPayload.serializer(),
                String(opened.bytes, Charsets.UTF_8),
            )
        } catch (error: Throwable) {
            throw PayloadRejected("json", error)
        }
        if (payload.nonce != nonce) throw PayloadRejected("nonce_mismatch")
        return Opened(payload, opened.transform, sealed.size)
    }

    private class Opened(
        val payload: DeviceKeyPayload,
        val transform: String,
        val sealedBytes: Int,
    )

    private class PayloadRejected(val reason: String, cause: Throwable? = null) : Exception(reason, cause) {
        val detail: String? = cause?.let { error ->
            "${error.javaClass.simpleName}: ${error.message?.take(120)}"
        }
    }

    private fun httpFailureText(prefix: String, error: DeviceAuthHttpException): String = buildString {
        append(prefix)
        append("：HTTP ")
        append(error.status)
        error.serverMessage?.takeIf(String::isNotBlank)?.let { append(" ").append(it.take(120)) }
    }

    companion object {
        /**
         * The login scope set this client asks for first. linux.do's allow list is narrower
         * than core's (a 2026-10-04 probe saw `read`/`write` refused with 403
         * `invalid_access` there, while other sites accept them), so a refused create falls
         * back down [LOGIN_SCOPE_FALLBACKS] instead of failing the login: the identity and
         * notification reads stay available even where broad scopes are refused.
         * (`one_time_password` is forbidden in the device flow by core.)
         */
        val DEFAULT_LOGIN_SCOPES: List<String> =
            listOf("read", "session_info", "notifications", "message_bus", "user_status")

        /** Narrower scope sets tried, in order, when the site refuses the set above. */
        val LOGIN_SCOPE_FALLBACKS: List<List<String>> = listOf(
            listOf("session_info", "notifications"),
            listOf("session_info"),
        )

        private const val MAX_BACKOFF_MILLIS = 30_000L
        private val WHITESPACE = Regex("\\s+")

        private fun newNonce(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /** The page the reader must open; the path alone, never the request token in the query. */
        private fun verificationPath(verificationUri: String): String =
            runCatching { java.net.URI(verificationUri).path }.getOrNull() ?: "unknown"

        private fun publicKeyPem(publicKey: PublicKey): String {
            val encoded = publicKey.encoded.toByteString().base64()
            return buildString {
                append("-----BEGIN PUBLIC KEY-----\n")
                encoded.chunked(64).forEach { append(it).append('\n') }
                append("-----END PUBLIC KEY-----\n")
            }
        }
    }
}
