package dev.phonemcp

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.phonemcp.border.ControlBorder
import dev.phonemcp.device.PhoneDevice
import dev.phonemcp.mcp.AppGuard
import dev.phonemcp.mcp.ToolCallRecord
import dev.phonemcp.notify.Notifications
import dev.phonemcp.policy.AppPolicy
import dev.phonemcp.policy.AppPolicyScreen
import dev.phonemcp.device.BackendChoice
import dev.phonemcp.tunnel.FunnelTunnel
import dev.phonemcp.tunnel.NamedTunnelConfig
import dev.phonemcp.ui.ActionRow
import dev.phonemcp.ui.Dot
import dev.phonemcp.ui.Gutter
import dev.phonemcp.ui.Ic
import dev.phonemcp.ui.ListRow
import dev.phonemcp.ui.MonoStyle
import dev.phonemcp.ui.Palette
import dev.phonemcp.ui.PhoneMcpTheme
import dev.phonemcp.ui.PlainSlider
import dev.phonemcp.ui.PlainSwitch
import dev.phonemcp.ui.RadioRow
import dev.phonemcp.ui.Rule
import dev.phonemcp.ui.SectionHeader
import dev.phonemcp.ui.SolidButton
import dev.phonemcp.ui.StackedRow
import dev.phonemcp.ui.TextAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            PhoneMcpTheme {
                var screen by remember { mutableStateOf("home") }
                Box(Modifier.fillMaxSize().background(Palette.Bg)) {
                    if (screen != "home") BackHandler { screen = "home" }
                    when (screen) {
                        "access" -> AppAccessScreen(onBack = { screen = "home" })
                        "activity" -> ActivityLogScreen(onBack = { screen = "home" })
                        "macros" -> MacrosScreen(onBack = { screen = "home" })
                        else -> HomeScreen(onOpen = { screen = it })
                    }
                }
            }
        }
    }
}

@Composable
private fun AppAccessScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val policy = remember { AppPolicy(ctx) }
    val guard = remember { AppGuard.default(ctx.packageName, dev.phonemcp.link.Links.book(ctx)::packages) }
    val apps = remember { PhoneDevice(ctx).launchableApps().map { it.label to it.pkg } }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        AppPolicyScreen(policy, apps, alwaysBlocked = { guard.reasonBlocked(it) != null }, onBack = onBack)
    }
}

private fun copy(ctx: android.content.Context, label: String, text: String) =
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))

/** Shows the host and hides the secret path, so the URL isn't readable over your shoulder or in a screen recording. */
private fun maskUrl(url: String): String {
    val start = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
    val slash = url.indexOf('/', start)
    return if (slash < 0) url.substring(start) else url.substring(start, slash) + "/" + "•".repeat(8)
}

