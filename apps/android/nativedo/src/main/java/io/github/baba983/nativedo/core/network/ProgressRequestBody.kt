package io.github.baba983.nativedo.core.network

import java.io.File
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.Buffer
import okio.source

/**
 * A file body that reports how much of it has left the device, which is the only progress a plain
 * multipart POST can offer (`writeTo` runs on OkHttp's writer thread). The callback is throttled to
 * whole percents, so a large file cannot flood the caller with events.
 */
internal class ProgressRequestBody(
    private val file: File,
    private val mimeType: String?,
    private val onProgress: (Float) -> Unit,
) : RequestBody() {

    private var started = false

    override fun isOneShot(): Boolean = true

    override fun contentType(): MediaType? = mimeType?.toMediaTypeOrNull()

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        // A multipart wrapper may not propagate the part's one-shot flag.
        if (started) throw java.net.ProtocolException("Upload already attempted")
        started = true
        val total = contentLength().coerceAtLeast(1L)
        var written = 0L
        var lastPercent = -1
        file.source().use { source ->
            val buffer = Buffer()
            while (true) {
                val read = source.read(buffer, CHUNK_BYTES)
                if (read == -1L) break
                sink.write(buffer, read)
                written += read
                val fraction = (written.toFloat() / total).coerceAtMost(1f)
                val percent = (fraction * 100).toInt()
                if (percent > lastPercent) {
                    lastPercent = percent
                    onProgress(fraction)
                }
            }
        }
    }

    private companion object {
        const val CHUNK_BYTES = 64L * 1024L
    }
}
