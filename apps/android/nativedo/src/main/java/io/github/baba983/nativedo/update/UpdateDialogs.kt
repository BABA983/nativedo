package io.github.baba983.nativedo.update

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BulletSpan as HtmlBullet
import android.text.style.RelativeSizeSpan
import android.view.View
import androidx.core.text.HtmlCompat
import okhttp3.OkHttpClient
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletSpan
import org.telegram.ui.Components.Premium.boosts.BoostDialogs
import org.telegram.ui.Components.TypefaceSpan

/** The update offer and its download, in upstream's dialogs over whichever screen is in front. */
object UpdateDialogs {

    @JvmStatic
    fun show(fragment: BaseFragment, info: UpdateInfo, client: OkHttpClient) {
        val activity = fragment.parentActivity ?: return
        val builder = AlertDialog.Builder(activity)
        builder.setTitle("发现新版本 ${info.versionName}")
        builder.setMessage(releaseNotes(info))
        // Telegram stacks negative, neutral, positive. Keep skip furthest from update.
        builder.forceVerticalButtons()
        builder.setPositiveButton("更新") { _, _ -> download(fragment, info, client) }
        builder.setNeutralButton("稍后", null)
        builder.setNegativeButton("跳过此版本") { _, _ -> AppUpdates.skip(activity, info.versionCode) }
        val dialog = builder.create()
        fragment.showDialog(dialog)
        BoostDialogs.applyDialogStyle(dialog, true)
    }

    private fun releaseNotes(info: UpdateInfo): CharSequence {
        val html = info.notesHtml.ifBlank {
            if (info.notes.isBlank()) return "新版本已发布。"
            HtmlRenderer.builder().build().render(Parser.builder().build().parse(info.notes))
        }
        val text = SpannableStringBuilder(HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT).trim())
        // Keep GitHub's inline formatting and links, but use dialog typography for blocks.
        fun replaceSpan(old: Any, replacement: Any) {
            text.setSpan(replacement, text.getSpanStart(old), text.getSpanEnd(old), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.removeSpan(old)
        }
        for (size in text.getSpans(0, text.length, RelativeSizeSpan::class.java)) {
            val start = text.getSpanStart(size)
            replaceSpan(size, TypefaceSpan(AndroidUtilities.bold(), dp(16f)))
            if (start > 0 && text[start - 1] == '\n') text.insert(start, "\n")
        }
        for (bullet in text.getSpans(0, text.length, HtmlBullet::class.java)) {
            replaceSpan(bullet, BulletSpan(dp(8f), Theme.getColor(Theme.key_dialogButton), dp(2f)))
        }
        return text
    }

    private fun download(fragment: BaseFragment, info: UpdateInfo, client: OkHttpClient) {
        val activity = fragment.parentActivity ?: return
        val host = fragment.fragmentView?.takeIf { it.isAttachedToWindow } ?: return
        val progress = AlertDialog(activity, AlertDialog.ALERT_TYPE_LOADING)
        progress.setMessage("正在下载 ${info.versionName}…")
        progress.setCanCancel(false)
        var stop: () -> Unit = {}
        progress.setNegativeButton("取消", null)
        // BaseFragment.showDialog dismisses on every pause, including backgrounding. Only leaving
        // the page or closing this dialog should cancel a download.
        val owner = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = progress.dismiss()
        }
        progress.setOnDismissListener {
            host.removeOnAttachStateChangeListener(owner)
            stop()
        }
        progress.show()
        host.addOnAttachStateChangeListener(owner)
        stop = AppUpdates.download(activity, client, info, { progress.setProgress(it) }) done@{ apk, error ->
            if (!progress.isShowing) return@done
            progress.dismiss()
            if (fragment.isFinished || fragment.fragmentView !== host || !host.isAttachedToWindow ||
                activity.isFinishing || activity.isDestroyed) return@done
            if (apk != null) {
                activity.startActivity(AppUpdates.installIntent(activity, apk))
                return@done
            }
            val failed = AlertDialog.Builder(activity)
            failed.setTitle("更新失败")
            failed.setMessage(
                if (error is ChecksumMismatchException) "下载的文件校验失败，已删除。请稍后重试。"
                else "下载失败，请检查网络后重试。",
            )
            failed.setPositiveButton("好", null)
            fragment.showDialog(failed.create())
        }
    }
}
