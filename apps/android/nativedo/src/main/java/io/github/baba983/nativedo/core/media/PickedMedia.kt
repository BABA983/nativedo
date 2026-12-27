package io.github.baba983.nativedo.core.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A file the user picked: our own copy in the cache, with the name the picker reported. */
class PickedMedia(
    val file: File,
    val name: String,
    val mimeType: String?,
    private val inUse: MutableSet<String>? = null,
) {
    internal fun release() {
        inUse?.remove(file.absolutePath)
    }

    fun discard() {
        release()
        file.delete()
    }
}

/**
 * Copies a picker's content URI into the app cache, because the upload needs a path and a name we
 * own. Each copy gets a unique path and a single owner, from the first read through discard.
 */
object PickedMediaResolver {

    class InsufficientSpace : IOException("本地存储空间不足，无法复制附件")

    suspend fun resolve(context: Context, uri: Uri, inUse: MutableSet<String>): PickedMedia {
        val reported = displayName(context, uri)
        val name = (reported ?: uri.lastPathSegment?.substringAfterLast('/') ?: DEFAULT_NAME)
            .substringAfterLast('/')
            .ifBlank { DEFAULT_NAME }
        val mimeType = try {
            context.contentResolver.getType(uri)
        } catch (error: Exception) {
            null
        }
        val directory = File(context.cacheDir, CACHE_DIR)
        directory.mkdirs()
        val target = File.createTempFile("pick-", ".${name.substringAfterLast('.', "tmp").take(16)}", directory)
        val picked = PickedMedia(target, name, mimeType ?: mediaMimeTypeFor(name), inUse)
        inUse.add(target.absolutePath)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
            input.use { source ->
                target.outputStream().use { sink -> copyWithinSpace(source, sink, target.usableSpace) }
            }
            return picked
        } catch (error: Throwable) {
            picked.discard()
            throw error
        }
    }

    // Providers need not report an accurate length. Probe one extra byte to distinguish an exact
    // fit from overflow; a concurrent writer can still exhaust space, handled like any failed IO.
    internal suspend fun copyWithinSpace(source: InputStream, sink: OutputStream, available: Long) {
        var remaining = available
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            currentCoroutineContext().ensureActive()
            val length = if (remaining < buffer.size) remaining.toInt() + 1 else buffer.size
            val count = source.read(buffer, 0, length)
            if (count < 0) return
            if (count == 0) throw IOException("无法读取所选文件")
            if (count > remaining) throw InsufficientSpace()
            sink.write(buffer, 0, count)
            remaining -= count
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    } catch (error: Exception) {
        null
    }

    private const val CACHE_DIR = "reply-media"
    private const val DEFAULT_NAME = "upload"
}

/**
 * The site's URL for an upload, ready to be put in a post: an absolute answer as it is, a
 * protocol-relative one on the site's own scheme (the CDN answers `//host/path`), a path resolved
 * against the base. The site's own composer resolves the same way, and a protocol-relative URL in a
 * post is a dead link for both the renderer and the browser entry.
 */
internal fun absoluteUploadUrl(baseUrl: String, url: String): String? {
    if (url.isBlank()) return null
    if (url.startsWith("http://") || url.startsWith("https://")) return url
    if (url.startsWith("//")) return "https:$url"
    return baseUrl.trimEnd('/') + "/" + url.trimStart('/')
}

/** What a file's name says it is (the picker's own mime type wins when it has one). */
internal fun mediaMimeTypeFor(fileName: String): String? =
    when (fileName.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic" -> "image/heic"
        "jpg", "jpeg" -> "image/jpeg"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        else -> null
    }
