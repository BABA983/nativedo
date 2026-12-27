package io.github.baba983.nativedo.auth.device

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.PersistableBundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.app.NativeDoActivity
import io.github.baba983.nativedo.core.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.browser.Browser
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.TextInfoPrivacyCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Stories.recorder.ButtonWithCounterView

/**
 * The experimental entry for Discourse's User API Key device authorization: it asks linux.do for
 * a code, opens the approval page in the system browser (falling back to the in-app browser),
 * polls in the background, and shows what came back.
 *
 * Authorizing stores the key; the separate explicit step in the authorized state
 * ([enterAppWithStoredKey]) is what enters the app with it, so merely opening this screen
 * never switches the live credential.
 */
class DeviceLoginFragment(private val now: () -> Long = System::currentTimeMillis) : BaseFragment() {

    private val fragmentScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var countdown: Job? = null
    private lateinit var container: AppContainer
    private lateinit var controller: DeviceLoginController
    private var state: DeviceLoginController.State = DeviceLoginController.State.Idle

    private lateinit var statusView: TextView
    private lateinit var codeView: TextView
    private lateinit var openButton: ButtonWithCounterView
    private lateinit var copyCodeButton: ButtonWithCounterView
    private lateinit var enterButton: ButtonWithCounterView
    private lateinit var retryButton: ButtonWithCounterView
    private lateinit var revokeButton: ButtonWithCounterView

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
            now = now,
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

        fun action(label: String, filled: Boolean, click: () -> Unit) =
            ButtonWithCounterView(context, filled, resourceProvider).apply {
                setText(label, false)
                visibility = View.GONE
                setOnClickListener { click() }
                column.addView(this, matchWidth().apply { height = dp(48); topMargin = dp(10) })
            }

        openButton = action("在系统浏览器中打开授权页", true, ::openInBrowser)
        copyCodeButton = action("复制授权码", false, ::copyUserCode)
        retryButton = action("重新申请授权码", true) { controller.startLogin() }
        enterButton = action("使用此登录进入应用", true, ::enterAppWithStoredKey)

        column.addView(
            TextInfoPrivacyCell(context, 0, resourceProvider).apply {
                text = "说明：这是 Discourse 官方的设备授权流程——用系统浏览器打开授权页（里面可能已经是你登录着的站点），" +
                    "确认后 App 拿到一把 " +
                    "User API Key（请求头凭证，保存在本机 AndroidKeyStore 加密存储）。" +
                    "点“使用此登录进入应用”后即以这把密钥登录。它只能看公开帖子和通知；回帖、点赞、私信和书签需要网页登录。"
            },
            matchWidth(),
        )

        revokeButton = action("撤销本机保存的设备密钥", false, ::confirmRevoke)

        fragmentView = root

        fragmentScope.launch {
            controller.state.collect { render(it) }
        }
        fragmentScope.launch {
            controller.hasStoredKey.collect { hasKey ->
                revokeButton.visibility = if (hasKey) View.VISIBLE else View.GONE
            }
        }
        controller.startLogin()
        return root
    }

    private fun confirmRevoke() {
        if (revokeButton.isLoading || visibleDialog?.isShowing == true) return
        val stored = container.deviceKeyStore.load() ?: return
        val confirmation = AlertDialog.Builder(context, resourceProvider)
            .setTitle("撤销设备密钥？")
            .setMessage("撤销后，本机将无法再使用这把密钥登录。要再次使用设备码登录，需要重新授权。")
            .setNegativeButton("取消", null)
            .setPositiveButton("撤销") { dialog, _ ->
                if (dialog !== visibleDialog || revokeButton.isLoading) return@setPositiveButton
                setRevoking(true)
                controller.revokeStoredKey(stored) { success ->
                    setRevoking(false)
                    val factory = BulletinFactory.of(this)
                    if (success) factory.createSimpleBulletin(org.telegram.messenger.R.raw.contact_check, "设备密钥已撤销").show()
                    else factory.createErrorBulletin("撤销失败，请重试").show()
                }
            }
            .create()
        showDialog(confirmation)
        confirmation.makeRed(android.content.DialogInterface.BUTTON_POSITIVE)
    }

    private fun setRevoking(busy: Boolean) {
        revokeButton.setLoading(busy)
        revokeButton.isEnabled = !busy
        enterButton.isEnabled = !busy
        retryButton.isEnabled = !busy
    }

    private fun render(newState: DeviceLoginController.State) {
        state = newState
        countdown?.cancel()
        codeView.text = ""
        openButton.setCount("", false)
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
                statusView.text = "请在倒计时结束前，在系统浏览器中确认以下授权码："
                codeView.text = newState.userCode
                codeView.visibility = View.VISIBLE
                copyCodeButton.visibility = View.VISIBLE
                openButton.visibility = View.VISIBLE
                startCountdown()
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
            DeviceLoginController.State.Revoked -> {
                statusView.text = "设备密钥已撤销。"
                retryButton.visibility = View.VISIBLE
            }
            is DeviceLoginController.State.Failed -> {
                statusView.text = newState.reason
                retryButton.visibility = View.VISIBLE
            }
        }
    }

    /**
     * Enters the app on the stored key: key mode goes live on the shared stores first, then
     * the coordinator adopts the probed identity the same way a WebView login completes.
     */
    private fun enterAppWithStoredKey() {
        if (revokeButton.isLoading || !controller.hasStoredKey.value) return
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

    private fun startCountdown() {
        countdown?.cancel()
        val waiting = state as? DeviceLoginController.State.Waiting ?: return
        if (isPaused()) return
        countdown = fragmentScope.launch {
            while (true) {
                val remaining = waiting.expiresAtMillis - now()
                if (remaining <= 0) {
                    expireGrant()
                    return@launch
                }
                val seconds = (remaining + 999) / 1000
                openButton.setCount("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}", false)
                delay((remaining - 1) % 1000 + 1)
            }
        }
    }

    private fun expireGrant() {
        controller.cancel()
        render(DeviceLoginController.State.Expired)
    }

    private fun activeGrant(): DeviceLoginController.State.Waiting? {
        val waiting = state as? DeviceLoginController.State.Waiting ?: return null
        if (isPaused()) return null
        if (waiting.expiresAtMillis > now()) return waiting
        expireGrant()
        return null
    }

    private fun copyUserCode() {
        val waiting = activeGrant() ?: return
        val copied = try {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            val clip = ClipData.newPlainText("device user code", waiting.userCode)
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            clipboard?.setPrimaryClip(clip) != null
        } catch (_: RuntimeException) {
            false
        }
        val factory = BulletinFactory.of(this)
        if (copied) factory.createCopyBulletin("授权码已复制").show()
        else factory.createErrorBulletin("无法复制授权码，请手动输入").show()
    }

    private fun openInBrowser() {
        val waiting = activeGrant() ?: return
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

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun dp(value: Int): Int = AndroidUtilities.dp(value.toFloat())

    override fun onResume() {
        super.onResume()
        startCountdown()
    }

    override fun onPause() {
        countdown?.cancel()
        super.onPause()
    }

    override fun onFragmentDestroy() {
        state = DeviceLoginController.State.Idle
        controller.cancel()
        fragmentScope.cancel()
        super.onFragmentDestroy()
    }
}