@Composable
private fun HomeScreen(onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val state by AppState.ui.collectAsState()
    var mode by remember { mutableStateOf(prefs.mode) }
    var idle by remember { mutableIntStateOf(prefs.idleMinutes) }
    var scale by remember { mutableFloatStateOf(prefs.screenshotScale) }
    val running = state.phase == Phase.RUNNING || state.phase == Phase.STARTING

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())) {
        Text("Phone MCP", style = MaterialTheme.typography.displaySmall, color = Palette.Ink,
            modifier = Modifier.padding(start = Gutter, end = Gutter, top = 28.dp, bottom = 20.dp))

        ServerRow(state, idle, running)

        state.action?.let { a ->
            Column(
                Modifier.padding(horizontal = Gutter, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(Palette.Surface).border(1.dp, Palette.Line, RoundedCornerShape(8.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(a.title, style = MaterialTheme.typography.titleMedium, color = Palette.Ink)
                Text(a.text, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SolidButton(a.button, onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(a.url))) } })
                    TextAction("Copy link", onClick = { copy(ctx, a.title, a.url) })
                }
            }
        }

        state.url?.let { url -> ConnectorSection(url, state.paused) }

        Rule(Modifier.padding(top = 20.dp))
        SectionHeader("Connection")
        RadioRow("Cloudflare quick tunnel", "Public https URL, no account. It changes each time you start the server; Pause keeps it.",
            mode == ConnectionMode.QUICK_TUNNEL, !running) { mode = ConnectionMode.QUICK_TUNNEL; prefs.mode = mode }
        RadioRow("Your own domain (Cloudflare)", "A fixed URL on a domain you have on Cloudflare, through a tunnel you make in its dashboard.",
            mode == ConnectionMode.CLOUDFLARE_NAMED, !running) { mode = ConnectionMode.CLOUDFLARE_NAMED; prefs.mode = mode }
        if (mode == ConnectionMode.CLOUDFLARE_NAMED) NamedTunnelFields(prefs, enabled = !running)
        RadioRow("Tailscale Funnel", "A fixed ts.net URL you add in Claude once. Needs a free Tailscale account with HTTPS and Funnel on. Root only.",
            mode == ConnectionMode.TAILSCALE_FUNNEL, !running) { mode = ConnectionMode.TAILSCALE_FUNNEL; prefs.mode = mode }
        RadioRow("Local only", "For testing with adb forward. Claude can't reach it.",
            mode == ConnectionMode.LOCAL_ONLY, !running) { mode = ConnectionMode.LOCAL_ONLY; prefs.mode = mode }
        if (mode == ConnectionMode.TAILSCALE_FUNNEL) {
            var host by remember { mutableStateOf(prefs.tsHostname) }
            OutlinedTextField(
                value = host, enabled = !running, singleLine = true,
                onValueChange = { host = it; prefs.tsHostname = FunnelTunnel.cleanHostname(it) },
                label = { Text("Device name (first part of the URL)") },
                shape = RoundedCornerShape(8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Palette.Ink, unfocusedBorderColor = Palette.Line, focusedLabelColor = Palette.Ink,
                    unfocusedLabelColor = Palette.Ink2, cursorColor = Palette.Ink,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 8.dp),
            )
            val scope = rememberCoroutineScope()
            var loggedOut by remember { mutableStateOf(false) }
            ListRow(if (loggedOut) "Logged out of Tailscale" else "Log out of Tailscale", enabled = !running && !loggedOut,
                onClick = { scope.launch { if (runCatching { FunnelTunnel.logout(ctx) }.isSuccess) loggedOut = true } })
        }

        var signIn by remember { mutableStateOf(prefs.signIn) }
        ListRow("Sign in instead of a secret URL", "Claude signs in (OAuth) and you approve it on this phone. Best with a fixed URL.", enabled = !running) {
            PlainSwitch(signIn, { on -> signIn = on; prefs.signIn = on }, enabled = !running)
        }
        if (signIn) {
            val oauth = remember { dev.phonemcp.oauth.OAuth.server(ctx) }
            var count by remember { mutableIntStateOf(oauth.signedInCount()) }
            ListRow("Sign out all connectors", if (count == 0) "None signed in" else "$count signed in",
                enabled = count > 0, titleColor = Palette.Red, onClick = { oauth.signOutAll(); count = 0 })
        }

        val links = remember { dev.phonemcp.link.Links.book(ctx) }
        var linked by remember { mutableStateOf(links.all()) }
        // An app may have been connected on another screen meanwhile.
        androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { linked = links.all(); onPauseOrDispose { } }
        if (linked.isNotEmpty()) {
            Rule(Modifier.padding(top = 12.dp))
            SectionHeader("Connected apps on this phone")
            linked.forEach { app ->
                ListRow(app.name, "Its AI can control this phone. It asks before each app.") {
                    TextAction("Disconnect", color = Palette.Red, onClick = { links.remove(app.pkg); linked = links.all() })
                }
            }
        }

        Rule(Modifier.padding(top = 12.dp))
        SectionHeader("Access")
        var backend by remember { mutableStateOf(prefs.backendChoice) }
        RadioRow("Automatic", "Root if it's granted, otherwise Shizuku.", backend == BackendChoice.AUTO, !running) {
            backend = BackendChoice.AUTO; prefs.backendChoice = backend
        }
        RadioRow("Root", "Magisk, KernelSU or APatch.", backend == BackendChoice.ROOT, !running) {
            backend = BackendChoice.ROOT; prefs.backendChoice = backend
        }
        RadioRow("Shizuku", "For phones without root: start Shizuku (wireless debugging works) and allow Phone MCP in it. " +
            "Everything works except Tailscale Funnel.", backend == BackendChoice.SHIZUKU, !running) {
            backend = BackendChoice.SHIZUKU; prefs.backendChoice = backend
        }

        Rule(Modifier.padding(top = 12.dp))
        SectionHeader("What Claude may do")
        ListRow("App access and extra powers", "Per app, plus clipboard, files, settings, log and shell", onClick = { onOpen("access") }) {
            Ic(R.drawable.ic_chevron_right, Palette.Ink3)
        }
        var takeover by remember { mutableStateOf(prefs.takeoverEnabled) }
        ListRow("Pause when I touch the screen", "If you touch the screen while Claude is using it, Claude pauses until you tap Resume. Applies from the next start.") {
            PlainSwitch(takeover, { on -> takeover = on; prefs.takeoverEnabled = on })
        }
        ListRow("Macros", "Action sequences Claude recorded", onClick = { onOpen("macros") }) {
            Ic(R.drawable.ic_chevron_right, Palette.Ink3)
        }
        var border by remember { mutableStateOf(prefs.borderEnabled) }
        ListRow("Orange border", "Outline the screen while Claude is using it") {
            PlainSwitch(border, { on -> border = on; prefs.borderEnabled = on; ControlBorder.enabled = on })
        }
        var openClaude by remember { mutableStateOf(prefs.openClaudeOnStart) }
        ListRow("Open Claude beside its work", "On start, open the Claude app as a floating window (needs freeform windows; otherwise use Bubble from its icon)") {
            PlainSwitch(openClaude, { on -> openClaude = on; prefs.openClaudeOnStart = on })
        }
        var label by remember { mutableStateOf(prefs.statusLabel) }
        ListRow("What Claude is doing", "A small label in the status bar: tapping, typing, thinking") {
            PlainSwitch(label, { on -> label = on; prefs.statusLabel = on; ControlBorder.statusEnabled = on })
        }
        var cursor by remember { mutableStateOf(prefs.cursor) }
        ListRow("Claude's cursor", "A pointer where Claude taps, a hand when it drags") {
            PlainSwitch(cursor, { on -> cursor = on; prefs.cursor = on; ControlBorder.cursorEnabled = on })
        }
        var paneFps by remember { mutableFloatStateOf(prefs.agentPaneFps.toFloat()) }
        StackedRow("Agent pane smoothness: ${paneFps.toInt()} pictures a second",
            "How smoothly the agents window shows each agent's screen. Lower is lighter on the phone. Applies at once.") {
            Slider(value = paneFps, onValueChange = { paneFps = it; dev.phonemcp.agent.AgentHub.paneFps = it.toInt() }, valueRange = 5f..60f,
                onValueChangeFinished = { prefs.agentPaneFps = paneFps.toInt() })
        }
        var keepOn by remember { mutableStateOf(prefs.keepScreenOn) }
        ListRow("Keep screen on", "While Claude is working, until 2 min after its last action") {
            PlainSwitch(keepOn, { on -> keepOn = on; prefs.keepScreenOn = on })
        }
        var notif by remember { mutableStateOf(prefs.notificationsAllowed) }
        val scope = rememberCoroutineScope()
        ListRow("Notifications", "Let Claude read, open and clear them") {
            PlainSwitch(notif, { on ->
                notif = on; prefs.notificationsAllowed = on; AppState.notificationsAllowed = on
                if (running) scope.launch { runCatching { if (on) Notifications.ensureAccess(ctx) else Notifications.revokeAccess() } }
            })
        }

        Rule(Modifier.padding(top = 12.dp))
        SectionHeader("Session")
        ListRow("Auto-pause", "After this long without requests. The URL keeps working.", enabled = !running) {
            Text(if (idle == 0) "Never" else "$idle min", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
        }
        PlainSlider(idle.toFloat(), { idle = it.toInt() }, 0f..60f, steps = 11, enabled = !running, onDone = { prefs.idleMinutes = idle })
        ListRow("Screenshot size", "Smaller uses less of Claude's context", enabled = !running) {
            Text("${(scale * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
        }
        PlainSlider(scale, { scale = it }, 0.25f..1f, enabled = !running,
            onDone = { prefs.screenshotScale = scale; AppState.screenshotScale = scale })
        var regenerated by remember { mutableStateOf(false) }
        ListRow(if (regenerated) "New secret made" else "Regenerate secret", "Old connector URLs stop working",
            enabled = !running && !regenerated, titleColor = Palette.Red, onClick = { prefs.regenerateSecret(); regenerated = true })

        Rule(Modifier.padding(top = 12.dp))
        SectionHeader("Activity")
        ActivityList(state.activity)
        ListRow("Activity log", "Saved for 7 days, with pictures of the screen", onClick = { onOpen("activity") }) {
            Ic(R.drawable.ic_chevron_right, Palette.Ink3)
        }

        Rule(Modifier.padding(top = 12.dp))
        SectionHeader("Diagnostics")
        LogRows(state.tunnelLog)
        ListRow("Version", trailing = { Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2) })
        ListRow("Access", trailing = {
            Text(state.backend ?: if (state.root == false) "Root not granted" else "Checked on start",
                style = MaterialTheme.typography.bodyMedium, color = if (state.root == false && state.backend == null) Palette.Red else Palette.Ink2)
        })
        Spacer(Modifier.height(32.dp))
    }
}

