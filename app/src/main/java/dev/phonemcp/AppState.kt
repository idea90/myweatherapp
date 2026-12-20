package dev.phonemcp

import android.content.Context
import dev.phonemcp.device.BackendChoice
import dev.phonemcp.device.ToolSettings
import dev.phonemcp.mcp.Secrets
import dev.phonemcp.mcp.ToolCallRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ConnectionMode { QUICK_TUNNEL, CLOUDFLARE_NAMED, TAILSCALE_FUNNEL, LOCAL_ONLY }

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
    /** The user touched the screen while Claude was using it. */
    val takeover: Boolean = false,
    /** A link the user must open to continue (Tailscale login, enable Funnel). */
    val action: ActionLink? = null,
    val root: Boolean? = null,
    /** How Phone MCP got its privileges this run: "Root", "Shizuku (shell)"... */
    val backend: String? = null,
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
    override val takenOver get() = _ui.value.takeover
    override var screenshotScale: Float = 0.4f
    override var screenshotQuality: Int = 60
    @Volatile override var notificationsAllowed: Boolean = true
    /** Set by the service on start: the secret and any tunnel token. */
    @Volatile override var redactions: List<String> = emptyList()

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

    /** Cloudflare named tunnel: the token from the dashboard. A secret: never logged or shown. */
    var cfToken: String
        get() = p.getString("cf_token", null) ?: ""
        set(v) = p.edit().putString("cf_token", v).apply()

    /** Cloudflare named tunnel: the public hostname, e.g. phone.example.com. */
    var cfHostname: String
        get() = p.getString("cf_hostname", null) ?: ""
        set(v) = p.edit().putString("cf_hostname", v).apply()

    /** Cloudflare named tunnel: the local port its public hostname points at. */
    var cfPort: Int
        get() = p.getInt("cf_port", dev.phonemcp.tunnel.NamedTunnelConfig.DEFAULT_PORT)
        set(v) = p.edit().putInt("cf_port", v).apply()

    /** Connectors sign in (OAuth) instead of carrying the secret in the URL. */
    var signIn: Boolean
        get() = p.getBoolean("sign_in", false)
        set(v) = p.edit().putBoolean("sign_in", v).apply()

    var idleMinutes: Int
        get() = p.getInt("idle_minutes", 15)
        set(v) = p.edit().putInt("idle_minutes", v).apply()

    var screenshotScale: Float
        get() = p.getFloat("shot_scale", 0.4f)
        set(v) = p.edit().putFloat("shot_scale", v).apply()

    var notificationsAllowed: Boolean
        get() = p.getBoolean("notifications", true)
        set(v) = p.edit().putBoolean("notifications", v).apply()

    /** Keep the screen from timing out while Claude is working. */
    var keepScreenOn: Boolean
        get() = p.getBoolean("keep_screen_on", true)
        set(v) = p.edit().putBoolean("keep_screen_on", v).apply()

    /** Root, Shizuku, or whichever works (root first). */
    var backendChoice: BackendChoice
        get() = runCatching { BackendChoice.valueOf(p.getString("backend", null) ?: "") }.getOrDefault(BackendChoice.AUTO)
        set(v) = p.edit().putString("backend", v.name).apply()

    /** Pause when the user touches the screen Claude is using. */
    var takeoverEnabled: Boolean
        get() = p.getBoolean("takeover", true)
        set(v) = p.edit().putBoolean("takeover", v).apply()

    /** Keep a small picture of the screen after each of Claude's actions in the activity log. */
    var thumbnails: Boolean
        get() = p.getBoolean("thumbnails", true)
        set(v) = p.edit().putBoolean("thumbnails", v).apply()

    /** Open the Claude app as a floating window when the server starts. */
    var openClaudeOnStart: Boolean
        get() = p.getBoolean("open_claude", true)
        set(v) = p.edit().putBoolean("open_claude", v).apply()

    /** The label in the status bar saying what Claude is doing. */
    var statusLabel: Boolean
        get() = p.getBoolean("status_label", true)
        set(v) = p.edit().putBoolean("status_label", v).apply()

    /** Claude's cursor: a pointer on taps, a hand on drags. */
    var cursor: Boolean
        get() = p.getBoolean("cursor", true)
        set(v) = p.edit().putBoolean("cursor", v).apply()

    /** How many pictures a second each agent's pane in the agents window shows (5 to 60). */
    var agentPaneFps: Int
        get() = p.getInt("agent_pane_fps", 30)
        set(v) = p.edit().putInt("agent_pane_fps", v.coerceIn(5, 60)).apply()

    /** The orange frame around the screen while Claude uses it. */
    var borderEnabled: Boolean
        get() = p.getBoolean("border", true)
        set(v) = p.edit().putBoolean("border", v).apply()
}
