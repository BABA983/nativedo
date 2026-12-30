package io.github.baba983.nativedo.topic

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import io.github.baba983.nativedo.app.NativeDo
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.hooks.NativeDoHooks
import io.github.baba983.nativedo.profile.ProfileFragment
import java.io.File
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessageObject
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.Bulletin
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.PhotoViewer

/** The viewer owns the gestures. Resolve every action against the page it actually displays. */
abstract class ForumGallery(private val owner: BaseFragment) : NativeDoHooks.GalleryActions {
    interface Reader : ArticlePhotoViewer.Host {
        fun galleryPost(message: MessageObject): Post?
        fun galleryLink(message: MessageObject): String?
        fun galleryDelegate(): RichCellDelegate?
    }

    interface Host : Reader {
        fun galleryCanReply(message: MessageObject): Boolean
        fun galleryAttach(message: MessageObject, uri: Uri, caption: String, release: Runnable)
    }

    protected abstract fun message(index: Int): MessageObject?
    protected abstract fun photo(index: Int): TLRPC.Photo?

    private val screen = owner as? Reader
    private val session = NativeDo.container(owner.parentActivity).sessionCoordinator
    private val generation = session.currentRequestContext().generation
    private var afterClose: (() -> Unit)? = null

    private fun active() = !owner.isFinished && owner.parentActivity != null && owner.isLastFragment &&
        !owner.isPaused && generation == session.currentRequestContext().generation

    private fun post(source: MessageObject) = screen?.galleryPost(source)?.takeUnless { it.isDeleted || it.canRevealHidden }

    override fun author(index: Int): String = message(index)?.let(::post)?.run {
        authorDisplayName.ifBlank { authorUsername }
    }.orEmpty()

    override fun date(index: Int) = message(index)?.messageOwner?.date ?: 0

    private fun image(index: Int): PostImage? {
        val source = message(index) ?: return null
        val id = photo(index)?.id ?: return null
        if (!active() || post(source) == null) return null
        val body = screen?.galleryBody(source) ?: return null
        return (body.images.asSequence() + body.tablePhotos.values.asSequence()).firstOrNull { it.id == id && !it.concealed }
    }

    private fun original(image: PostImage) = DiscourseImageBridge.localFiles(image).firstOrNull { it.isFile && it.length() > 0 }

    private fun close(action: () -> Unit) {
        if (!active() || afterClose != null) return
        afterClose = action
        PhotoViewer.getInstance().closePhoto(true, false)
    }

    // PhotoViewer posts removal of the old window immediately before the provider's onClose.
    fun galleryClosed() {
        val action = afterClose ?: return
        afterClose = null
        AndroidUtilities.runOnUIThread {
            if (active() && !PhotoViewer.getInstance().isVisible) action()
        }
    }

    override fun locate(index: Int) {
        val source = message(index) ?: return
        close { screen?.galleryLocate(source) }
    }

    override fun profile(index: Int) {
        val source = message(index) ?: return
        close {
            val post = post(source) ?: return@close
            if (post.authorUsername.isNotBlank()) {
                owner.presentFragment(ProfileFragment.forUser(post.authorUsername, post.authorDisplayName))
            }
        }
    }

    override fun canPaint(index: Int): Boolean {
        val source = message(index) ?: return false
        val image = image(index) ?: return false
        return image.extension != "gif" && screen is Host && screen.galleryCanReply(source)
    }

    override fun paint(index: Int, ready: java.util.function.Consumer<NativeDoHooks.LocalPhotoProvider>) {
        val source = message(index) ?: return
        val image = image(index) ?: return
        val file = original(image) ?: return notice("请先下载原图")
        val post = post(source) ?: return
        val replaceable = owner is TopicFragment && post.yours && post.canEdit
        ForumPhotoEditor.prepare(owner, file, replaceable, ready) { edited, caption, replace ->
            if (edited != file) confirm(source, image, edited, caption.orEmpty(), replace)
        }
    }

    private fun confirm(source: MessageObject, image: PostImage, edited: File, caption: String, replace: Boolean) {
        val host = screen as? Host ?: return
        fun eligible(): Boolean {
            if (!active() || !host.galleryCanReply(source)) return false
            val current = post(source) ?: return false
            return !replace || owner is TopicFragment && current.yours && current.canEdit
        }
        if (!eligible()) {
            edited.delete()
            if (active()) notice("消息或草稿已更改，请重新选择图片")
            return
        }
        var accepted = false
        val target = post(source)?.postNumber?.let { "#$it" } ?: "这条消息"
        val dialog = AlertDialog.Builder(owner.parentActivity, owner.resourceProvider)
            .setTitle(if (replace) "替换 $target 的图片？" else "添加到对 $target 的回复？")
            .setMessage(if (replace) "上传后打开编辑草稿，保存修改才会更新原帖。" else "上传图片并加入草稿，不会直接发送。")
            .setNegativeButton("取消", null)
            .setPositiveButton("上传到草稿") { _, _ ->
                if (!eligible()) return@setPositiveButton
                if (replace && owner is TopicFragment) {
                    accepted = true
                    owner.replaceForumPhoto(source, image, edited)
                } else {
                    val activity = owner.parentActivity
                    val uri = FileProvider.getUriForFile(activity, activity.packageName + ".provider", edited)
                    accepted = true
                    host.galleryAttach(source, uri, caption) { edited.delete() }
                }
            }.create()
        if (owner.showDialog(dialog) { if (!accepted) edited.delete() } == null) edited.delete()
    }

    override fun share(index: Int) {
        val source = message(index) ?: return
        val image = image(index) ?: return
        val activity = owner.parentActivity
        val dialog = AlertDialog.Builder(activity, owner.resourceProvider)
            .setItems(arrayOf("分享图片", "分享消息链接"), intArrayOf(R.drawable.msg_share, R.drawable.msg_link)) { _, which ->
                if (!active() || post(source) == null) return@setItems
                val intent = Intent(Intent.ACTION_SEND)
                if (which == 0) {
                    val file = original(image) ?: return@setItems notice("请先下载原图")
                    val uri = FileProvider.getUriForFile(activity, activity.packageName + ".provider", file)
                    intent.setType(image.mime()).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    val link = screen?.galleryLink(source) ?: return@setItems
                    intent.setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                }
                activity.startActivity(Intent.createChooser(intent, "分享"))
            }.create()
        owner.showDialog(dialog)
    }

    private fun PostImage.mime() = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?.takeIf { it.startsWith("image/") } ?: "image/jpeg"

    override fun save(index: Int) {
        val image = image(index) ?: return
        val file = original(image) ?: return notice("请先下载原图")
        val mime = image.mime()
        val name = "NativeDo_${image.id}.${MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"}"
        if (Build.VERSION.SDK_INT < 29) {
            screen?.galleryDelegate()?.beginSave(file, mime, name, null)
            return
        }
        val resolver = owner.parentActivity.contentResolver
        Utilities.globalQueue.postRunnable {
            var pending: Uri? = null
            val ok = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/NativeDo")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                pending = uri
                file.inputStream().use { input -> checkNotNull(resolver.openOutputStream(uri)).use { input.copyTo(it) } }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1)
            }.isSuccess
            if (!ok) pending?.let { runCatching { resolver.delete(it, null, null) } }
            AndroidUtilities.runOnUIThread { notice(if (ok) "已保存到相册" else "图片保存失败") }
        }
    }

    private fun notice(text: String) {
        if (active()) BulletinFactory.of(Bulletin.BulletinWindow.make(owner.parentActivity), owner.resourceProvider)
            .createSimpleBulletin(R.raw.info, text).show()
    }
}