/** True for [ControlBorder.LINGER_MS] after Claude's last call: the same time the orange border stays up. */
@Composable
private fun claudeActive(activity: List<ToolCallRecord>, running: Boolean): Boolean {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) { while (running) { now = System.currentTimeMillis(); delay(1000) } }
    val last = activity.firstOrNull() ?: return false
    return running && now - last.atEpochMs < ControlBorder.LINGER_MS
}

@Composable
private fun ServerRow(state: UiState, idle: Int, running: Boolean) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val active = claudeActive(state.activity, state.phase == Phase.RUNNING && !state.paused)
    // The hero card: big status words, and the server switch. Its colours follow the wallpaper.
    val on = state.phase == Phase.RUNNING && !state.paused
    val bg by androidx.compose.animation.animateColorAsState(if (on || state.phase == Phase.STARTING) cs.primaryContainer else cs.surfaceContainerHigh, label = "hero")
    val fg = if (on || state.phase == Phase.STARTING) cs.onPrimaryContainer else cs.onSurface
    Column(
        Modifier.padding(horizontal = 14.dp).fillMaxWidth().clip(RoundedCornerShape(36.dp)).background(bg).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val (small, big) = when {
            state.phase == Phase.STOPPED -> "STOPPED" to "Server is off"
            state.phase == Phase.STARTING -> "STARTING" to "Opening the tunnel"
            state.phase == Phase.ERROR -> "PROBLEM" to "Couldn't start"
            state.paused -> "PAUSED" to "Claude is paused"
            active -> "IN CONTROL" to "Claude is using the phone"
            else -> "RUNNING" to "Claude can connect"
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val pulse = active && !state.paused
            Dot(if (pulse) cs.tertiary else if (on) cs.primary else cs.outline, 12.dp)
            Spacer(Modifier.width(10.dp))
            Text(small, style = MaterialTheme.typography.labelMedium, color = fg)
            Spacer(Modifier.weight(1f))
            PlainSwitch(running, { v -> McpService.send(ctx, if (v) McpService.ACTION_START else McpService.ACTION_STOP) })
        }
        Text(big, style = MaterialTheme.typography.headlineMedium, color = fg)
        if (state.phase == Phase.STARTING)
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
        val line = when {
            state.phase == Phase.STOPPED -> "Turn it on to give Claude a connector URL."
            state.phase == Phase.STARTING -> state.status
            state.phase == Phase.ERROR -> state.status
            state.paused && state.takeover -> "Paused because you touched the screen. Tap Resume to hand control back to Claude."
            state.paused && state.autoPaused -> "Paused after $idle min without requests. Claude's calls are refused until you resume."
            state.paused -> "Claude's calls are refused until you resume."
            else -> "Add the URL below in Claude as a custom connector. Anyone with it can control the phone."
        }
        Text(line, style = MaterialTheme.typography.bodyMedium, color = if (state.phase == Phase.ERROR) cs.error else fg.copy(alpha = 0.85f))
        if (state.phase == Phase.RUNNING && !state.paused && state.status.isNotBlank())
            Text(state.status, style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = 0.7f))
        if (state.phase == Phase.RUNNING && state.paused)
            SolidButton("Resume", onClick = { McpService.send(ctx, McpService.ACTION_TOGGLE_PAUSE) })
    }
}

