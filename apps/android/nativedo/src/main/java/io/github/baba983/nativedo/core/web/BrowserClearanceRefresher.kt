package io.github.baba983.nativedo.core.web

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.baba983.nativedo.core.session.SessionDiagnostics
import io.github.baba983.nativedo.core.session.SharedCookieJar
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/**
 * Re-mints `cf_clearance` through the one network stack Cloudflare trusts.
 *
 * <p>Native OkHttp and the WebView share one cookie store but not one TLS fingerprint. Proactive
 * renewal keeps a hidden same-origin Turnstile widget alive while the reader is signed in, in the
 * foreground and already has a clearance. It never starts a first verification: without an existing
 * clearance, the normal login/challenge flow remains responsible.</p>
 *
 * <p>The reactive [refresh] path is deliberately lazy and remains available when a native request
 * is challenged before proactive renewal has helped. The two paths never keep a WebView alive at the
 * same time.</p>
 */
class BrowserClearanceRefresher(
    private val appContext: Context,
    private val baseUrl: String,
    private val userAgent: String,
    private val cookieJar: SharedCookieJar,
) {
    private val mutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val siteUrl = baseUrl.toHttpUrl()
    private var lastAttemptAt = 0L
    private var lastSuccessAt = 0L

    @Volatile
    private var foreground = false

    @Volatile
    private var sitekey: String? = null

    // Proactive state is main-thread confined. CookieManager is the only cookie store, so a renewed
    // value is immediately visible to OkHttp and no boundary copy is needed.
    private var proactiveWebView: WebView? = null
    private var proactiveGeneration = 0
    private var proactiveBaseline: String? = null
    private var proactiveLastAdvanceAt = 0L
    private var proactiveLastAttemptAt = 0L
    private var proactiveLastSuccessAt = 0L
    private var proactiveFailureStreak = 0
    private var proactiveStaleReloads = 0
    private var proactiveInitialTimeout: Runnable? = null
    private var proactivePoll: Runnable? = null
    private var proactiveRetry: Runnable? = null
    private var proactiveSettle: Runnable? = null

    @Volatile
    private var reactiveRefreshRunning = false
    private var proactiveWidgetReady = false

    /** Learns the Turnstile sitekey from homepage or challenge HTML without retaining the HTML. */
    fun updateSitekeyFromHtml(html: String?) {
        val extracted = ClearanceRenewalPolicy.extractSitekey(html) ?: return
        if (sitekey == extracted) return
        sitekey = extracted
        mainHandler.post {
            if (proactiveWebView != null) stopProactiveLocked()
            maybeStartProactive()
        }
    }

    fun onForeground() {
        foreground = true
        mainHandler.post(::maybeStartProactive)
    }

    fun onBackground() {
        foreground = false
        mainHandler.post(::stopProactiveLocked)
    }

    fun onSessionChanged(authenticated: Boolean) {
        mainHandler.post {
            if (authenticated) {
                maybeStartProactive()
            } else {
                stopProactiveLocked()
                proactiveLastAttemptAt = 0L
                proactiveLastSuccessAt = 0L
                proactiveFailureStreak = 0
            }
        }
    }

    /**
     * @return true when the shared jar now holds a clearance the caller can retry with. A false
     * result means "do not replay"; the visible recovery flow still gets the same cookies it had
     * before.
     */
    suspend fun refresh(): Boolean {
        if (!cookieJar.hasAuthenticatedCookies()) {
            stopProactiveOnMain()
            return false
        }
        return mutex.withLock {
            reactiveRefreshRunning = true
            try {
                // A challenge takes precedence over the background widget. Destroy it before
                // creating the temporary recovery WebView so two browser stacks never race.
                stopProactiveOnMain()
                val now = System.currentTimeMillis()
                val incumbent = cookieJar.cfClearance(siteUrl)
                if (lastSuccessAt != 0L && now - lastSuccessAt < SUCCESS_QUIET_MILLIS &&
                    incumbent != null
                ) {
                    return@withLock true
                }
                if (lastAttemptAt != 0L && now - lastAttemptAt < ATTEMPT_COOLDOWN_MILLIS) {
                    return@withLock false
                }
                lastAttemptAt = now
                SessionDiagnostics.record("clearance_refresh_started", cookieJar.revision())
                val loaded = loadHomePage(incumbent)
                if (loaded) cookieJar.flush()
                val refreshed = cookieJar.cfClearance(siteUrl)
                val usable = loaded && refreshed != null
                if (usable) {
                    lastSuccessAt = System.currentTimeMillis()
                    SessionDiagnostics.record("clearance_refresh_succeeded", cookieJar.revision())
                } else {
                    SessionDiagnostics.record("clearance_refresh_failed", cookieJar.revision(), accepted = false)
                }
                usable
            } finally {
                reactiveRefreshRunning = false
                scheduleProactiveRestart()
            }
        }
    }

    private fun scheduleProactiveRestart() {
        mainHandler.post(::maybeStartProactive)
    }

    private suspend fun stopProactiveOnMain() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopProactiveLocked()
        } else {
            withContext(Dispatchers.Main.immediate) { stopProactiveLocked() }
        }
    }

    private fun maybeStartProactive() {
        if (reactiveRefreshRunning || proactiveWebView != null) return
        val key = sitekey ?: return
        val now = System.currentTimeMillis()
        val decision = ClearanceRenewalPolicy.decision(
            ClearanceRenewalState(
                nowMillis = now,
                foreground = foreground,
                authenticated = cookieJar.hasAuthenticatedCookies(),
                hasClearance = cookieJar.cfClearance(siteUrl) != null,
                sitekey = key,
                webViewRunning = false,
                lastAttemptMillis = proactiveLastAttemptAt,
                lastSuccessMillis = proactiveLastSuccessAt,
                failureStreak = proactiveFailureStreak,
            ),
        )
        if (decision != ClearanceRenewalDecision.START) return
        startProactiveLocked(key)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun startProactiveLocked(key: String) {
        val generation = ++proactiveGeneration
        val webView = runCatching { WebView(appContext) }.getOrNull()
        if (webView == null) {
            failProactive(generation, null)
            return
        }
        proactiveWebView = webView
        proactiveLastAttemptAt = System.currentTimeMillis()
        proactiveBaseline = cookieJar.cfClearance(siteUrl)
        proactiveLastAdvanceAt = proactiveLastAttemptAt
        proactiveStaleReloads = 0
        SessionDiagnostics.record("clearance_proactive_started", cookieJar.revision())
        proactiveWidgetReady = false

        runCatching {
            webView.visibility = View.GONE
            webView.layout(0, 0, 320, 100)
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                userAgentString = this@BrowserClearanceRefresher.userAgent
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
            webView.addJavascriptInterface(
                object {
                    @Suppress("unused")
                    @android.webkit.JavascriptInterface
                    fun onSignal(type: String) {
                        mainHandler.post { handleProactiveSignal(generation, webView, type) }
                    }
                },
                PROACTIVE_BRIDGE,
            )
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    if (view !== proactiveWebView || generation != proactiveGeneration) return
                    if (!isDiscourseSameOrigin(url, baseUrl) || isChallengePath(url)) return
                    markProactivePageReady(generation, webView)
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (request.isForMainFrame) failProactive(generation, webView)
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    failProactive(generation, webView)
                    return true
                }
            }
            scheduleProactiveInitialTimeout(generation, webView)
            scheduleProactivePoll(generation, webView)
            webView.loadDataWithBaseURL(
                siteUrl.toString(),
                buildTurnstileHtml(key),
                "text/html",
                "UTF-8",
                null,
            )
        }.onFailure {
            failProactive(generation, webView)
        }
    }

    private fun handleProactiveSignal(generation: Int, webView: WebView, type: String) {
        if (webView !== proactiveWebView || generation != proactiveGeneration) return
        when (type) {
            "token", "expired" -> pollForClearance(generation, webView, attempt = 0)
            "ready" -> proactiveWidgetReady = true
            "rendered" -> {
                proactiveWidgetReady = true
                markProactivePageReady(generation, webView)
            }
            "page" -> markProactivePageReady(generation, webView)
            "error", "timeout", "unsupported" -> failProactive(generation, webView)
        }
    }

    private fun markProactivePageReady(generation: Int, webView: WebView) {
        if (webView !== proactiveWebView || generation != proactiveGeneration || !proactiveWidgetReady) return
        if (cookieJar.cfClearance(siteUrl) == null) {
            failProactive(generation, webView)
            return
        }
        proactiveLastSuccessAt = System.currentTimeMillis()
        proactiveFailureStreak = 0
        proactiveInitialTimeout?.let(mainHandler::removeCallbacks)
        proactiveInitialTimeout = null
    }

    private fun pollForClearance(generation: Int, webView: WebView, attempt: Int) {
        if (webView !== proactiveWebView || generation != proactiveGeneration) return
        val current = cookieJar.cfClearance(siteUrl)
        if (current == null) {
            failProactive(generation, webView)
            return
        }
        if (current != proactiveBaseline) {
            markProactiveAdvanced(generation, webView, current)
            return
        }
        if (attempt >= CLEARANCE_SETTLE_ATTEMPTS) {
            failProactive(generation, webView)
            return
        }
        proactiveSettle?.let(mainHandler::removeCallbacks)
        val next = Runnable { pollForClearance(generation, webView, attempt + 1) }
        proactiveSettle = next
        mainHandler.postDelayed(next, COOKIE_SETTLE_MILLIS)
    }

    private fun markProactiveAdvanced(generation: Int, webView: WebView, value: String) {
        if (webView !== proactiveWebView || generation != proactiveGeneration) return
        cookieJar.flush()
        proactiveBaseline = value
        proactiveLastAdvanceAt = System.currentTimeMillis()
        proactiveLastSuccessAt = proactiveLastAdvanceAt
        proactiveFailureStreak = 0
        proactiveStaleReloads = 0
        proactiveInitialTimeout?.let(mainHandler::removeCallbacks)
        proactiveInitialTimeout = null
        proactiveSettle?.let(mainHandler::removeCallbacks)
        proactiveSettle = null
        SessionDiagnostics.record("clearance_proactive_succeeded", cookieJar.revision())
    }

    private fun scheduleProactiveInitialTimeout(generation: Int, webView: WebView) {
        val timeout = Runnable { failProactive(generation, webView) }
        proactiveInitialTimeout = timeout
        mainHandler.postDelayed(timeout, ClearanceRenewalPolicy.INITIAL_TIMEOUT_MILLIS)
    }

    private fun scheduleProactivePoll(generation: Int, webView: WebView) {
        val poll = object : Runnable {
            override fun run() {
                if (webView !== proactiveWebView || generation != proactiveGeneration) return
                if (!foreground || !cookieJar.hasAuthenticatedCookies() || cookieJar.cfClearance(siteUrl) == null) {
                    stopProactiveLocked()
                    return
                }
                val current = cookieJar.cfClearance(siteUrl)
                if (current != null && current != proactiveBaseline) {
                    markProactiveAdvanced(generation, webView, current)
                } else if (ClearanceRenewalPolicy.isStale(
                        System.currentTimeMillis(),
                        proactiveLastAdvanceAt,
                    )
                ) {
                    reloadOrFailProactive(generation, webView)
                }
                if (webView === proactiveWebView && generation == proactiveGeneration) {
                    mainHandler.postDelayed(this, ClearanceRenewalPolicy.POLL_INTERVAL_MILLIS)
                }
            }
        }
        proactivePoll = poll
        mainHandler.postDelayed(poll, ClearanceRenewalPolicy.POLL_INTERVAL_MILLIS)
    }

    private fun reloadOrFailProactive(generation: Int, webView: WebView) {
        if (webView !== proactiveWebView || generation != proactiveGeneration) return
        if (proactiveStaleReloads >= ClearanceRenewalPolicy.MAX_STALE_RELOADS) {
            failProactive(generation, webView)
            return
        }
        val key = sitekey ?: return
        proactiveStaleReloads++
        proactiveLastAdvanceAt = System.currentTimeMillis()
        proactiveWidgetReady = false
        SessionDiagnostics.record("clearance_proactive_stale", cookieJar.revision())
        runCatching {
            webView.loadDataWithBaseURL(
                siteUrl.toString(),
                buildTurnstileHtml(key),
                "text/html",
                "UTF-8",
                null,
            )
        }.onFailure { failProactive(generation, webView) }
    }

    private fun failProactive(generation: Int, webView: WebView?) {
        if (generation != proactiveGeneration) return
        if (webView != null && webView !== proactiveWebView) return
        proactiveFailureStreak++
        stopProactiveLocked()
        SessionDiagnostics.record("clearance_proactive_failed", cookieJar.revision(), accepted = false)
        val retry = Runnable { maybeStartProactive() }
        proactiveRetry = retry
        mainHandler.postDelayed(retry, ClearanceRenewalPolicy.retryDelayMillis(proactiveFailureStreak))
    }

    private fun stopProactiveLocked() {
        proactiveGeneration++
        proactiveInitialTimeout?.let(mainHandler::removeCallbacks)
        proactivePoll?.let(mainHandler::removeCallbacks)
        proactiveRetry?.let(mainHandler::removeCallbacks)
        proactiveSettle?.let(mainHandler::removeCallbacks)
        proactiveInitialTimeout = null
        proactivePoll = null
        proactiveRetry = null
        proactiveSettle = null
        proactiveWebView?.let { view ->
            runCatching {
                view.stopLoading()
                view.loadUrl("about:blank")
                view.destroy()
            }
        }
        proactiveWebView = null
        proactiveBaseline = null
        proactiveWidgetReady = false
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun loadHomePage(previousClearance: String?): Boolean =
        try {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { continuation ->
                    var completed = false
                    var challengeSeen = false
                    var settleJob: Runnable? = null
                    var pollCount = 0
                    val webView = WebView(appContext)
                    lateinit var timeout: Runnable

                    fun finish(loaded: Boolean) {
                        if (completed) return
                        completed = true
                        mainHandler.removeCallbacks(timeout)
                        settleJob?.let(mainHandler::removeCallbacks)
                        runCatching {
                            webView.stopLoading()
                            webView.loadUrl("about:blank")
                            webView.destroy()
                        }
                        if (continuation.isActive) continuation.resume(loaded)
                    }

                    timeout = Runnable { finish(false) }
                    mainHandler.postDelayed(timeout, LOAD_TIMEOUT_MILLIS)
                    continuation.invokeOnCancellation {
                        mainHandler.post {
                            if (completed) return@post
                            completed = true
                            mainHandler.removeCallbacks(timeout)
                            settleJob?.let(mainHandler::removeCallbacks)
                            runCatching {
                                webView.stopLoading()
                                webView.destroy()
                            }
                        }
                    }

                    webView.visibility = View.GONE
                    webView.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        userAgentString = this@BrowserClearanceRefresher.userAgent
                        cacheMode = WebSettings.LOAD_DEFAULT
                    }
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

                    fun schedulePoll(delayMillis: Long, job: Runnable) {
                        if (completed) return
                        settleJob?.let(mainHandler::removeCallbacks)
                        settleJob = job
                        mainHandler.postDelayed(job, delayMillis)
                    }

                    fun pollForClearance() {
                        if (completed) return
                        pollCount += 1
                        val minted = cookieJar.cfClearance(siteUrl)
                            ?.let { it != previousClearance } == true
                        if (minted) {
                            finish(true)
                            return
                        }
                        if (pollCount >= MAX_POLL_ATTEMPTS) {
                            finish(false)
                            return
                        }
                        schedulePoll(COOKIE_SETTLE_MILLIS, Runnable { pollForClearance() })
                    }

                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                            if (completed) return
                            challengeSeen = false
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (completed || !isDiscourseSameOrigin(url, baseUrl)) return
                            if (isChallengePath(url)) return
                            if (challengeSeen) {
                                schedulePoll(0, Runnable { pollForClearance() })
                                return
                            }
                            finish(true)
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError,
                        ) {
                            if (request.isForMainFrame) challengeSeen = true
                        }

                        override fun onReceivedHttpError(
                            view: WebView,
                            request: WebResourceRequest,
                            errorResponse: WebResourceResponse,
                        ) {
                            if (request.isForMainFrame &&
                                errorResponse.statusCode in setOf(403, 429, 503)
                            ) {
                                challengeSeen = true
                            }
                        }
                    }

                    schedulePoll(INITIAL_POLL_MILLIS, Runnable { pollForClearance() })
                    webView.loadUrl(baseUrl.trimEnd('/') + "/")
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            false
        }

    private fun isChallengePath(url: String): Boolean {
        val path = runCatching { android.net.Uri.parse(url).path.orEmpty() }.getOrDefault("")
        return path.startsWith("/cdn-cgi/") || path == "/challenge" || path.startsWith("/challenge/")
    }

    private fun buildTurnstileHtml(key: String): String {
        val encodedKey = JSONObject.quote(key)
        return """
<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <style>html,body{margin:0;background:transparent}#turnstile{width:300px;min-height:65px}</style>
  <script>
    function signal(type) {
      if (window.$PROACTIVE_BRIDGE) window.$PROACTIVE_BRIDGE.onSignal(type);
    }
    window.__nativeDoTurnstileReady = function() {
      signal('ready');
      try {
        if (!window.turnstile) { signal('error'); return; }
        window.turnstile.render('#turnstile', {
          sitekey: $encodedKey,
          appearance: 'interaction-only',
          'refresh-expired': 'auto',
          'refresh-timeout': 'auto',
          callback: function() { signal('token'); },
          'expired-callback': function() { signal('expired'); },
          'timeout-callback': function() { signal('timeout'); },
          'error-callback': function() { signal('error'); },
          'unsupported-callback': function() { signal('unsupported'); }
        });
        signal('rendered');
      } catch (error) {
        signal('error');
      }
    };
  </script>
  <script src="https://challenges.cloudflare.com/turnstile/v0/api.js?onload=__nativeDoTurnstileReady" async defer></script>
</head>
<body><div id="turnstile"></div></body>
</html>
""".trimIndent()
    }

    private companion object {
        const val PROACTIVE_BRIDGE = "NativeDoClearance"
        const val LOAD_TIMEOUT_MILLIS = 12_000L
        const val INITIAL_POLL_MILLIS = 800L
        const val COOKIE_SETTLE_MILLIS = 400L
        const val CLEARANCE_SETTLE_ATTEMPTS = 20
        const val MAX_POLL_ATTEMPTS = 20
        const val ATTEMPT_COOLDOWN_MILLIS = 15_000L
        const val SUCCESS_QUIET_MILLIS = 60_000L
    }
}
