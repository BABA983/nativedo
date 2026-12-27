package io.github.baba983.nativedo.settings

import android.content.Context
import io.github.baba983.nativedo.hooks.NativeDoHooks
import java.net.IDN

/** Local counterpart of Telegram's server-delivered browser settings. */
object LinkOpenSettings {
    enum class Mode { IN_APP, CUSTOM_TAB, EXTERNAL }

    private const val PREFERENCES = "nativedo_settings"
    private const val KEY_OPEN_IN_APP = "open_links_in_app"
    private const val EXTERNAL = "browser_external"
    private const val HISTORY = "browser_save_history"
    private const val SUGGESTIONS = "browser_search_suggestions"
    private const val ALWAYS_INTERNAL = "browser_internal_domains"
    private const val ALWAYS_EXTERNAL = "browser_external_domains"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** Without a stored choice, links open in the in-app browser, the behavior this client ships. */
    const val DEFAULT_IN_APP = true

    /**
     * Reads the stored choice, hands it to the browser hook, and registers the write-back the
     * hosted chat-settings screen's InappBrowser row flips: upstream's row asks
     * [NativeDoHooks.toggleWebBrowserInAppEnabled], which reaches this handler and persists here.
     * The app calls this once at startup, before any link can be pressed.
     */
    fun load(context: Context) {
        NativeDoHooks.setWebBrowserOpenInAppEnabled(isInApp(context))
        val appContext = context.applicationContext
        NativeDoHooks.setWebBrowserToggleHandler { setInApp(appContext, !isInApp(appContext)) }
        NativeDoHooks.setBrowserPolicy(object : NativeDoHooks.BrowserPolicy {
            override fun inApp(domain: String?): Boolean {
                val default = isInApp(appContext)
                return if (normalize(domain) in exceptions(appContext)) !default else default
            }

            override fun customTabs() = mode(appContext) == Mode.CUSTOM_TAB
            override fun saveHistory() = savesHistory(appContext)
            override fun searchSuggestions() = suggestsSearches(appContext)
            override fun localReader(account: Int) = BrowserInstantLoader(account)
            override fun openExternally(domain: String?) {
                val host = normalize(domain) ?: return
                val domains = exceptions(appContext)
                writeExceptions(appContext, if (isInApp(appContext)) domains + host else domains - host)
            }
        })
    }

    fun isInApp(context: Context?): Boolean =
        context?.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            ?.getBoolean(KEY_OPEN_IN_APP, DEFAULT_IN_APP)
            ?: DEFAULT_IN_APP

    // Keep the old boolean authoritative, including existing installs where false meant Custom Tabs.
    fun mode(context: Context) = when {
        isInApp(context) -> Mode.IN_APP
        prefs(context).getBoolean(EXTERNAL, false) -> Mode.EXTERNAL
        else -> Mode.CUSTOM_TAB
    }

    fun setInApp(context: Context, inApp: Boolean) =
        setMode(context, if (inApp) Mode.IN_APP else Mode.CUSTOM_TAB)

    // The shell owns the connection; both the settings sheet and the hosted toggle write here.
    var modeChanged: Runnable? = null

    fun setMode(context: Context, mode: Mode) {
        val inApp = mode == Mode.IN_APP
        prefs(context).edit().putBoolean(KEY_OPEN_IN_APP, inApp)
            .putBoolean(EXTERNAL, mode == Mode.EXTERNAL).apply()
        NativeDoHooks.setWebBrowserOpenInAppEnabled(inApp)
        modeChanged?.run()
    }

    fun savesHistory(context: Context) = prefs(context).getBoolean(HISTORY, true)

    fun setSaveHistory(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(HISTORY, enabled).apply()

    fun suggestsSearches(context: Context) = prefs(context).getBoolean(SUGGESTIONS, false)

    fun setSearchSuggestions(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(SUGGESTIONS, enabled).apply()

    // Match exact DNS names (including their www alias), never arbitrary URL substrings.
    private fun normalize(domain: String?): String? = try {
        domain?.let { IDN.toASCII(it.trim().removeSuffix("."), IDN.USE_STD3_ASCII_RULES) }
            ?.lowercase()?.removePrefix("www.")?.takeIf { it.length in 1..253 && '.' in it }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun exceptionKey(context: Context) = if (isInApp(context)) ALWAYS_EXTERNAL else ALWAYS_INTERNAL

    fun exceptions(context: Context): Set<String> =
        prefs(context).getStringSet(exceptionKey(context), emptySet()).orEmpty()

    private fun writeExceptions(context: Context, domains: Set<String>) =
        prefs(context).edit().putStringSet(exceptionKey(context), domains).apply()

    fun addException(context: Context, domain: String): Boolean {
        val host = normalize(domain) ?: return false
        writeExceptions(context, exceptions(context) + host)
        return true
    }

    fun removeException(context: Context, domain: String) = writeExceptions(context, exceptions(context) - domain)

    fun clearExceptions(context: Context) = writeExceptions(context, emptySet())
}
