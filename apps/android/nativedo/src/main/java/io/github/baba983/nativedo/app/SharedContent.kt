package io.github.baba983.nativedo.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat

/** What another app shared into this one: its title when it gave one, its text, and its files. */
data class SharedContent(
    val title: String,
    val text: String,
    val files: List<Uri>,
) {
    companion object {

        /** Reads the system's share; null when [intent] is not one or carries nothing usable. */
        @JvmStatic
        fun from(context: Context, intent: Intent?): SharedContent? {
            val files = when (intent?.action) {
                Intent.ACTION_SEND ->
                    listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE ->
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else -> return null
            }.filter { file ->
                // Any app can start this one, so an address of this app's own files, which only this
                // app could read, must not end up in a post. A file:// path cannot be told apart.
                file.scheme == "content" && file.authority?.startsWith(context.packageName) == false
            }
            fun extra(name: String) = intent.getCharSequenceExtra(name)?.toString()?.trim().orEmpty()
            return SharedContent(extra(Intent.EXTRA_SUBJECT), extra(Intent.EXTRA_TEXT), files)
                .takeIf { it.title.isNotEmpty() || it.text.isNotEmpty() || it.files.isNotEmpty() }
        }
    }
}
