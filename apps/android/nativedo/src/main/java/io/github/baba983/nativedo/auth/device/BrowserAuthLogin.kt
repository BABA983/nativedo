package io.github.baba983.nativedo.auth.device

import android.content.Intent
import android.net.Uri
import io.github.baba983.nativedo.app.NativeDo
import java.security.PublicKey
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Stories.recorder.ButtonWithCounterView

/** Both entrances share one pending nonce. Guard even the lazy controller's key generation. */
object BrowserAuthLogin {
    private val scope = MainScope()
    private var preparing = false

    @JvmStatic
    fun start(owner: BaseFragment, button: ButtonWithCounterView?) {
        val activity = owner.parentActivity ?: return
        val root = owner.fragmentView ?: return
        fun current() = !owner.isFinished && !owner.isPaused() && !owner.isRemovingFromStack &&
            owner.parentActivity === activity && owner.fragmentView === root && root.isAttachedToWindow &&
            !activity.isFinishing && !activity.isDestroyed
        if (preparing || !current()) return
        val container = NativeDo.container(activity)
        preparing = true
        button?.setLoading(true)
        scope.launch {
            try {
                val url = withContext(Dispatchers.IO) {
                    container.browserAuthLoginController.buildAuthorizeUrl()
                }
                val uri = Uri.parse(url)
                if (container.deviceKeyStore.loadPendingBrowserNonce() != uri.getQueryParameter("nonce")) return@launch
                if (!current()) {
                    container.deviceKeyStore.clearPendingBrowserNonce()
                    return@launch
                }
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                container.deviceKeyStore.clearPendingBrowserNonce()
                if (current()) {
                    BulletinFactory.of(owner).createSimpleBulletin(
                        org.telegram.messenger.R.raw.chats_infotip, "无法打开浏览器授权页，请重试", true,
                    ).show(button != null) // Keep the login screen's bottom device-code action available.
                }
            } finally {
                preparing = false
                button?.setLoading(false)
            }
        }
    }
}

/**
 * The classic User API Key authorization login: the reader approves in their own signed-in
 * browser, and the app exchanges the one-time password returned with the approval for a real
 * cookie session (`_t`). The key itself is single-purpose here - scope `one_time_password`
 * answers force no routes - so it is revoked the moment the login lands (burn after use)
 * instead of being kept as a permanent zero-permission credential. The device-code key mode
 * stays available beside this flow; a completed browser login supersedes it through the
 * session coordinator like any other cookie login.
 *
 * The return leg is the `discourse://auth_redirect` deep link: `payload` (RSA-sealed JSON
 * carrying the new API key and the nonce this attempt minted) plus `oneTimePassword`
 * (the OTP, sealed the same way). A cold start replays the last deep link, so a callback
 * whose nonce does not match the pending one is stale by definition and ignored silently.
 */
