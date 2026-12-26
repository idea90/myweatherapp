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
import dev.phonemcp.device.Backend
import dev.phonemcp.device.BackendChoice
import dev.phonemcp.device.RootShell
import dev.phonemcp.device.Shell
import dev.phonemcp.device.ShizukuShell
import dev.phonemcp.device.appInstructions
import dev.phonemcp.device.forApps
import dev.phonemcp.device.serverInstructions
import dev.phonemcp.link.Links
import dev.phonemcp.takeover.Takeover
import dev.phonemcp.takeover.TakeoverWatcher
import dev.phonemcp.mcp.AppGuard
import dev.phonemcp.mcp.HttpServer
import dev.phonemcp.mcp.McpHandler
import dev.phonemcp.mcp.Secrets
import dev.phonemcp.mcp.Tool
import dev.phonemcp.tunnel.FunnelTunnel
import dev.phonemcp.tunnel.NamedTunnelConfig
import dev.phonemcp.tunnel.QuickTunnel
import dev.phonemcp.oauth.AuthRequest
import dev.phonemcp.oauth.OAuth
import dev.phonemcp.oauth.OAuthServer
import dev.phonemcp.policy.Decision
import dev.phonemcp.tunnel.Tunnel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import dev.phonemcp.a11y.A11y
import dev.phonemcp.activity.ActivityLog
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

        /** The last stop's cleanup (it runs in the background): a new start waits for it, so it can't undo the start. */
        @Volatile private var teardown: kotlinx.coroutines.Job? = null

        private const val ONLY_THIS_PHONE = "onlyThisPhone"

        /** [onlyThisPhone]: without a tunnel, whatever connection is chosen in the app. For apps connected on this phone. */
        fun start(context: Context, onlyThisPhone: Boolean) {
            context.startForegroundService(Intent(context, McpService::class.java).setAction(ACTION_START).putExtra(ONLY_THIS_PHONE, onlyThisPhone))
        }

        fun send(context: Context, action: String) {
            val i = Intent(context, McpService::class.java).setAction(action)
            if (action == ACTION_START) context.startForegroundService(i) else context.startService(i)
        }
    }

    /** A failure in one of the service's jobs is reported, not allowed to crash the app. */
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default +
        kotlinx.coroutines.CoroutineExceptionHandler { _, e -> AppState.addTunnelLog("Phone MCP: ${e.javaClass.simpleName}: ${e.message}") })

    private var scope = newScope()
    private var server: HttpServer? = null
    /** A start is under way (it can take a while at the root or Shizuku prompt): a second start waits for it. */
    @Volatile private var starting = false
    /** The extras (accessibility, notification access, border, Shizuku) were switched on and need undoing. */
    @Volatile private var extrasOn = false
    /** The service is serving or starting: notifications are only posted then. */
    @Volatile private var live = false
    private var tunnel: Tunnel? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastActivity = System.currentTimeMillis()
    @Volatile private var lastToolCall = 0L
    private var screenLock: PowerManager.WakeLock? = null
    private var takeoverWatcher: TakeoverWatcher? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown("Stopped"); return START_NOT_STICKY }
            ACTION_TOGGLE_PAUSE -> {
                // Resuming restarts the idle timer, so it doesn't pause again straight away.
                lastActivity = System.currentTimeMillis()
                if (AppState.paused) Takeover.resumedAt = System.currentTimeMillis()
                AppState.update { it.copy(paused = !it.paused, autoPaused = false, takeover = false) }
                if (AppState.paused) ControlBorder.hide()
                updateScreenLock()
                if (server != null) notifyNow()
                return START_NOT_STICKY
            }
            else -> startServer(onlyThisPhone = intent?.getBooleanExtra(ONLY_THIS_PHONE, false) == true)
        }
        // Not sticky: if Android kills us, the user restarts it (a restart would need a new URL anyway).
        return START_NOT_STICKY
    }

    private fun startServer(onlyThisPhone: Boolean) {
        if (server != null || starting) return
        starting = true
        live = true
        createChannel()
        startForeground(NOTIF_ID, buildNotification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        AppState.update { it.copy(phase = Phase.STARTING, status = "Checking access…", url = null, action = null, tunnelLog = emptyList(), paused = false, autoPaused = false, takeover = false, backend = null) }
        scope = newScope()
        scope.launch {
            teardown?.join()
            val prefs = Prefs(this@McpService)
            val mode = if (onlyThisPhone) ConnectionMode.LOCAL_ONLY else prefs.mode
            val links = Links.book(this@McpService)
            Shell.init(this@McpService)
            val backend = pickBackend(prefs.backendChoice) ?: return@launch
            Shell.backend = backend
            AppState.update { it.copy(root = backend == Backend.ROOT, backend = Shell.describe()) }
            if (backend == Backend.SHIZUKU && mode == ConnectionMode.TAILSCALE_FUNNEL) {
                fail("Tailscale Funnel needs root for now. With Shizuku, use the Cloudflare tunnel.")
                return@launch
            }
            AppState.screenshotScale = prefs.screenshotScale
            AppState.notificationsAllowed = prefs.notificationsAllowed
            ActivityLog.init(this@McpService)
            ActivityLog.thumbnailsEnabled = prefs.thumbnails
            enableExtras(prefs)

            val device = PhoneDevice(this@McpService)
            val tools = PhoneTools(this@McpService, device, AppGuard.default(packageName, links::packages), AppPolicy(this@McpService), AppState)
            fun handler(tools: List<Tool>, instructions: String) = McpHandler(
                tools = tools, serverName = "phone-mcp", serverVersion = BuildConfig.VERSION_NAME,
                instructions = instructions,
                onToolCall = {
                    AppState.addActivity(it)
                    ActivityLog.record(it)
                    lastActivity = System.currentTimeMillis(); lastToolCall = lastActivity
                    updateScreenLock()
                },
            )
            val handler = handler(tools.all, serverInstructions(Shell.describe()))
            val forPictures = handler(tools.forApps(video = false), appInstructions(Shell.describe(), video = false))
            val forVideo = handler(tools.forApps(video = true), appInstructions(Shell.describe(), video = true))
            // A named tunnel's public hostname points at a fixed port (set in the Cloudflare dashboard); otherwise any free one.
            val named = if (mode == ConnectionMode.CLOUDFLARE_NAMED) {
                val token = prefs.cfToken; val host = prefs.cfHostname
                if (NamedTunnelConfig.tunnelId(token) == null || host.isEmpty()) {
                    fail("Set up your own domain first: paste the tunnel token from Cloudflare and the hostname, below Connection.")
                    return@launch
                }
                NamedTunnelConfig(token, host, prefs.cfPort)
            } else null
            AppState.redactions = listOfNotNull(prefs.secret, named?.token)
            val port = named?.port ?: ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val signIn = prefs.signIn
            val oauth = if (signIn) OAuth.server(this@McpService) else null
            publicBase = null
            val http = HttpServer(port, { prefs.secret }, handler, onRequest = { lastActivity = System.currentTimeMillis() },
                oauth = oauth, publicBase = { publicBase }, onAuthorize = { req -> oauth?.let { askSignIn(it, req) } },
                links = links, appHandler = { video -> if (video) forVideo else forPictures })
            try {
                // Stop pressed while starting: don't open a server for a service that is gone.
                if (!isActive) return@launch
                http.start()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Server failed to start on port $port: ${e.message}")
                return@launch
            }
            server = http
            links.open(port)
            starting = false
            acquireWakeLock()
            val path = if (signIn) "/mcp" else Secrets.endpointPath(prefs.secret)

            when (mode) {
                ConnectionMode.LOCAL_ONLY -> {
                    publicBase = "http://127.0.0.1:$port"
                    AppState.update {
                        it.copy(phase = Phase.RUNNING, url = "http://127.0.0.1:$port$path",
                            status = if (onlyThisPhone) "Running on this phone only, for the apps you connected."
                                else "Running locally on port $port. Claude can't reach this; use it for testing with adb forward.")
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
                ConnectionMode.CLOUDFLARE_NAMED -> {
                    AppState.update { it.copy(status = "Connecting to your Cloudflare tunnel…") }
                    tunnel = QuickTunnel(this@McpService, port, scope,
                        onUrl = urlHandler(path, fixedUrl = true),
                        onLog = AppState::addTunnelLog,
                        onStatus = ::setWaitingStatus,
                        named = named,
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
            if (prefs.takeoverEnabled) startTakeover(device)
            if (prefs.openClaudeOnStart && !onlyThisPhone) openClaudeFloating()
        }
    }

    /**
     * Root if it's granted (unless the user chose Shizuku), else Shizuku. Calls [fail] and returns null
     * when neither works.
     */
    private suspend fun pickBackend(choice: BackendChoice): Backend? {
        if (choice != BackendChoice.SHIZUKU) {
            AppState.update { it.copy(status = "Checking root…") }
            if (RootShell.isAvailable()) return Backend.ROOT
            if (choice == BackendChoice.ROOT) {
                AppState.update { it.copy(root = false) }
                fail("Root not granted. Allow Phone MCP in your root manager (Magisk / KernelSU / APatch), then start again.")
                return null
            }
        }
        if (!ShizukuShell.running()) {
            fail(if (choice == BackendChoice.AUTO)
                "Phone MCP needs root or Shizuku. Root wasn't granted and Shizuku isn't running. Install Shizuku, start it " +
                    "(wireless debugging works without a computer), then start again."
            else "Shizuku isn't running. Open Shizuku, start it, then start again.")
            return null
        }
        if (!ShizukuShell.hasPermission()) {
            AppState.update { it.copy(status = "Allow Phone MCP in Shizuku's prompt…") }
            if (!ShizukuShell.requestPermission()) {
                fail("Shizuku permission not granted. Allow Phone MCP in Shizuku, then start again.")
                return null
            }
        }
        AppState.update { it.copy(status = "Connecting to Shizuku…") }
        if (!ShizukuShell.connect(this)) {
            fail("Phone MCP's helper didn't start in Shizuku. Restart Shizuku, then start again.")
            return null
        }
        return Backend.SHIZUKU
    }

    // ---------- Sign-in (OAuth) ----------

    /** The public base URL (no path) once the tunnel reports it; the OAuth endpoints are built from it. */
    @Volatile private var publicBase: String? = null

    /** Asks the user on the phone whether a connector may sign in, and gives the OAuth server the answer. */
    private fun askSignIn(oauth: OAuthServer, req: AuthRequest) {
        scope.launch {
            val code = req.pairingCode.chunked(3).joinToString(" ")
            val title = "Let a connector sign in?"
            // The app's name is whatever it says; where it sends the sign-in is what tells Claude from a look-alike.
            val host = runCatching { java.net.URI(req.redirectUri).host }.getOrNull() ?: req.redirectUri.take(60)
            val detail = "An app calling itself \"${req.clientName.take(60)}\" wants to control this phone through Phone MCP. " +
                "It signs in at $host.\n\n" +
                "Allow it only if you just added Phone MCP in Claude, $host is Claude's (claude.ai), and your browser shows the code $code."
            val deadline = System.currentTimeMillis() + OAuthServer.REQUEST_TTL_MS
            while (isActive && System.currentTimeMillis() < deadline) {
                val d = Approvals.request(this@McpService, title, detail, null, waitMs = 25_000) ?: continue
                oauth.decide(req.id, d != Decision.DENY)
                return@launch
            }
        }
    }

    // ---------- The Claude app beside Claude's work ----------

    /**
     * Opens the Claude app in a floating window, so the user can chat while Claude works full screen
     * under it. Android lets only the launcher turn an app into a bubble, so this uses a freeform window,
     * which needs the phone's floating-window support (the developer option "Enable freeform windows").
     * Without it, the tunnel log says how to open the bubble by hand.
     */
    private suspend fun openClaudeFloating() {
        val pkg = "com.anthropic.claude"
        val component = packageManager.getLaunchIntentForPackage(pkg)?.component ?: return
        val freeform = Shell.exec("pm has-feature android.software.freeform_window_management").output.contains("true") ||
            Shell.exec("settings get global enable_freeform_support").output.trim() == "1"
        if (!freeform) {
            AppState.addTunnelLog("Phone MCP: to chat beside Claude's work, long-press the Claude app's icon and pick Bubble. " +
                "(Opening it floating by itself needs the developer option \"Enable freeform windows\".)")
            return
        }
        val r = Shell.exec("am start --windowingMode 5 -n ${Shell.quote(component.flattenToString())}")
        if (!r.ok) AppState.addTunnelLog("Phone MCP: couldn't open the Claude app as a floating window: ${r.output.take(200)}")
    }

    // ---------- Takeover ----------

    private fun startTakeover(device: PhoneDevice) {
        takeoverWatcher = TakeoverWatcher(this, scope,
            isPaused = { AppState.paused },
            // The user's chat app when it is in front (the AI can't act there), floating windows, and system UI such as a collapsed bubble's icon or the status bar.
            isOnFloatingWindow = { x, y ->
                A11y.systemWindowAt(0, x, y) || device.foregroundPackage(0) in Links.book(this).packages() || run { device.refreshFloating(); device.floating(0).visible.any { it.bounds.contains(x, y) } }
            },
            onTakeover = {
                AppState.update { it.copy(paused = true, autoPaused = false, takeover = true) }
                ControlBorder.hide()
                updateScreenLock()
                notifyNow()
            },
            onLog = AppState::addTunnelLog,
        ).also { it.start() }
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
        extrasOn = true
        // Lets the approval prompt open over other apps (Android blocks background activity starts otherwise).
        Shell.exec("appops set $packageName SYSTEM_ALERT_WINDOW allow")
        Shell.exec("pm grant $packageName android.permission.POST_NOTIFICATIONS")
        if (!A11y.enable()) AppState.addTunnelLog("Phone MCP: accessibility service didn't start; using uiautomator for the UI tree.")
        if (prefs.notificationsAllowed && !Notifications.ensureAccess(this))
            AppState.addTunnelLog("Phone MCP: notification access didn't connect.")
        ControlBorder.enabled = prefs.borderEnabled
        ControlBorder.statusEnabled = prefs.statusLabel
        ControlBorder.cursorEnabled = prefs.cursor
        dev.phonemcp.agent.AgentHub.paneFps = prefs.agentPaneFps
        try { dev.phonemcp.agent.AgentHub.recover(this) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {}
        ControlBorder.attach(this)
    }

    /** Undoes [enableExtras] and the background screen. Runs after the service scope is cancelled. */
    private fun disableExtras() {
        Approvals.clearSession()
        ControlBorder.detach()
        teardown = CoroutineScope(Dispatchers.IO).launch {
            withContext(NonCancellable) {
                runCatching { BackgroundDisplay.stop() }
                runCatching { dev.phonemcp.agent.AgentHub.stopAll() }
                runCatching { A11y.disable() }
                runCatching { Notifications.revokeAccess() }
                if (Shell.backend == Backend.SHIZUKU) runCatching { ShizukuShell.disconnect() }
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
                publicBase = base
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
        AppState.update { it.copy(phase = Phase.STOPPED, status = message, url = null, action = null, paused = false, autoPaused = false, takeover = false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanup() {
        live = false
        starting = false
        takeoverWatcher?.stop(); takeoverWatcher = null
        tunnel?.stop(); tunnel = null
        server?.stop(); server = null
        Links.book(this).close()
        // Also after a start that failed part way: what it switched on must not stay on.
        if (extrasOn) { extrasOn = false; disableExtras() }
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
        // Late tunnel output after a stop must not bring back a notification with no server behind it.
        if (!live) return
        val s = AppState.ui.value
        val text = when {
            s.takeover -> "You touched the screen, so the AI paused. Tap Resume to hand control back"
            s.autoPaused -> "Paused (no requests for a while). Tap Resume to let the AI in again"
            s.paused -> "Paused: the AI can't see or control the phone"
            s.phase == Phase.RUNNING -> "An AI can see and control this phone"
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