/** Hostname, tunnel token and port for a Cloudflare named tunnel. The token is never shown once saved. */
@Composable
private fun NamedTunnelFields(prefs: Prefs, enabled: Boolean) {
    var host by remember { mutableStateOf(prefs.cfHostname) }
    var tokenInput by remember { mutableStateOf("") }
    var tokenSaved by remember { mutableStateOf(NamedTunnelConfig.tunnelId(prefs.cfToken) != null) }
    var tokenError by remember { mutableStateOf(false) }
    var port by remember { mutableStateOf(prefs.cfPort.toString()) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Palette.Ink, unfocusedBorderColor = Palette.Line, focusedLabelColor = Palette.Ink,
        unfocusedLabelColor = Palette.Ink2, cursorColor = Palette.Ink,
    )
    Text("In the Cloudflare dashboard: Zero Trust, Networks, Tunnels, Create a tunnel (cloudflared). Add a public hostname " +
        "on your domain with service HTTP and URL 127.0.0.1:${port.toIntOrNull() ?: NamedTunnelConfig.DEFAULT_PORT}, then paste the token from the install command here.",
        style = MaterialTheme.typography.bodySmall, color = Palette.Ink2, modifier = Modifier.padding(horizontal = Gutter, vertical = 4.dp))
    OutlinedTextField(
        value = host, enabled = enabled, singleLine = true,
        onValueChange = { host = it; prefs.cfHostname = NamedTunnelConfig.cleanHostname(it) },
        label = { Text("Public hostname, e.g. phone.example.com") }, shape = RoundedCornerShape(8.dp), colors = fieldColors,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 4.dp),
    )
    OutlinedTextField(
        value = tokenInput, enabled = enabled, singleLine = true,
        onValueChange = { v ->
            tokenInput = v
            val t = NamedTunnelConfig.extractToken(v)
            if (t != null && NamedTunnelConfig.tunnelId(t) != null) { prefs.cfToken = t; tokenSaved = true; tokenError = false; tokenInput = "" }
            else tokenError = v.isNotBlank()
        },
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        label = { Text(if (tokenSaved) "Tunnel token saved (paste to replace)" else "Tunnel token") },
        isError = tokenError, shape = RoundedCornerShape(8.dp), colors = fieldColors,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 4.dp),
    )
    if (tokenError) Text("That isn't a Cloudflare tunnel token.", style = MaterialTheme.typography.bodySmall, color = Palette.Red,
        modifier = Modifier.padding(horizontal = Gutter))
    OutlinedTextField(
        value = port, enabled = enabled, singleLine = true,
        onValueChange = { v -> port = v.filter { it.isDigit() }.take(5); port.toIntOrNull()?.takeIf { NamedTunnelConfig.validPort(it) }?.let { prefs.cfPort = it } },
        label = { Text("Local port (1024 to 65535)") }, shape = RoundedCornerShape(8.dp), colors = fieldColors,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 4.dp),
    )
}

