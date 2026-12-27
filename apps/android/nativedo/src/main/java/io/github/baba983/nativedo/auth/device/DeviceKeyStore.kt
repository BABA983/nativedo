package io.github.baba983.nativedo.auth.device

import android.content.SharedPreferences
import io.github.baba983.nativedo.core.session.AndroidKeystoreCipher
import io.github.baba983.nativedo.core.session.CredentialCipher

/**
 * Resting place for a device-flow User API Key: the key itself is sealed with the
 * AndroidKeyStore AES/GCM key ([AndroidKeystoreCipher]), its client id and metadata are plain.
 * Whether the key is also the live credential is a separate switch on this store
 * ([isKeyModeEnabled]): the network layer and the session coordinator read it live, and a
 * WebView cookie login turns it back off.
 */
class DeviceKeyStore(
    private val prefs: SharedPreferences? = null,
    private val cipher: CredentialCipher = AndroidKeystoreCipher,
) {

    data class StoredKey(
        val key: String,
        val clientId: String,
        val scopes: List<String>,
        val expiresAt: String?,
        val savedAtMillis: Long,
    )

    /** Used when there is no preference file (tests, previews); never the device path. */
    private var inMemory: StoredKey? = null
    private var inMemoryKeyMode = false
    private var inMemoryBrowserNonce: String? = null

    /**
     * The nonce of the browser-authorization login currently in flight. Persisted (not just
     * in memory) because the return deep link can cold-start the process after the browser
     * interlude; a consumed nonce is cleared by the flow that used it.
     */
    fun savePendingBrowserNonce(nonce: String) {
        inMemoryBrowserNonce = nonce
        prefs?.edit()?.putString(KEY_BROWSER_NONCE, nonce)?.apply()
    }

    fun loadPendingBrowserNonce(): String? =
        prefs?.getString(KEY_BROWSER_NONCE, null) ?: inMemoryBrowserNonce

    fun clearPendingBrowserNonce() {
        inMemoryBrowserNonce = null
        prefs?.edit()?.remove(KEY_BROWSER_NONCE)?.apply()
    }

    /**
     * Whether the stored key is the app's live credential (the reader entered the app with it),
     * as opposed to merely saved from an experiment. The session coordinator and the key
     * interceptor read this live, so entering/leaving key mode needs no client rebuild.
     */
    fun isKeyModeEnabled(): Boolean =
        prefs?.getBoolean(KEY_MODE, false) ?: inMemoryKeyMode

    fun setKeyModeEnabled(enabled: Boolean) {
        inMemoryKeyMode = enabled
        prefs?.edit()?.putBoolean(KEY_MODE, enabled)?.apply()
    }

    @Synchronized
    fun save(
        key: String,
        clientId: String,
        scopes: List<String>,
        expiresAt: String?,
        savedAtMillis: Long,
    ): Boolean {
        if (key.isBlank()) return false
        if (prefs == null) {
            inMemory = StoredKey(key, clientId, scopes, expiresAt, savedAtMillis)
            return true
        }
        val sealed = cipher.encrypt(key) ?: return false
        prefs.edit()
            .putString(KEY_API_KEY, sealed)
            .putString(KEY_CLIENT_ID, clientId)
            .putString(KEY_SCOPES, scopes.joinToString(","))
            .putString(KEY_EXPIRES_AT, expiresAt)
            .putLong(KEY_SAVED_AT, savedAtMillis)
            .apply()
        return true
    }

    fun load(): StoredKey? {
        if (prefs == null) return inMemory
        val sealed = prefs.getString(KEY_API_KEY, null) ?: return null
        val key = cipher.decrypt(sealed) ?: return null
        return StoredKey(
            key = key,
            clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty(),
            scopes = prefs.getString(KEY_SCOPES, "").orEmpty().split(",").filter(String::isNotBlank),
            expiresAt = prefs.getString(KEY_EXPIRES_AT, null),
            savedAtMillis = prefs.getLong(KEY_SAVED_AT, 0L),
        )
    }

    fun hasKey(): Boolean = load()?.key?.isNotBlank() == true

    @Synchronized
    fun clearIfCurrent(expected: StoredKey): Boolean {
        if (load() != expected) return false
        clear()
        return true
    }

    @Synchronized
    fun clear() {
        inMemory = null
        inMemoryKeyMode = false
        inMemoryBrowserNonce = null
        prefs?.edit()
            ?.remove(KEY_BROWSER_NONCE)
            ?.remove(KEY_MODE)
            ?.remove(KEY_API_KEY)
            ?.remove(KEY_CLIENT_ID)
            ?.remove(KEY_SCOPES)
            ?.remove(KEY_EXPIRES_AT)
            ?.remove(KEY_SAVED_AT)
            ?.apply()
    }

    private companion object {
        const val KEY_BROWSER_NONCE = "browser_auth_nonce"
        const val KEY_MODE = "key_mode_enabled"
        const val KEY_API_KEY = "api_key"
        const val KEY_CLIENT_ID = "client_id"
        const val KEY_SCOPES = "scopes"
        const val KEY_EXPIRES_AT = "expires_at"
        const val KEY_SAVED_AT = "saved_at"
    }
}
