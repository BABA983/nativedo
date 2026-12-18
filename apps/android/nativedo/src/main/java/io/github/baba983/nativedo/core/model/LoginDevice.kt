package io.github.baba983.nativedo.core.model

/**
 * One signed-in session from `user_auth_tokens` on the reader's own `GET /u/{username}.json`.
 * The site names the browser, OS and device itself and gives a coarse location; the client
 * never carries `client_ip`, so the address stays out of the model and off the screen.
 */
data class LoginDevice(
    /** The token (or device group) id `revoke-auth-token` takes as `token_id`. */
    val id: Long,
    val browser: String,
    val os: String,
    val device: String,
    val location: String,
    /** `seen_at` in epoch seconds; 0 when the site gave none it could parse. */
    val seenAt: Long,
    /** `is_active`: the session this app reads with. The site refuses to revoke it. */
    val current: Boolean,
)