@Composable
private fun ConnectorSection(url: String, paused: Boolean) {
    val ctx = LocalContext.current
    var reveal by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1800); copied = false } }

    Rule(Modifier.padding(top = 20.dp))
    SectionHeader("Connector URL")
    Text(if (reveal) url else maskUrl(url), style = MonoStyle, color = Palette.Ink,
        modifier = Modifier.padding(horizontal = Gutter, vertical = 6.dp))
    Text("Anyone with this URL can control the phone. Add it in Claude as a custom connector.",
        style = MaterialTheme.typography.bodySmall, color = Palette.Ink2, modifier = Modifier.padding(horizontal = Gutter))
    Spacer(Modifier.height(4.dp))
    ActionRow {
        TextAction(if (copied) "Copied" else "Copy", onClick = { copy(ctx, "Phone MCP URL", url); copied = true })
        TextAction(if (reveal) "Hide" else "Show", onClick = { reveal = !reveal })
        TextAction(if (showQr) "Hide QR code" else "QR code", onClick = { showQr = !showQr })
        if (!paused) TextAction("Pause", onClick = { McpService.send(ctx, McpService.ACTION_TOGGLE_PAUSE) })
    }
    if (showQr) {
        val qr = remember(url) { qrBitmap(url, 600) }
        Image(qr, contentDescription = "QR code of the connector URL",
            modifier = Modifier.padding(horizontal = Gutter, vertical = 8.dp).size(220.dp))
    }
}

