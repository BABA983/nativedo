package io.github.baba983.nativedo.core.network

/**
 * A refusal the site itself sent, carrying the status that delivered it.
 *
 * It is an [java.io.IOException], so a caller that only cares that the request failed keeps
 * working; it is typed so a screen can tell a permission refusal from a logout, a challenge or a
 * plain outage instead of reading the message back.
 */
open class DiscourseRefusalException(
    val status: Int,
    message: String,
    cause: Throwable? = null,
) : java.io.IOException(message, cause)

/**
 * The site wants a signed-in reader where a device key does not reach: the request went out without
 * it, so the answer says nothing about the key. Only a web login opens these routes.
 */
class WebLoginRequiredException(cause: Throwable) :
    DiscourseRefusalException(403, "这个功能需要网页登录", cause)