class BrowserAuthLoginController(
    private val api: DeviceAuthApi,
    private val keyStore: DeviceKeyStore,
    private val loginKey: DeviceLoginKey,
    private val clientId: String,
    private val baseUrl: String,
    private val finalizeLogin: suspend (username: String, displayName: String?, avatarTemplate: String?) -> Unit,
    private val applicationName: String = BROWSER_AUTH_APPLICATION_NAME,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {

    sealed interface Result {
        /** Not this flow's callback (cold-start replay, foreign payload): nothing to tell the reader. */
        data object Stale : Result

        /** This flow's callback arrived but the login did not complete; the reader should retry. */
        data object Failed : Result

        data class Success(val username: String) : Result
    }

    /**
     * Mints the pending nonce, persists it for the cold-start return, and builds the page the
     * reader approves on. Key generation may block for a moment, so it runs off the main thread.
     */
    suspend fun buildAuthorizeUrl(): String = withContext(Dispatchers.IO) {
        val nonce = newNonce()
        keyStore.savePendingBrowserNonce(nonce)
        DeviceLoginDiagnostics.record("browser_auth_started")
        baseUrl.trimEnd('/') + "/user-api-key/new?" + listOf(
            "application_name" to applicationName,
            "client_id" to clientId,
            "scopes" to SCOPES,
            "public_key" to publicKeyPem(loginKey.publicKey),
            "nonce" to nonce,
            "auth_redirect" to AUTH_REDIRECT,
        ).joinToString("&") { (name, value) -> "${Uri.encode(name)}=${Uri.encode(value)}" }
    }

    /**
     * Handles one `discourse://auth_redirect` return: opens the sealed payload, checks the
     * nonce, redeems the OTP for a cookie session, probes who it belongs to and hands the
     * username to [finalize] (the session coordinator's cookie-login completion). The API
     * key the approval minted is revoked on every exit past the nonce check: with only the
     * one-time-password scope it can never authenticate a request, so keeping it would only
     * leave a permanent credential in the reader's Apps list.
     */
    suspend fun handleRedirect(uri: Uri): Result = withContext(Dispatchers.IO) {
        if (!isAuthRedirect(uri)) return@withContext Result.Stale
        val payloadParam = uri.getQueryParameter("payload")?.takeIf(String::isNotBlank)
            ?: return@withContext Result.Stale
        val decrypted = tryDecrypt(payloadParam) ?: return@withContext Result.Stale
        val payload = runCatching {
            io.github.baba983.nativedo.core.network.NetworkJson.instance
                .parseToJsonElement(decrypted).jsonObject
        }.getOrNull() ?: return@withContext Result.Stale
        val returnedNonce = payload["nonce"]?.jsonPrimitive?.contentOrNull
        val pendingNonce = keyStore.loadPendingBrowserNonce()
        if (pendingNonce.isNullOrBlank() || returnedNonce != pendingNonce) {
            return@withContext Result.Stale
        }
        // This return belongs to the pending attempt; consume the nonce whatever happens next.
        keyStore.clearPendingBrowserNonce()
        val apiKey = payload["key"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
            ?: return@withContext Result.Failed
        try {
            val otpParam = uri.getQueryParameter("oneTimePassword")?.takeIf(String::isNotBlank)
            val otp = otpParam?.let { tryDecrypt(it) }
            if (otp.isNullOrBlank() || !OTP_TOKEN.matches(otp)) {
                DeviceLoginDiagnostics.record("browser_auth_failed", "reason" to "otp_unusable")
                return@withContext Result.Failed
            }
            val csrfToken = api.fetchCsrfToken()
            if (csrfToken.isNullOrBlank()) {
                DeviceLoginDiagnostics.record("browser_auth_failed", "reason" to "csrf_unavailable")
                return@withContext Result.Failed
            }
            if (!api.redeemOtp(otp, csrfToken)) {
                DeviceLoginDiagnostics.record("browser_auth_failed", "reason" to "redeem_rejected")
                return@withContext Result.Failed
            }
            val identity = api.probeCookieIdentity()
            if (identity == null || identity.username.isBlank()) {
                DeviceLoginDiagnostics.record("browser_auth_failed", "reason" to "identity_unconfirmed")
                return@withContext Result.Failed
            }
            val username = identity.username
            finalizeLogin(username, identity.displayName, identity.avatarTemplate)
            DeviceLoginDiagnostics.record("browser_auth_succeeded")
            Result.Success(username)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            DeviceLoginDiagnostics.record(
                "browser_auth_failed",
                "reason" to error.javaClass.simpleName,
            )
            Result.Failed
        } finally {
            runCatching { api.revoke(apiKey) }
        }
    }

    /** Fire-and-forget variant for the activity's deep-link entry points. */
    fun handleRedirectAsync(uri: Uri, onResult: (Result) -> Unit) {
        scope.launch {
            val result = runCatching { handleRedirect(uri) }
                .getOrElse { Result.Failed }
            withContext(Dispatchers.Main) { onResult(result) }
        }
    }

    private fun tryDecrypt(base64Payload: String): String? = runCatching {
        val compact = base64Payload.replace(WHITESPACE, "")
        val sealed = compact.decodeBase64()?.toByteArray() ?: return null
        String(loginKey.open(sealed).bytes, Charsets.UTF_8)
    }.getOrNull()

    companion object {
        const val AUTH_REDIRECT = "discourse://auth_redirect"
        const val SCOPES = "one_time_password"
        const val BROWSER_AUTH_APPLICATION_NAME = "NativeDo（linux.do 客户端）"

        private val WHITESPACE = Regex("\\s+")
        private val OTP_TOKEN = Regex("^[0-9a-f]+$")

        fun isAuthRedirect(uri: Uri?): Boolean =
            uri != null && uri.scheme == "discourse" && uri.host == "auth_redirect"

        private fun newNonce(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun publicKeyPem(publicKey: PublicKey): String {
            val encoded = publicKey.encoded.toByteString().base64()
            return buildString {
                append("-----BEGIN PUBLIC KEY-----")
                encoded.chunked(64).forEach { append('\n').append(it) }
                append("\n-----END PUBLIC KEY-----")
            }
        }
    }
}