@Composable
private fun ActivityList(activity: List<ToolCallRecord>) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    var all by remember { mutableStateOf(false) }
    if (activity.isEmpty()) {
        Text("Nothing yet. Each call Claude makes is listed here.", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2,
            modifier = Modifier.padding(horizontal = Gutter, vertical = 8.dp))
        return
    }
    Column(Modifier.padding(horizontal = Gutter, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        (if (all) activity else activity.take(10)).forEach { r ->
            Row {
                Text(fmt.format(Date(r.atEpochMs)), style = MonoStyle, color = Palette.Ink3)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.tool + if (r.ok) "" else " (refused or failed)", style = MonoStyle,
                        color = if (r.ok) Palette.Ink else Palette.Red)
                    if (r.summary.isNotBlank()) Text(r.summary.replace('\n', ' '), style = MaterialTheme.typography.bodySmall,
                        color = Palette.Ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (activity.size > 10) ActionRow { TextAction(if (all) "Show fewer" else "Show all ${activity.size}", onClick = { all = !all }) }
}

@Composable
private fun LogRows(log: List<String>) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    ListRow("Tunnel log", onClick = { open = !open }) {
        Text(if (open) "Hide" else "${log.size} lines", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink2)
    }
    if (open) {
        Box(Modifier.padding(horizontal = Gutter).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Palette.Fill)
            .horizontalScroll(rememberScrollState()).padding(12.dp)) {
            SelectionContainer {
                Text(log.joinToString("\n").ifEmpty { "(empty)" }, style = MonoStyle.copy(fontSize = 12.sp), color = Palette.Ink2)
            }
        }
        ActionRow { TextAction("Copy log", onClick = { copy(ctx, "Phone MCP tunnel log", log.joinToString("\n")) }) }
    }
}

private fun qrBitmap(text: String, size: Int): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { i -> if (matrix.get(i % size, i / size)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}
