package dev.phonemcp

import android.content.Context
import dev.phonemcp.device.ToolSettings
import dev.phonemcp.mcp.Secrets
import dev.phonemcp.mcp.ToolCallRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ConnectionMode { QUICK_TUNNEL, TAILSCALE_FUNNEL, LOCAL_ONLY }

data class ActionLink(val title: String, val text: String, val button: String, val url: String)

enum class Phase { STOPPED, STARTING, RUNNING, ERROR }

data class UiState(
    val phase: Phase = Phase.STOPPED,
    val status: String = "Stopped",
    /** Full connector URL including the secret. Never logged. */
    val url: String? = null,
    val paused: Boolean = false,
    /** The idle timer paused it (the tunnel and URL stay up). */
    val autoPaused: Boolean = false,
    /** A link the user must open to continue (Tailscale login, enable Funnel). */
    val action: ActionLink? = null,
    val root: Boolean? = null,
    val activity: List<ToolCallRecord> = emptyList(),
    val tunnelLog: List<String> = emptyList(),
)

/** Process-wide state shared by the service and the UI. */
object AppState : ToolSettings {
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    fun update(f: (UiState) -> UiState) = _ui.update(f)

    override val paused get() = _ui.value.paused
    override val autoPaused get() = _ui.value.autoPaused
    override var screenshotScale: Float = 0.5f
    override var screenshotQuality: Int = 60
    @Volatile override var notificationsAllowed: Boolean = true

    fun addActivity(r: ToolCallRecord) = update { it.copy(activity = (listOf(r) + it.activity).take(50)) }
    fun addTunnelLog(line: String) = update { it.copy(tunnelLog = (it.tunnelLog + line).takeLast(200)) }
}

/** Small wrapper over SharedPreferences (app-private storage). */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("phone_mcp", Context.MODE_PRIVATE)

    val secret: String
        get() = p.getString("secret", null) ?: regenerateSecret()

    fun regenerateSecret(): String = Secrets.newSecret().also { p.edit().putString("secret", it).apply() }

    var mode: ConnectionMode
        get() = runCatching { ConnectionMode.valueOf(p.getString("mode", null) ?: "") }.getOrDefault(ConnectionMode.QUICK_TUNNEL)
        set(v) = p.edit().putString("mode", v.name).apply()

    var tsHostname: String
        get() = p.getString("ts_hostname", null) ?: "phone-mcp"
        set(v) = p.edit().putString("ts_hostname", v).apply()

    var idleMinutes: Int
        get() = p.getInt("idle_minutes", 15)
        set(v) = p.edit().putInt("idle_minutes", v).apply()

    var screenshotScale: Float
        get() = p.getFloat("shot_scale", 0.5f)
        set(v) = p.edit().putFloat("shot_scale", v).apply()

    var notificationsAllowed: Boolean
        get() = p.getBoolean("notifications", true)
        set(v) = p.edit().putBoolean("notifications", v).apply()

    /** Keep the screen from timing out while Claude is working. */
    var keepScreenOn: Boolean
        get() = p.getBoolean("keep_screen_on", true)
        set(v) = p.edit().putBoolean("keep_screen_on", v).apply()

    /** The orange frame around the screen while Claude uses it. */
    var borderEnabled: Boolean
        get() = p.getBoolean("border", true)
        set(v) = p.edit().putBoolean("border", v).apply()
}
