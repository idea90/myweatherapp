package dev.phonemcp.policy

import android.content.Context

enum class AppMode { ALLOW, ASK, BLOCK }

/** Per-app access policy, stored in SharedPreferences "phone_mcp_policy". */
class AppPolicy(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("phone_mcp_policy", Context.MODE_PRIVATE)

    private fun parse(s: String?): AppMode? =
        s?.let { runCatching { AppMode.valueOf(it) }.getOrNull() }

    fun mode(pkg: String): AppMode = parse(prefs.getString(APP_PREFIX + pkg, null)) ?: defaultMode

    fun setMode(pkg: String, mode: AppMode) {
        prefs.edit().putString(APP_PREFIX + pkg, mode.name).apply()
    }

    fun overrides(): Map<String, AppMode> {
        val out = HashMap<String, AppMode>()
        for ((k, v) in prefs.all) {
            if (k.startsWith(APP_PREFIX)) parse(v as? String)?.let { out[k.removePrefix(APP_PREFIX)] = it }
        }
        return out
    }

    var defaultMode: AppMode
        get() = parse(prefs.getString("default_mode", null)) ?: AppMode.ALLOW
        set(v) { prefs.edit().putString("default_mode", v.name).apply() }

    var askBeforeTyping: Boolean
        get() = prefs.getBoolean("ask_typing", false)
        set(v) { prefs.edit().putBoolean("ask_typing", v).apply() }

    var askBeforeClosingApps: Boolean
        get() = prefs.getBoolean("ask_closing", false)
        set(v) { prefs.edit().putBoolean("ask_closing", v).apply() }

    var askBeforeOpeningNotifications: Boolean
        get() = prefs.getBoolean("ask_notifications", false)
        set(v) { prefs.edit().putBoolean("ask_notifications", v).apply() }

    private companion object {
        const val APP_PREFIX = "app:"
    }
}
