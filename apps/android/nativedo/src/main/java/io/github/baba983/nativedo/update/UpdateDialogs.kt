package io.github.baba983.nativedo.update

import androidx.core.text.HtmlCompat
import okhttp3.OkHttpClient
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment

/** The update offer and its download, in upstream's dialogs over whichever screen is in front. */
object UpdateDialogs {

    @JvmStatic
    fun show(fragment: BaseFragment, info: UpdateInfo, client: OkHttpClient) {
        val activity = fragment.parentActivity ?: return
        val builder = AlertDialog.Builder(activity)
        builder.setTitle("发现新版本 ${info.versionName}")
        builder.setMessage(
            when {
                info.notesHtml.isNotBlank() ->
                    HtmlCompat.fromHtml(info.notesHtml, HtmlCompat.FROM_HTML_MODE_COMPACT).trim()
                info.notes.isNotBlank() -> info.notes
                else -> "新版本已发布。"
            },
        )
        builder.setPositiveButton("更新") { _, _ -> download(fragment, info, client) }
        builder.setNeutralButton("跳过此版本") { _, _ -> AppUpdates.skip(activity, info.versionCode) }
        builder.setNegativeButton("稍后", null)
        fragment.showDialog(builder.create())
    }

    private fun download(fragment: BaseFragment, info: UpdateInfo, client: OkHttpClient) {
        val activity = fragment.parentActivity ?: return
        val progress = AlertDialog(activity, AlertDialog.ALERT_TYPE_LOADING)
        progress.setMessage("正在下载 ${info.versionName}…")
        progress.setCanCancel(false)
        progress.show()
        AppUpdates.download(activity, client, info, { progress.setProgress(it) }) { apk, error ->
            progress.dismiss()
            if (apk != null) {
                activity.startActivity(AppUpdates.installIntent(activity, apk))
                return@download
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
