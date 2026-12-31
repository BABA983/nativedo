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
            }.filter { file -> isExternalFile(context, file) }
            fun extra(name: String) = intent.getCharSequenceExtra(name)?.toString()?.trim().orEmpty()
            return SharedContent(extra(Intent.EXTRA_SUBJECT), extra(Intent.EXTRA_TEXT), files)
                .takeIf { it.title.isNotEmpty() || it.text.isNotEmpty() || it.files.isNotEmpty() }
        }

        /** A share or picker can name our private files, including via a user-qualified provider. */
        @JvmStatic
        fun isExternalFile(context: Context, file: Uri?): Boolean {
            if (file?.scheme != "content") return false
            val provider = file.authority?.substringAfterLast('@') ?: return false
            return provider.isNotBlank() && !provider.startsWith(context.packageName, ignoreCase = true)
        }
    }
}
