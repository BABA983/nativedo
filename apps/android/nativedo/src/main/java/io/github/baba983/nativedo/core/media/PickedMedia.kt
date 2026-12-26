package io.github.baba983.nativedo.core.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** A file the user picked: our own copy in the cache, with the name the picker reported. */
data class PickedMedia(
    val file: File,
    val name: String,
    val mimeType: String?,
)

/**
 * Copies a picker's content URI into the app cache, because the upload needs a path and a name we
 * own. A read that fails cleans up after itself and reports null, so the caller can say so instead
 * of uploading half a file.
 */
object PickedMediaResolver {

    fun resolve(context: Context, uri: Uri): PickedMedia? {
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
        val target = try {
            directory.mkdirs()
            File.createTempFile("pick-", ".${name.substringAfterLast('.', "tmp").take(16)}", directory)
        } catch (error: Exception) {
            return null
        }
        return try {
            val input = checkNotNull(context.contentResolver.openInputStream(uri))
            input.use { source -> target.outputStream().use { sink -> source.copyTo(sink) } }
            PickedMedia(file = target, name = name, mimeType = mimeType ?: mediaMimeTypeFor(name))
        } catch (error: Exception) {
            target.delete()
            null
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
