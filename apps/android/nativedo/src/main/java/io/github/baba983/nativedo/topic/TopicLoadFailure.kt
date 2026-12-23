package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.network.DiscourseRefusalException
import io.github.baba983.nativedo.core.network.SessionChangedException
import io.github.baba983.nativedo.core.network.SessionRecoveryRequiredException
import io.github.baba983.nativedo.core.session.LoginRequiredException
import io.github.baba983.nativedo.core.session.SessionLoggedOutException
import retrofit2.HttpException

/**
 * Why a topic read did not arrive, in the terms the reader can act on. The distinction is the whole
 * point: a challenge and a lost session can be dealt with in the login WebView and the read tried
 * again, a refusal cannot, and an outage is neither.
 */
enum class TopicLoadFailure {
    /** The edge wants a browser challenge solved; the login WebView is the way through. */
    Challenge,

    /** The session is gone, or was never usable; the login WebView is the way back. */
    LoginRequired,

    /** The site answered and said no (403): a permission refusal, not a session problem. */
    Forbidden,

    /** The site asked for less traffic (429). */
    RateLimited,

    /** The request never reached the site, or its answer never arrived. */
    Network,

    Unknown;

    companion object {
        @JvmStatic
        fun of(error: Throwable): TopicLoadFailure = when {
            error is SessionRecoveryRequiredException -> Challenge
            error is LoginRequiredException || error is SessionLoggedOutException -> LoginRequired
            error is DiscourseRefusalException && error.status == 429 -> RateLimited
            error is DiscourseRefusalException -> Forbidden
            error is java.io.IOException -> Network
            else -> Unknown
        }

        /**
         * The reason a dialog or a note gives for [error]. The site's own words stay as it wrote them,
         * and so do sentences the app wrote for the reader; a library's English line is replaced, and
         * is in the log for whoever needs it.
         */
        @JvmStatic
        fun textOf(error: Throwable): String {
            val said = error.message.orEmpty()
            return when {
                of(error) == LoginRequired -> "登录已失效，请重新登录"
                error is SessionChangedException -> "登录状态已改变，请重试"
                error is HttpException && error.code() < 500 -> "网站没有接受这次请求（${error.code()}）"
                error is HttpException -> "网站暂时出错（${error.code()}），请稍后重试"
                said.isNotBlank() && error.cause is HttpException -> said
                said.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } -> said
                error is java.io.IOException -> "没有收到网站的回应，请检查网络后重试"
                else -> "出了点问题，请重试"
            }
        }
    }
}