package io.github.baba983.nativedo.auth.device

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.baba983.nativedo.BuildConfig
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.browser.Browser
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme

/**
 * The experimental entry for Discourse's User API Key device authorization: it asks linux.do for
 * a code, hands the approval page to the app's own in-app browser (the jar's session is already
 * signed in there), polls in the background, and shows what came back.
 *
 * Authorizing stores the key; the separate explicit step in the authorized state
 * ([enterAppWithStoredKey]) is what enters the app with it, so merely opening this screen
 * never switches the live credential.
 */
class DeviceLoginFragment : BaseFragment() {

    private val fragmentScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var container: AppContainer
    private lateinit var controller: DeviceLoginController
    private var state: DeviceLoginController.State = DeviceLoginController.State.Idle

    private lateinit var statusView: TextView
    private lateinit var codeView: TextView
    private lateinit var openButton: Button
    private lateinit var copyCodeButton: Button
    private lateinit var enterButton: Button
    private lateinit var retryButton: Button
    private lateinit var auditButton: Button
    private lateinit var auditView: TextView
    private lateinit var revokeButton: Button

    override fun createView(context: Context): View {
        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back)
        actionBar.setTitle("设备码登录")
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) {
                    finishFragment()
                }
            }
        })

        container = NativeDo.container(context)
        controller = DeviceLoginController(
            api = container.deviceAuthApi,
            keyStore = container.deviceKeyStore,
            loginKey = container.deviceLoginKey,
            clientId = container.deviceClientId,
            scope = fragmentScope,
        )

        val root = FrameLayout(context).apply {
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite))
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(24))
        }
        root.addView(
            ScrollView(context).apply { addView(column) },
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        statusView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        column.addView(statusView, matchWidth())

        codeView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText))
            visibility = View.GONE
            setPadding(0, dp(14), 0, dp(4))
        }
        column.addView(codeView, matchWidth())

        openButton = themedButton(context, "在系统浏览器中打开授权页").apply {
            visibility = View.GONE
            setOnClickListener { openInBrowser() }
        }
        column.addView(openButton, matchWidthWithTop(dp(16)))

        copyCodeButton = themedButton(context, "复制授权码").apply {
            visibility = View.GONE
            setOnClickListener { copyUserCode() }
        }
        column.addView(copyCodeButton, matchWidthWithTop(dp(10)))

        retryButton = themedButton(context, "重新申请授权码").apply {
            visibility = View.GONE
            setOnClickListener { controller.startLogin() }
        }
        column.addView(retryButton, matchWidthWithTop(dp(10)))

        enterButton = themedButton(context, "使用此登录进入应用").apply {
            visibility = View.GONE
            setOnClickListener { enterAppWithStoredKey() }
        }
        column.addView(enterButton, matchWidthWithTop(dp(10)))

        column.addView(
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText))
                text = "说明：这是 Discourse 官方的设备授权流程——用系统浏览器打开授权页（里面可能已经是你登录着的站点），" +
                    "确认后 App 拿到一把 " +
                    "User API Key（请求头凭证，保存在本机 AndroidKeyStore 加密存储）。" +
                    "点“使用此登录进入应用”后即以这把密钥登录。它只能看公开帖子和通知；回帖、点赞、私信和书签需要网页登录。"
                setLineSpacing(dp(3).toFloat(), 1f)
            },
            matchWidthWithTop(dp(18)),
        )

        val debugOnly = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        column.addView(
            TextView(context).apply {
                visibility = debugOnly
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText))
                text = "调试：逐项探测 linux.do 接受的 scope（会创建多个未批准的授权码，10 分钟后自行失效）。"
                setLineSpacing(dp(3).toFloat(), 1f)
            },
            matchWidthWithTop(dp(18)),
        )

        auditButton = themedButton(context, "探测可用 scope（调试）").apply {
            visibility = debugOnly
            setOnClickListener { controller.probeScopes() }
        }
        column.addView(auditButton, matchWidthWithTop(dp(6)))

        auditView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.MONOSPACE)
            setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText))
            setLineSpacing(dp(2).toFloat(), 1f)
            visibility = View.GONE
        }
        column.addView(auditView, matchWidthWithTop(dp(8)))

        revokeButton = themedButton(context, "撤销本机保存的设备密钥").apply {
            visibility = View.GONE
            setOnClickListener { controller.revokeStoredKey() }
        }
        column.addView(revokeButton, matchWidthWithTop(dp(18)))

        fragmentView = root

        fragmentScope.launch {
            controller.state.collect { newState ->
                state = newState
                render(newState)
            }
        }
        fragmentScope.launch {
            controller.scopeAudit.collect { renderAudit() }
        }
        fragmentScope.launch {
            controller.auditRunning.collect { auditButton.isEnabled = !it }
        }
        fragmentScope.launch {
            controller.hasStoredKey.collect { hasKey ->
                revokeButton.visibility = if (hasKey) View.VISIBLE else View.GONE
            }
        }
        controller.startLogin()
        return root
    }

    private fun render(newState: DeviceLoginController.State) {
        openButton.visibility = View.GONE
        copyCodeButton.visibility = View.GONE
        enterButton.visibility = View.GONE
        retryButton.visibility = View.GONE
        codeView.visibility = View.GONE
        when (newState) {
            DeviceLoginController.State.Idle -> {
                statusView.text = ""
            }
            DeviceLoginController.State.Creating -> {
                statusView.text = "正在向 linux.do 申请授权码…"
            }
            is DeviceLoginController.State.Waiting -> {
                statusView.text = "在下方按钮打开的站内浏览器里确认这个授权码（10 分钟内有效）："
                codeView.text = newState.userCode
                codeView.visibility = View.VISIBLE
                copyCodeButton.visibility = View.VISIBLE
                openButton.visibility = View.VISIBLE
            }
            is DeviceLoginController.State.Authorized -> {
                val who = newState.username?.let { "@$it" } ?: "身份未返回"
                val expires = newState.expiresAt?.let { "，有效期至 $it" }.orEmpty()
                val grantedScopes = newState.scopes.takeIf { it.isNotEmpty() }
                    ?.let { "，权限：" + it.joinToString(",") }.orEmpty()
                statusView.text = "授权成功：$who（密钥存储：${newState.keyStorage}$expires$grantedScopes）。\n" +
                    "已用这把密钥请求过 /session/current.json。点下方按钮即可用这把密钥进入应用。"
                enterButton.visibility = if (newState.username != null) View.VISIBLE else View.GONE
                retryButton.visibility = View.VISIBLE
            }
            DeviceLoginController.State.Denied -> {
                statusView.text = "授权已在浏览器中被拒绝。"
                retryButton.visibility = View.VISIBLE
            }
            DeviceLoginController.State.Expired -> {
                statusView.text = "授权码已过期。"
                retryButton.visibility = View.VISIBLE
            }
            is DeviceLoginController.State.Failed -> {
                statusView.text = newState.reason
                retryButton.visibility = View.VISIBLE
            }
        }
    }

    private fun renderAudit() {
        val results = controller.scopeAudit.value
        if (results.isEmpty()) {
            auditView.visibility = View.GONE
            return
        }
        auditView.visibility = View.VISIBLE
        auditView.text = results.joinToString("\n") { result ->
            buildString {
                append(result.scopes)
                append(" → ")
                if (result.status == 200) {
                    append("200 通过（user_code ").append(result.userCode).append("）")
                } else {
                    append(result.status)
                    result.errorType?.let { append(" ").append(it) }
                    result.message?.takeIf(String::isNotBlank)?.let { append("：").append(it.take(80)) }
                }
            }
        }
    }

    /**
     * Enters the app on the stored key: key mode goes live on the shared stores first, then
     * the coordinator adopts the probed identity the same way a WebView login completes.
     */
    private fun enterAppWithStoredKey() {
        val authorized = state as? DeviceLoginController.State.Authorized ?: return
        val username = authorized.username ?: return
        container.deviceKeyStore.setKeyModeEnabled(true)
        fragmentScope.launch {
            container.sessionCoordinator.completeLoginFromDeviceKey(
                username,
                authorized.displayName,
                authorized.avatarTemplate,
            )
            // From the login gate this screen sits over, entering means swapping the root
            // (the gate's own completion does the same); from Settings it just pops back.
            val handled = (getParentActivity() as? NativeDoActivity)
                ?.completeExternalLoginIfGated() ?: false
            if (!handled) {
                finishFragment()
            }
        }
    }

    private fun copyUserCode() {
        val waiting = state as? DeviceLoginController.State.Waiting ?: return
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("device user code", waiting.userCode))
        statusView.text = "授权码已复制。打开授权页后粘贴到输入框即可。"
    }

    private fun openInBrowser() {
        val waiting = state as? DeviceLoginController.State.Waiting ?: return
        // The reader's own default browser: it may already carry the site's login, and the
        // manual-code path there is copy/paste. The in-app browser is only the fallback when
        // no external browser answers.
        val intent = android.content.Intent(
            android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse(waiting.verificationUri),
        )
        try {
            getParentActivity()?.startActivity(intent)
                ?: throw android.content.ActivityNotFoundException()
        } catch (error: android.content.ActivityNotFoundException) {
            Browser.openUrl(context, waiting.verificationUri)
        }
    }

    private fun themedButton(context: Context, label: String): Button =
        Button(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isAllCaps = false
            setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText))
            setBackgroundColor(Theme.getColor(Theme.key_featuredStickers_addButton))
        }

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun matchWidthWithTop(top: Int): LinearLayout.LayoutParams =
        matchWidth().apply { topMargin = top }

    private fun dp(value: Int): Int = AndroidUtilities.dp(value.toFloat())

    override fun onBackPressed(invoked: Boolean): Boolean {
        controller.cancel()
        return true
    }

    override fun onFragmentDestroy() {
        controller.cancel()
        fragmentScope.cancel()
        super.onFragmentDestroy()
    }
}
