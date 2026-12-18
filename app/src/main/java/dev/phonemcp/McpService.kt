package dev.phonemcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import dev.phonemcp.device.PhoneDevice
import dev.phonemcp.device.PhoneTools
import dev.phonemcp.device.RootShell
import dev.phonemcp.device.SERVER_INSTRUCTIONS
import dev.phonemcp.mcp.AppGuard
import dev.phonemcp.mcp.HttpServer
import dev.phonemcp.mcp.McpHandler
import dev.phonemcp.mcp.Secrets
import dev.phonemcp.tunnel.FunnelTunnel
import dev.phonemcp.tunnel.QuickTunnel
import dev.phonemcp.tunnel.Tunnel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import dev.phonemcp.a11y.A11y
import dev.phonemcp.border.ControlBorder
import dev.phonemcp.display.BackgroundDisplay
import dev.phonemcp.notify.Notifications
import dev.phonemcp.policy.AppPolicy
import dev.phonemcp.policy.Approvals
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ServerSocket

/**
 * Foreground service that owns the MCP server and the tunnel. Stopping it (button in the app or the
 * notification) closes both at once. The idle timer only pauses, so the tunnel and its URL stay up.
 */
class McpService : Service() {
    companion object {
        const val ACTION_START = "dev.phonemcp.START"
        const val ACTION_STOP = "dev.phonemcp.STOP"
        const val ACTION_TOGGLE_PAUSE = "dev.phonemcp.TOGGLE_PAUSE"
        private const val CHANNEL = "server"
        private const val NOTIF_ID = 1
        /** How long the screen stays on after Claude's last tool call. */
        private const val SCREEN_ON_MS = 2 * 60_000L

        fun send(context: Context, action: String) {
            val i = Intent(context, McpService::class.java).setAction(action)
            if (action == ACTION_START) context.startForegroundService(i) else context.startService(i)
        }
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var server: HttpServer? = null
    private var tunnel: Tunnel? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastActivity = System.currentTimeMillis()
    @Volatile private var lastToolCall = 0L
    private var screenLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown("Stopped"); return START_NOT_STICKY }
            ACTION_TOGGLE_PAUSE -> {
                // Resuming restarts the idle timer, so it doesn't pause again straight away.
                lastActivity = System.currentTimeMillis()
                AppState.update { it.copy(paused = !it.paused, autoPaused = false) }
                if (AppState.paused) ControlBorder.hide()
                updateScreenLock()
                if (server != null) notifyNow()
                return START_NOT_STICKY
            }
            else -> startServer()
        }
        // Not sticky: if Android kills us, the user restarts it (a restart would need a new URL anyway).
        return START_NOT_STICKY
    }

    private fun startServer() {
        if (server != null) return
        createChannel()
        startForeground(NOTIF_ID, buildNotification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        AppState.update { it.copy(phase = Phase.STARTING, status = "Checking root…", url = null, action = null, tunnelLog = emptyList(), paused = false, autoPaused = false) }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            val prefs = Prefs(this@McpService)
            if (!RootShell.isAvailable()) {
                AppState.update { it.copy(root = false) }
                fail("Root not granted. Allow Phone MCP in your root manager (Magisk / KernelSU / APatch), then start again.")
                return@launch
            }
            AppState.update { it.copy(root = true) }
            AppState.screenshotScale = prefs.screenshotScale
            AppState.notificationsAllowed = prefs.notificationsAllowed
            enableExtras(prefs)

            val device = PhoneDevice(this@McpService)
            val tools = PhoneTools(this@McpService, device, AppGuard.default(packageName), AppPolicy(this@McpService), AppState)
            val handler = McpHandler(
                tools = tools.all, serverName = "phone-mcp", serverVersion = BuildConfig.VERSION_NAME,
                instructions = SERVER_INSTRUCTIONS,
                onToolCall = {
                    AppState.addActivity(it)
                    lastActivity = System.currentTimeMillis(); lastToolCall = lastActivity
                    updateScreenLock()
                },
            )
            val port = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val http = HttpServer(port, { prefs.secret }, handler, onRequest = { lastActivity = System.currentTimeMillis() })
            try {
                http.start()
            } catch (e: Exception) {
                fail("Server failed to start: ${e.message}")
                return@launch
            }
            server = http
            acquireWakeLock()
            val path = Secrets.endpointPath(prefs.secret)

            when (prefs.mode) {
                ConnectionMode.LOCAL_ONLY -> {
                    AppState.update {
                        it.copy(phase = Phase.RUNNING, url = "http://127.0.0.1:$port$path",
                            status = "Running locally on port $port. Claude can't reach this; use it for testing with adb forward.")
                    }
                    notifyNow()
                }
                ConnectionMode.QUICK_TUNNEL -> {
                    AppState.update { it.copy(status = "Opening Cloudflare tunnel…") }
                    tunnel = QuickTunnel(this@McpService, port, scope,
                        onUrl = urlHandler(path, fixedUrl = false),
                        onLog = AppState::addTunnelLog,
                        onStatus = ::setWaitingStatus,
                    ).also { it.start() }
                }
                ConnectionMode.TAILSCALE_FUNNEL -> {
                    tunnel = FunnelTunnel(this@McpService, port, FunnelTunnel.cleanHostname(prefs.tsHostname), scope,
                        onUrl = urlHandler(path, fixedUrl = true),
                        onAction = { a -> AppState.update { it.copy(action = a) } },
                        onLog = AppState::addTunnelLog,
                        onStatus = ::setWaitingStatus,
                    ).also { it.start() }
                }
            }
            idleWatch(prefs.idleMinutes)
            screenWatch()
        }
    }

    // ---------- Keep the screen on ----------

    /**
     * Holds a screen wake lock while Claude is working: the setting is on, Claude isn't paused, the phone is
     * unlocked, and the last tool call was less than [SCREEN_ON_MS] ago. It never turns the screen on, and the
     * power button still turns it off (the phone then locks, and the lock is let go).
     */
    @Synchronized
    private fun updateScreenLock() {
        val s = AppState.ui.value
        val want = server != null && Prefs(this).keepScreenOn && !s.paused &&
            System.currentTimeMillis() - lastToolCall < SCREEN_ON_MS &&
            !getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        val held = screenLock?.isHeld == true
        if (want && !held) {
            val pm = getSystemService(PowerManager::class.java)
            // Deprecated in favour of FLAG_KEEP_SCREEN_ON, which needs a window of ours on screen; this has none.
            @Suppress("DEPRECATION")
            screenLock = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "PhoneMcp:screen").apply {
                setReferenceCounted(false)
                acquire(SCREEN_ON_MS + 30_000L) // a safety timeout; screenWatch lets go sooner
            }
        } else if (!want && held) {
            screenLock?.release()
            screenLock = null
        }
    }

    private fun screenWatch() = scope.launch {
        while (isActive) {
            delay(2_000)
            updateScreenLock()
        }
    }

    /**
     * Switches on, through root, what the extra tools need. Each is optional: if one fails, the
     * tools that need it say so and the rest keep working.
     */
    private suspend fun enableExtras(prefs: Prefs) {
        // Lets the approval prompt open over other apps (Android blocks background activity starts otherwise).
        RootShell.exec("appops set $packageName SYSTEM_ALERT_WINDOW allow")
        RootShell.exec("pm grant $packageName android.permission.POST_NOTIFICATIONS")
        if (!A11y.enable()) AppState.addTunnelLog("Phone MCP: accessibility service didn't start; using uiautomator for the UI tree.")
        if (prefs.notificationsAllowed && !Notifications.ensureAccess(this))
            AppState.addTunnelLog("Phone MCP: notification access didn't connect.")
        ControlBorder.enabled = prefs.borderEnabled
        ControlBorder.attach(this)
    }

    /** Undoes [enableExtras] and the background screen. Runs after the service scope is cancelled. */
    private fun disableExtras() {
        Approvals.clearSession()
        ControlBorder.detach()
        CoroutineScope(Dispatchers.IO).launch {
            withContext(NonCancellable) {
                runCatching { BackgroundDisplay.stop() }
                runCatching { A11y.disable() }
                runCatching { Notifications.revokeAccess() }
            }
        }
    }

    /** Shows a status message while not connected (a connected state keeps its own message). */
    private fun setWaitingStatus(msg: String) {
        if (AppState.ui.value.phase != Phase.RUNNING) {
            AppState.update { it.copy(status = msg) }
            notifyNow()
        }
    }

    /** Turns tunnel URL reports into app state. [fixedUrl]: the URL is the same on every start (Funnel). */
    private fun urlHandler(path: String, fixedUrl: Boolean): (String?) -> Unit {
        var previousUrl: String? = null
        return { base ->
            if (base == null) {
                if (AppState.ui.value.phase == Phase.RUNNING) {
                    AppState.update { it.copy(phase = Phase.STARTING, url = null, status = "Tunnel dropped; reconnecting…") }
                    notifyNow()
                }
            } else {
                val changed = !fixedUrl && previousUrl != null && previousUrl != base
                previousUrl = base
                val status = when {
                    changed -> "Reconnected with a NEW URL. Update the connector in Claude."
                    fixedUrl -> "Running. This URL stays the same on every start; add it in Claude once. " +
                        "The very first time, it can take a few minutes before the internet can reach it."
                    else -> "Running. Add this URL in Claude as a custom connector."
                }
                AppState.update { it.copy(phase = Phase.RUNNING, url = base + path, status = status) }
                notifyNow()
            }
        }
    }

    /**
     * Pauses (not stops) after [minutes] without requests. Stopping would close the tunnel, and a
     * Cloudflare quick tunnel comes back with a new URL; pausing keeps the URL but refuses tool calls
     * until the user taps Resume.
     */
    private fun idleWatch(minutes: Int) = scope.launch {
        if (minutes <= 0) return@launch
        while (isActive) {
            delay(30_000)
            val s = AppState.ui.value
            if (!s.paused && System.currentTimeMillis() - lastActivity > minutes * 60_000L) {
                AppState.update { it.copy(paused = true, autoPaused = true) }
                ControlBorder.hide()
                notifyNow()
            }
        }
    }

    private fun fail(message: String) {
        AppState.update { it.copy(phase = Phase.ERROR, status = message, url = null, action = null) }
        cleanup()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun shutdown(message: String) {
        cleanup()
        AppState.update { it.copy(phase = Phase.STOPPED, status = message, url = null, action = null, paused = false, autoPaused = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanup() {
        val wasRunning = server != null
        tunnel?.stop(); tunnel = null
        server?.stop(); server = null
        if (wasRunning) disableExtras()
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        synchronized(this) { screenLock?.let { if (it.isHeld) it.release() }; screenLock = null }
    }

    override fun onDestroy() {
        cleanup()
        if (AppState.ui.value.phase != Phase.ERROR) AppState.update { it.copy(phase = Phase.STOPPED, url = null, status = "Stopped") }
        super.onDestroy()
    }

    /** Keeps the CPU awake while serving, so requests are answered with the screen off. Bounded by the idle timer. */
    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneMcp:server").apply { acquire(12 * 60 * 60_000L) }
    }

    // ---------- Notification ----------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "MCP server", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notifyNow() {
        val s = AppState.ui.value
        val text = when {
            s.autoPaused -> "Paused (no requests for a while). Tap Resume to let Claude in again"
            s.paused -> "Paused: Claude can't see or control the phone"
            s.phase == Phase.RUNNING -> "Claude can see and control this phone"
            else -> s.status
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        fun pi(action: String, code: Int) = PendingIntent.getService(this, code,
            Intent(this, McpService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Phone MCP")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (AppState.paused) "Resume" else "Pause", pi(ACTION_TOGGLE_PAUSE, 2)).build())
            .addAction(Notification.Action.Builder(null, "Stop", pi(ACTION_STOP, 1)).build())
            .build()
    }
}
