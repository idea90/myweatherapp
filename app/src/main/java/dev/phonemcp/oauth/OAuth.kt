package dev.phonemcp.oauth

import android.content.Context

/** The app's single OAuth server, its state in SharedPreferences "phone_mcp_oauth" (token hashes only). */
object OAuth {
    @Volatile private var instance: OAuthServer? = null

    fun server(context: Context): OAuthServer = instance ?: synchronized(this) {
        instance ?: OAuthServer(PrefsStorage(context.applicationContext)).also { instance = it }
    }

    private class PrefsStorage(context: Context) : OAuthStorage {
        private val p = context.getSharedPreferences("phone_mcp_oauth", Context.MODE_PRIVATE)
        override fun load(): String? = p.getString("state", null)
        override fun save(state: String) { p.edit().putString("state", state).apply() }
    }
}
