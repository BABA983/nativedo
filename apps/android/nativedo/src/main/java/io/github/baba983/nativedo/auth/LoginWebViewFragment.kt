package io.github.baba983.nativedo.auth

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.net.http.SslError
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.URLUtil
import android.widget.FrameLayout
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.R
import io.github.baba983.nativedo.core.di.AppContainer
import org.telegram.ui.ActionBar.BackDrawable
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ActionBar.ThemeDescription
import org.telegram.ui.ArticleViewer
import org.telegram.ui.Components.Bulletin
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.LineProgressView
import org.telegram.messenger.browser.Browser
import org.telegram.messenger.AndroidUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import io.github.baba983.nativedo.core.web.DISCOURSE_ASSETS_ICONS_SCRIPT
import io.github.baba983.nativedo.core.web.decodeJavascriptString
import io.github.baba983.nativedo.core.web.isDiscourseSameOrigin
import io.github.baba983.nativedo.core.web.saveDiscourseSvgSpriteMarkup
import java.util.IdentityHashMap
import java.util.Collections

private const val NETWORK_ITEM = 2

class LoginWebViewFragment @JvmOverloads constructor(
    /** What to do once the session is usable; the gate uses it to move on to the topic list. */
    private val onAuthenticated: Runnable? = null,
    /** Recovery is an explicit user completion, never inferred from existing login cookies. */
    private val recoveryMode: Boolean = false,
) : BaseFragment() {
    private val fragmentScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var appContainer: AppContainer
    private var webView: WebView? = null
    private var webRoot: FrameLayout? = null
    private var progressView: LineProgressView? = null
    private var errorContainer: ArticleViewer.ErrorContainer? = null
    private var restoreJob: Job? = null
    private var progressJob: Job? = null
    private var hasFinished = false
    /** The clearance value when this page opened; a change is the solved challenge. */
    private var clearanceBaseline: String? = null
    private var rendererGone = false
    /** The reader went to the network settings from a page that had failed to load. */
    private var retryOnReturn = false
    private var failedUrl: String? = null
    private var navigationGeneration = 0
    private var failedNavigationGeneration = -1
    private var hasWebHistory = false
    private val popupWebViews = Collections.newSetFromMap(IdentityHashMap<WebView, Boolean>())

    @SuppressLint("SetJavaScriptEnabled")
    override fun createView(context: Context): View {
        actionBar.setBackButtonDrawable(BackDrawable(false))
        actionBar.setTitle(context.getString(if (recoveryMode) R.string.verification_webview_title else R.string.login_webview_title))
        if (recoveryMode) {
            actionBar.setSubtitle(context.getString(R.string.verification_webview_hint))
            actionBar.createMenu().addItem(1, context.getString(R.string.verification_complete))
        } else {
            // The alternatives to typing a password here: approve in the reader's own
            // signed-in browser and return with a cookie session (browser authorization),
            // or enter with a device-flow key (device code).
        }
        // Without a session this page is all there is, so what it takes to load it is reachable here.
        actionBar.createMenu().addItem(NETWORK_ITEM, org.telegram.messenger.R.drawable.msg_settings)
            .contentDescription = "网络设置"
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1 && onBackPressed(false)) {
                    finishFragment()
                } else if (id == NETWORK_ITEM) {
                    retryOnReturn = failedUrl != null
                    presentFragment(io.github.baba983.nativedo.settings.SettingsFragment.network())
                } else if (id == 1 && recoveryMode) {
                    completeVerification()
                }
            }
        })

        appContainer = NativeDo.container(context)

        val root = FrameLayout(context).apply {
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite))
        }
        webRoot = root
        val lineProgressView = LineProgressView(context).apply {
            setProgressColor(Theme.getColor(Theme.key_featuredStickers_addButton))
            setProgress(0f, false)
        }
        progressView = lineProgressView
        val telegramErrorContainer = ArticleViewer.ErrorContainer(context).apply {
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite))
            setDark(false, false)
            buttonView.setOnClickListener { retryFailedPage() }
        }
        errorContainer = telegramErrorContainer
        root.addView(telegramErrorContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, 0))
        root.addView(lineProgressView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 2f))

        val loginWebView = createLoginWebView(context, root)
        loadAfterCookieSync(loginWebView, initialUrl())
        if (recoveryMode) {
            clearanceBaseline = appContainer.cookieJar.cfClearance()
            startClearanceWatch(loginWebView)
        }
        if (!recoveryMode) {
            // The device-code alternative, offered where the reader actually is: approve in
            // any signed-in browser and enter with the returned key, no password form here.
            // Decorative only: a failure here must never take the login page itself down.
            runCatching {
            val browserLoginButton = android.widget.Button(context).apply {
                text = "浏览器授权登录"
                textSize = 15f
                isAllCaps = false
                setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = AndroidUtilities.dp(24f).toFloat()
                    setColor(Theme.getColor(Theme.key_featuredStickers_addButton))
                }
                setPadding(
                    AndroidUtilities.dp(24f),
                    AndroidUtilities.dp(10f),
                    AndroidUtilities.dp(24f),
                    AndroidUtilities.dp(10f),
                )
                setOnClickListener {
                    startBrowserAuthLogin()
                }
            }
            root.addView(
                browserLoginButton,
                LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT,
                    LayoutHelper.WRAP_CONTENT,
                    android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL,
                ).apply {
                    bottomMargin = AndroidUtilities.navigationBarHeight + AndroidUtilities.dp(76f)
                },
            )
            browserLoginButton.bringToFront()
            val deviceLoginButton = android.widget.Button(context).apply {
                text = "使用设备码登录"
                textSize = 15f
                isAllCaps = false
                setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = AndroidUtilities.dp(24f).toFloat()
                    setColor(Theme.getColor(Theme.key_windowBackgroundWhite))
                }
                setPadding(
                    AndroidUtilities.dp(24f),
                    AndroidUtilities.dp(10f),
                    AndroidUtilities.dp(24f),
                    AndroidUtilities.dp(10f),
                )
                setOnClickListener {
                    presentFragment(io.github.baba983.nativedo.auth.device.DeviceLoginFragment())
                }
            }
            root.addView(
                deviceLoginButton,
                LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT,
                    LayoutHelper.WRAP_CONTENT,
                    android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL,
                ).apply {
                    bottomMargin = AndroidUtilities.navigationBarHeight + AndroidUtilities.dp(16f)
                },
            )
            deviceLoginButton.bringToFront()
            }.onFailure { error ->
                org.telegram.messenger.FileLog.e("device login button failed", error)
            }
        }
        fragmentView = root
        return root
    }

    /** Opens the classic User API Key authorization page in the reader's own browser. */
    private fun startBrowserAuthLogin() {
        val activity = getParentActivity() ?: return
        appContainer.browserAuthLoginController.startBrowserAuthorization(activity)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createLoginWebView(context: Context, root: FrameLayout): WebView {
        val loginWebView = LoginWebViewFactory.create(context, appContainer.userAgent)
        LoginWebViewFactory.configureCookies(loginWebView)

        webView = loginWebView
        rendererGone = false
        hasWebHistory = false

        loginWebView.webChromeClient = createLoginWebChromeClient(loginWebView)
        loginWebView.webViewClient = createLoginWebViewClient()
        loginWebView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            handleLoginDownload(
                context = context,
                url = url,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
            )
        }
        root.addView(
            loginWebView,
            0,
            LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, 0),
        )
        errorContainer?.bringToFront()
        progressView?.bringToFront()
        return loginWebView
    }

    private fun createLoginWebChromeClient(owner: WebView): WebChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (view !== webView) return
            val lineProgressView = progressView ?: return
            val progress = (newProgress / 100f).coerceIn(0f, 1f)
            if (progress < lineProgressView.currentProgress) {
                lineProgressView.setProgress(0f, false)
            }
            lineProgressView.setProgress(progress, true)
            if (newProgress >= 100) progressJob?.cancel()
        }

        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message,
        ): Boolean {
            if (view !== owner || view !== webView || !isUserGesture) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val popup = WebView(view.context)
            popupWebViews += popup
            popup.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(popupView: WebView, request: WebResourceRequest): Boolean {
                    consumePopupNavigation(popupView, request.url.toString())
                    return true
                }

                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(popupView: WebView, url: String): Boolean {
                    consumePopupNavigation(popupView, url)
                    return true
                }

                override fun onPageStarted(popupView: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    if (!url.equals("about:blank", ignoreCase = true)) {
                        consumePopupNavigation(popupView, url)
                    }
                }

                override fun onRenderProcessGone(popupView: WebView, detail: RenderProcessGoneDetail?): Boolean {
                    destroyPopupWebView(popupView)
                    return true
                }
            }
            transport.webView = popup
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            destroyPopupWebView(window)
        }

        override fun onShowFileChooser(
            webView: WebView,
            filePathCallback: android.webkit.ValueCallback<Array<Uri>>,
            fileChooserParams: FileChooserParams,
        ): Boolean {
            filePathCallback.onReceiveValue(null)
            return true
        }
    }

    private fun createLoginWebViewClient(): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            return handleLoginNavigation(view, request.url.toString())
        }

        @Suppress("DEPRECATION")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
            return handleLoginNavigation(view, url)
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (view !== webView) return
            navigationGeneration += 1
            if (recoveryMode) {
                restoreJob?.cancel()
                restoreJob = null
            }
            failedNavigationGeneration = -1
            failedUrl = null
            hideLoadError()
            progressJob?.cancel()
            progressView?.setProgress(0f, false)
            progressView?.setProgress(0.3f, true)
            progressJob = fragmentScope.launch {
                var progress = 0.3f
                while (progress < 0.7f) {
                    delay(100L)
                    progress += if (0.7f - progress < 0.25f) 0.01f else 0.02f
                    progressView?.setProgress(progress.coerceAtMost(0.7f), true)
                }
            }
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (view === webView) {
                hasWebHistory = view.canGoBack()
            }
            super.doUpdateVisitedHistory(view, url, isReload)
        }

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            if (view !== webView) return
            hasWebHistory = view.canGoBack()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                CookieManager.getInstance().flush()
            }
            if (recoveryMode) {
                maybeAutoCompleteFromClearance(view, allowPresence = true)
            }
            if (!loginWebCanCompleteNavigation(navigationGeneration, failedNavigationGeneration)) {
                return
            }
            captureDiscourseAssetsIcons(webView = view, currentUrl = url)
            if (!recoveryMode) maybeCompleteLogin(webView = view, currentUrl = url)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                loginWebShouldShowMainFrameError(request.isForMainFrame)
            ) {
                showLoadError(
                    view = view,
                    url = request.url?.toString().orEmpty(),
                    code = error.errorCode,
                    description = loginWebErrorText(error.errorCode, error.description?.toString()),
                )
            }
            super.onReceivedError(view, request, error)
        }

        @Suppress("DEPRECATION")
        override fun onReceivedError(view: WebView, errorCode: Int, description: String, failingUrl: String) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                showLoadError(view, failingUrl, errorCode, loginWebErrorText(errorCode, description))
            }
            super.onReceivedError(view, errorCode, description, failingUrl)
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            // A 403 whose body is Cloudflare's verification page is the page the reader needs: it
            // solves itself and navigates on, so the native panel would announce "failed" over a
            // page that is still working. Recovery opens that page on purpose. Either way it is
            // still not a completed navigation, so nothing may complete the login from it.
            val showsTheChallengePage = request.isForMainFrame &&
                errorResponse.statusCode == 403 &&
                (recoveryMode || loginWebIsChallengeResponse(errorResponse.responseHeaders))
            if (view === webView && showsTheChallengePage) {
                failedNavigationGeneration = navigationGeneration
                progressJob?.cancel()
                progressView?.setProgress(0f, false)
                return
            }
            if (loginWebShouldShowMainFrameError(request.isForMainFrame, errorResponse.statusCode)) {
                showLoadError(
                    view = view,
                    url = request.url?.toString().orEmpty(),
                    code = errorResponse.statusCode,
                    description = "网站返回错误 ${errorResponse.statusCode}",
                )
            }
            super.onReceivedHttpError(view, request, errorResponse)
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            showLoadError(view, error.url.orEmpty(), error.primaryError, "网站证书有问题，无法安全连接")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
            handleRenderProcessGone(view, detail)
            return true
        }

        private fun handleLoginNavigation(view: WebView, url: String): Boolean {
            if (view !== webView) return true
            return when (val decision = loginWebNavigationDecision(url)) {
                LoginWebNavigationDecision.LoadInWebView -> false
                is LoginWebNavigationDecision.LoadFallback -> {
                    view.loadUrl(decision.url)
                    true
                }
                LoginWebNavigationDecision.OpenExternal -> {
                    Browser.openUrl(view.context, url)
                    true
                }
                LoginWebNavigationDecision.Block -> true
            }
        }
    }

    private fun initialUrl(): String = appContainer.baseUrl.trimEnd('/') +
        if (recoveryMode) "/challenge" else "/login"

    private fun loadAfterCookieSync(view: WebView, url: String) {
        // The login WebView reads the shared CookieManager itself; there is nothing to copy in.
        view.loadUrl(url)
    }

    private fun showLoadError(
        view: WebView,
        url: String,
        code: Int,
        description: String?,
    ) {
        if (view !== webView) return
        failedNavigationGeneration = navigationGeneration
        failedUrl = url.ifBlank { view.url.orEmpty().ifBlank(::initialUrl) }
        progressJob?.cancel()
        progressView?.setProgress(0f, false)
        showErrorContainer(failedUrl, code, description)
    }

    private fun showErrorContainer(url: String?, code: Int, description: String?) {
        val container = errorContainer ?: return
        container.set(url, code, description.orEmpty())
        container.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite))
        container.setDark(false, false)
        AndroidUtilities.updateViewVisibilityAnimated(container, true, 1f, false)
        container.bringToFront()
        progressView?.bringToFront()
    }

    private fun hideLoadError() {
        errorContainer?.let { container ->
            AndroidUtilities.updateViewVisibilityAnimated(container, false, 1f, false)
        }
    }

    private fun retryFailedPage() {
        if (hasFinished) return
        val targetUrl = failedUrl.orEmpty().ifBlank(::initialUrl)
        failedNavigationGeneration = -1
        hideLoadError()
        val current = webView
        if (rendererGone || current == null) {
            val root = webRoot ?: return
            val recreated = createLoginWebView(root.context, root)
            loadAfterCookieSync(recreated, targetUrl)
        } else {
            current.loadUrl(targetUrl)
        }
    }

    private fun handleRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?) {
        if (view !== webView) {
            destroyPopupWebView(view)
            return
        }
        val lastUrl = view.url.orEmpty().ifBlank(::initialUrl)
        rendererGone = true
        failedUrl = lastUrl
        failedNavigationGeneration = navigationGeneration
        hasWebHistory = false
        restoreJob?.cancel()
        restoreJob = null
        progressJob?.cancel()
        progressJob = null
        webView = null
        (view.parent as? ViewGroup)?.removeView(view)
        runCatching { view.destroy() }
        val description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && detail?.didCrash() == true) {
            "系统网页组件崩溃了"
        } else {
            "系统网页组件已停止运行"
        }
        showErrorContainer(lastUrl, 0, description)
    }

    private fun consumePopupNavigation(popup: WebView, url: String) {
        if (url.equals("about:blank", ignoreCase = true)) return
        val owner = webView
        when (val decision = loginWebNavigationDecision(url)) {
            LoginWebNavigationDecision.LoadInWebView -> owner?.loadUrl(url)
            is LoginWebNavigationDecision.LoadFallback -> owner?.loadUrl(decision.url)
            LoginWebNavigationDecision.OpenExternal -> Browser.openUrl(popup.context, url)
            LoginWebNavigationDecision.Block -> Unit
        }
        destroyPopupWebView(popup)
    }

    private fun destroyPopupWebView(popup: WebView) {
        if (!popupWebViews.remove(popup)) return
        (popup.parent as? ViewGroup)?.removeView(popup)
        runCatching {
            popup.stopLoading()
            popup.webChromeClient = null
            popup.webViewClient = WebViewClient()
            popup.destroy()
        }
    }

    private fun handleLoginDownload(
        context: Context,
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
    ) {
        when (loginWebDownloadDecision(url, appContainer.baseUrl)) {
            LoginWebDownloadDecision.BLOCK -> return
            LoginWebDownloadDecision.OPEN_EXTERNAL -> {
                url?.let { Browser.openUrl(context, it) }
            }
            LoginWebDownloadDecision.AUTHENTICATED_SAME_ORIGIN -> {
                val downloadUrl = url ?: return
                runCatching {
                    val filename = URLUtil.guessFileName(downloadUrl, contentDisposition, mimeType)
                    val request = DownloadManager.Request(Uri.parse(downloadUrl))
                        .setTitle(filename)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, filename)
                    mimeType?.takeIf { it.isNotBlank() }?.let(request::setMimeType)
                    userAgent?.takeIf { it.isNotBlank() }?.let { request.addRequestHeader("User-Agent", it) }
                    CookieManager.getInstance().getCookie(downloadUrl)
                        ?.takeIf { it.isNotBlank() }
                        ?.let { request.addRequestHeader("Cookie", it) }
                    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    manager.enqueue(request)
                }.onSuccess {
                    BulletinFactory.of(this).createSimpleBulletin(
                        org.telegram.messenger.R.raw.ic_download,
                        context.getString(R.string.app_browser_download_started),
                        true,
                    ).show()
                }.onFailure {
                    BulletinFactory.of(this).createSimpleBulletin(
                        org.telegram.messenger.R.raw.error,
                        context.getString(R.string.app_browser_download_failed),
                        true,
                    ).show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (retryOnReturn) {
            retryOnReturn = false
            retryFailedPage()
        }
        webView?.onResume()
    }

    override fun onPause() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            CookieManager.getInstance().flush()
        }
        webView?.onPause()
        super.onPause()
    }

    override fun getThemeDescriptions(): java.util.ArrayList<ThemeDescription> {
        val descriptions = java.util.ArrayList<ThemeDescription>()
        actionBar?.let { bar ->
            descriptions.add(ThemeDescription(bar, ThemeDescription.FLAG_BACKGROUND, null, null as android.graphics.Paint?, null, null, Theme.key_actionBarDefault))
            descriptions.add(ThemeDescription(bar, ThemeDescription.FLAG_AB_ITEMSCOLOR, null, null as android.graphics.Paint?, null, null, Theme.key_actionBarDefaultIcon))
            descriptions.add(ThemeDescription(bar, ThemeDescription.FLAG_AB_TITLECOLOR, null, null as android.graphics.Paint?, null, null, Theme.key_actionBarDefaultTitle))
            descriptions.add(ThemeDescription(bar, ThemeDescription.FLAG_AB_SELECTORCOLOR, null, null as android.graphics.Paint?, null, null, Theme.key_actionBarDefaultSelector))
        }
        webRoot?.let { root ->
            descriptions.add(ThemeDescription(root, ThemeDescription.FLAG_BACKGROUND, null, null as android.graphics.Paint?, null, null, Theme.key_windowBackgroundWhite))
        }
        progressView?.let { progress ->
            descriptions.add(ThemeDescription(progress, ThemeDescription.FLAG_PROGRESSBAR, null, null as android.graphics.Paint?, null, null, Theme.key_featuredStickers_addButton))
        }
        val errorDelegate = ThemeDescription.ThemeDescriptionDelegate {
            val background = Theme.getColor(Theme.key_windowBackgroundWhite)
            errorContainer?.setBackgroundColor(background)
            errorContainer?.setDark(AndroidUtilities.computePerceivedBrightness(background) <= 0.721f, false)
        }
        descriptions.add(ThemeDescription(null, 0, null, null as android.graphics.Paint?, null, errorDelegate, Theme.key_windowBackgroundWhite))
        return descriptions
    }

    override fun onBackPressed(invoked: Boolean): Boolean {
        if (hasFinished) {
            return true
        }
        if (recoveryMode) {
            hasFinished = true
            restoreJob?.cancel()
            restoreJob = null
            return true
        }
        val view = webView ?: return true
        return when (
            loginWebBackAction(
                isRestoringSession = restoreJob?.isActive == true,
                canGoBack = view.canGoBack(),
                hasAuthenticatedCookies = appContainer.cookieJar.hasAuthenticatedCookies(),
            )
        ) {
            LoginWebBackAction.CONSUME_RESTORE -> false
            LoginWebBackAction.GO_WEB_HISTORY -> {
                view.goBack()
                false
            }
            LoginWebBackAction.COMPLETE_SESSION -> {
                startLoginCompletion(webView = view, currentUrl = view.url.orEmpty())
                false
            }
            LoginWebBackAction.POP_FRAGMENT -> true
        }
    }

    override fun canBeginSlide(): Boolean {
        if (recoveryMode) return true
        return restoreJob?.isActive != true && webView?.canGoBack() != true && !hasWebHistory
    }

    override fun isSwipeBackEnabled(event: android.view.MotionEvent): Boolean {
        return canBeginSlide()
    }

    override fun onFragmentDestroy() {
        restoreJob?.cancel()
        restoreJob = null
        progressJob?.cancel()
        progressJob = null
        popupWebViews.toList().forEach(::destroyPopupWebView)
        webView?.let { view ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    CookieManager.getInstance().flush()
                }
                AndroidUtilities.hideKeyboard(view)
                view.clearFocus()
                view.webChromeClient = null
                view.webViewClient = WebViewClient()
                view.setDownloadListener(null)
                (view.parent as? ViewGroup)?.removeView(view)
                view.stopLoading()
                view.loadUrl("about:blank")
                view.destroy()
            }
        }
        webView = null
        webRoot = null
        progressView = null
        errorContainer = null
        hasWebHistory = false
        fragmentScope.cancel()
        super.onFragmentDestroy()
    }

    private fun maybeCompleteLogin(
        webView: WebView,
        currentUrl: String,
    ) {
        if (!shouldAttemptLoginSessionRestore(
                currentUrl = currentUrl,
                baseUrl = appContainer.baseUrl,
                hasFinished = hasFinished,
                isRestoringSession = restoreJob?.isActive == true,
            )
        ) {
            return
        }
        startLoginCompletion(webView = webView, currentUrl = currentUrl)
    }

    private fun captureDiscourseAssetsIcons(
        webView: WebView,
        currentUrl: String,
    ) {
        if (!isDiscourseSameOrigin(currentUrl = currentUrl, baseUrl = appContainer.baseUrl)) {
            return
        }
        webView.evaluateJavascript(DISCOURSE_ASSETS_ICONS_SCRIPT) { rawValue ->
            saveDiscourseSvgSpriteMarkup(
                appContainer.svgSpriteStore,
                decodeJavascriptString(rawValue),
            )
        }
    }

    private fun startLoginCompletion(webView: WebView, currentUrl: String) {
        val generation = navigationGeneration
        // In key mode the verification page proves the edge, not an account: a solved
        // challenge leaves a cf_clearance and no _t, and running the cookie completion
        // would expire the key session it just verified. Clearance presence is the
        // completion evidence here; the read that follows is the real check. The
        // navigation-generation guard below must not veto this path: the solve itself
        // redirects the page, so the generation moves exactly when completion is due.
        // The login page is there to replace the key, so only an account completes it.
        val clearanceCompletion = recoveryMode && appContainer.deviceKeyStore.isKeyModeEnabled() &&
            appContainer.cookieJar.cfClearance() != null
        restoreJob = fragmentScope.launch {
            val authenticated = if (clearanceCompletion) {
                true
            } else {
                appContainer.completeLoginUseCase(webView, currentUrl)
            }
            if (hasFinished || (recoveryMode && !clearanceCompletion && generation != navigationGeneration)) return@launch
            if (authenticated) {
                org.telegram.messenger.FileLog.e("verification completed")
                hasFinished = true
                // The hint belongs to the screen the reader comes back to: this page closes here, and
                // a Bulletin attached to it closes with it. Read that screen before the caller finishes.
                val returning = if (recoveryMode) getParentLayout()?.backgroundFragment else null
                val next = onAuthenticated
                if (next != null) {
                    next.run()
                } else {
                    finishFragment()
                }
                if (returning != null) {
                    BulletinFactory.of(returning).createSimpleBulletin(
                        org.telegram.messenger.R.raw.info,
                        webView.context.getString(R.string.verification_session_synced),
                        2,
                        Bulletin.DURATION_PROLONG,
                    ).show()
                }
            } else if (recoveryMode) {
                BulletinFactory.of(this@LoginWebViewFragment).createSimpleBulletin(
                    org.telegram.messenger.R.raw.error,
                    webView.context.getString(R.string.verification_not_completed),
                    2,
                    Bulletin.DURATION_PROLONG,
                ).show()
            }
        }
    }

    /**
     * The solved challenge is visible in the shared jar before it is visible on the page:
     * a new `cf_clearance` value means Cloudflare let this browser through, whatever the
     * page itself still shows. Completing on that change spares the reader the manual
     * "完成验证" tap in the common case where the widget solves itself; the tap remains
     * as the fallback when the value does not change.
     */
    private fun startClearanceWatch(watched: WebView) {
        fragmentScope.launch {
            while (isActive && !hasFinished) {
                delay(800)
                maybeAutoCompleteFromClearance(watched, allowPresence = false)
            }
        }
    }

    /** The last clearance value an automatic completion was already attempted with. */
    private var autoAttemptedClearance: String? = null

    /**
     * Automatic completion evidence, in order of strength: the clearance value changed
     * since this page opened (a fresh mint), or — key mode only, where presence is the
     * evidence the completion branch already accepts — the page finished navigating away
     * from the challenge with a clearance in the jar. The manual tap stays as fallback.
     */
    private fun maybeAutoCompleteFromClearance(watched: WebView, allowPresence: Boolean) {
        if (hasFinished || restoreJob?.isActive == true) {
            return
        }
        val current = appContainer.cookieJar.cfClearance() ?: return
        val changed = current != clearanceBaseline
        val presence = allowPresence && appContainer.deviceKeyStore.isKeyModeEnabled()
        if (!changed && !presence) {
            return
        }
        if (!changed && current == autoAttemptedClearance) {
            return
        }
        val url = watched.url.orEmpty()
        if (!isDiscourseSameOrigin(url, appContainer.baseUrl) || isChallengePath(url)) {
            return
        }
        clearanceBaseline = current
        autoAttemptedClearance = current
        org.telegram.messenger.FileLog.e("verification auto-complete: clearance changed")
        startLoginCompletion(watched, url)
    }

    private fun isChallengePath(url: String): Boolean {
        val path = runCatching { android.net.Uri.parse(url).path.orEmpty() }.getOrDefault("")
        return path.startsWith("/cdn-cgi/") || path == "/challenge" || path.startsWith("/challenge/")
    }

    private fun completeVerification() {
        if (hasFinished || restoreJob?.isActive == true) return
        val view = webView ?: return
        val url = view.url.orEmpty()
        // The tap is the reader saying the challenge is done, so it asks the session itself rather
        // than the navigation bookkeeping: a challenge page that solved in place leaves the
        // generations disagreeing while the site already accepts the session. The cookies and the
        // native session check are the evidence; a page that is not the site still cannot complete.
        if (!shouldAttemptLoginSessionRestore(url, appContainer.baseUrl, hasFinished, false)) {
            BulletinFactory.of(this).createSimpleBulletin(
                org.telegram.messenger.R.raw.error,
                view.context.getString(R.string.verification_not_completed),
                2,
                Bulletin.DURATION_PROLONG,
            ).show()
            return
        }
        // The check polls for up to ten seconds; say so, or the tap looks ignored.
        BulletinFactory.of(this).createSimpleBulletin(
            org.telegram.messenger.R.raw.info,
            view.context.getString(R.string.verification_checking),
            true,
        ).show()
        startLoginCompletion(view, url)
    }
}
