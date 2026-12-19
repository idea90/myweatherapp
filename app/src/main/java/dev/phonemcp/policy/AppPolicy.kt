package dev.phonemcp.policy

import android.content.Context

enum class AppMode { ALLOW, ASK, BLOCK }

/** Access to one of the extra powers (clipboard, files, shell...): off, ask on the phone first, or allowed. */
enum class Access { OFF, ASK, ALLOW }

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

    /** Pressing a notification's buttons and replying to messages from a notification. */
    var askBeforeNotificationActions: Boolean
        get() = prefs.getBoolean("ask_notif_actions", true)
        set(v) { prefs.edit().putBoolean("ask_notif_actions", v).apply() }

    private fun access(key: String, default: Access) =
        runCatching { Access.valueOf(prefs.getString(key, null) ?: "") }.getOrDefault(default)
    private fun setAccess(key: String, v: Access) { prefs.edit().putString(key, v.name).apply() }

    /** Reading what the user copied (it may be a password from another app). */
    var clipboardRead: Access
        get() = access("access_clipboard", Access.ASK)
        set(v) = setAccess("access_clipboard", v)

    /** Listing, reading and sharing files in shared storage. */
    var files: Access
        get() = access("access_files", Access.ASK)
        set(v) = setAccess("access_files", v)

    /** Shell commands. With root they can do anything, so off by default. */
    var shell: Access
        get() = access("access_shell", Access.OFF)
        set(v) = setAccess("access_shell", v)

    /** The system log. */
    var logcat: Access
        get() = access("access_logcat", Access.ASK)
        set(v) = setAccess("access_logcat", v)

    /** Changing Wi-Fi, Bluetooth, brightness, volume and Do Not Disturb. */
    var settingsChange: Access
        get() = access("access_settings", Access.ASK)
        set(v) = setAccess("access_settings", v)

    private companion object {
        const val APP_PREFIX = "app:"
    }
}
