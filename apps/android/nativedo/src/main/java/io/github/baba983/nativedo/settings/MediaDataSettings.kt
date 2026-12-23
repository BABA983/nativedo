package io.github.baba983.nativedo.settings

import android.content.Context
import android.net.ConnectivityManager
import org.telegram.messenger.ApplicationLoader

/** What the app fetches by itself on a connection the reader pays for by the byte. */
object MediaDataSettings {
    private const val PREFERENCES = "nativedo.media"
    private const val KEY_PREVIEWS = "previews_on_mobile"

    /** Off by default: pictures arrive in full everywhere, as they always have. */
    @JvmStatic
    fun previewsOnMobile(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(KEY_PREVIEWS, false)

    @JvmStatic
    fun setPreviewsOnMobile(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(KEY_PREVIEWS, on).apply()

    /** Whether a picture's original should wait for a tap on the connection in use. */
    fun previewsOnlyNow(): Boolean {
        val context = ApplicationLoader.applicationContext
        return previewsOnMobile(context) &&
            context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    }
}
