package dev.phonemcp.tunnel

import android.content.Context
import android.net.ConnectivityManager
import dev.phonemcp.ActionLink
import dev.phonemcp.device.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.net.Inet6Address

/** Common shape of the ways to publish the local server. */
interface Tunnel {
    fun start()
    fun stop()
}

/**
 * Publishes the local server with Tailscale Funnel at a fixed https://<name>.<tailnet>.ts.net URL.
 *
 * Runs the tsfunnel helper (tools/tsfunnel, shipped as libtsfunnel.so) as root: an ordinary app
 * process may not read the network interface list Tailscale needs on Android 11+, and the app
 * already requires root. The helper exits when its stdin closes, and stop() also kills it by
 * name, so it can't outlive the server.
 *
 * The login is kept in [stateDir], so after the first time the same URL comes back on every start.
 */
class FunnelTunnel(
    private val context: Context,
    private val localPort: Int,
    private val hostname: String,
    private val scope: CoroutineScope,
    private val onUrl: (String?) -> Unit,
    private val onAction: (ActionLink?) -> Unit,
    private val onLog: (String) -> Unit,
    private val onStatus: (String) -> Unit,
) : Tunnel {
    companion object {
        const val BINARY = "libtsfunnel.so"
        fun stateDir(context: Context) = File(context.filesDir, "tailscale")

        /** Forgets the Tailscale login (the device stays listed in the admin console until removed there). */
        suspend fun logout(context: Context) {
            RootShell.exec("pkill -f $BINARY; rm -rf ${RootShell.quote(stateDir(context).absolutePath)}")
        }

        /** Tailscale device names: lowercase letters, digits and dashes. */
        fun cleanHostname(raw: String) =
            raw.lowercase().replace(Regex("[^a-z0-9-]"), "-").trim('-').take(63).ifEmpty { "phone-mcp" }
    }

    private var job: Job? = null
    @Volatile private var process: Process? = null

    override fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            var backoffMs = 10_000L
            while (isActive) {
                val startedAt = System.currentTimeMillis()
                var error: String? = null
                try {
                    error = runOnce()
                } catch (e: Exception) {
                    if (!isActive) break
                    error = e.message
                    onLog("funnel error: ${e.message}")
                }
                onUrl(null)
                onAction(null)
                if (!isActive) break
                if (System.currentTimeMillis() - startedAt > 120_000) backoffMs = 10_000L
                onStatus((error ?: "Tailscale helper stopped.") + " Retrying in ${backoffMs / 1000}s.")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(5 * 60_000L)
            }
        }
    }

    /** Runs the helper until it exits. Returns its PHONEMCP_ERROR message, if any. */
    private suspend fun runOnce(): String? {
        val bin = File(context.applicationInfo.nativeLibraryDir, BINARY)
        if (!bin.exists()) throw IllegalStateException("Tailscale helper missing from APK (${bin.path})")
        val dir = stateDir(context).absolutePath
        val q = RootShell::quote
        // Not `env NAME=value path`: Android's install path contains "==" (e.g. /data/app/~~AbC==/...),
        // and env reads any argument with "=" as a variable, so it would never reach the binary.
        val cmd = "export CLOUDFLARED_DNS=${q(dnsServers().joinToString(","))}; " +
            "export SSL_CERT_DIR=/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts; " +
            "export TS_NO_LOGS_NO_SUPPORT=true; export HOME=${q(dir)}; " +
            "exec ${q(bin.absolutePath)} -dir ${q(dir)} -hostname ${q(hostname)} -target http://127.0.0.1:$localPort"
        // Make sure no helper from an earlier run is still holding the node.
        RootShell.exec("pkill -f $BINARY; mkdir -p ${q(dir)}")
        onStatus("Starting Tailscale…")
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        process = p
        var error: String? = null
        try {
            runInterruptible {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val kind = line.substringBefore(' ')
                        val value = line.substringAfter(' ', "").trim()
                        when (kind) {
                            "PHONEMCP_STATE" -> {
                                onLog("state: $value")
                                when (value) {
                                    "NeedsLogin" -> onStatus("Log in to Tailscale to continue (button below).")
                                    "NeedsMachineAuth" -> onStatus("Approve this device in the Tailscale admin console.")
                                    "Running" -> { onAction(null); onStatus("Logged in. Turning on Funnel…") }
                                    "FunnelEnabled" -> { onAction(null); onStatus("Funnel enabled. Getting a certificate…") }
                                    else -> onStatus("Tailscale: $value…")
                                }
                            }
                            "PHONEMCP_LOGIN" -> {
                                onLog("login link received")
                                onAction(ActionLink("Log in to Tailscale",
                                    "Sign in with the account whose tailnet this phone should join. You only do this once.",
                                    "Open login page", value))
                            }
                            "PHONEMCP_ENABLE" -> {
                                onLog("Funnel enable link received")
                                onStatus("One more step: tap Enable Funnel below and confirm.")
                                onAction(ActionLink("Turn on Funnel",
                                    "Opens a Tailscale page that turns on HTTPS and Funnel for your tailnet. Confirm there and come back; this continues by itself.",
                                    "Enable Funnel", value))
                            }
                            "PHONEMCP_URL" -> { onAction(null); onUrl(value) }
                            "PHONEMCP_ERROR" -> { error = value; onLog("error: $value") }
                            else -> onLog(line.take(300))
                        }
                    }
                }
            }
            val code = runInterruptible { p.waitFor() }
            onLog("tailscale helper exited with code $code")
        } finally {
            p.destroy()
            process = null
        }
        return error
    }

    /** The phone's DNS servers for the active network, plus public fallbacks. */
    private fun dnsServers(): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val fromSystem = cm.activeNetwork?.let { cm.getLinkProperties(it) }?.dnsServers.orEmpty()
            .map { if (it is Inet6Address) "[${it.hostAddress?.substringBefore('%')}]:53" else "${it.hostAddress}:53" }
        return (fromSystem + listOf("1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53")).distinct()
    }

    override fun stop() {
        job?.cancel()
        job = null
        process?.destroy()
        process = null
        // The helper runs as root; destroying our su client should close its stdin, but make sure.
        // Off the main thread: the root shell may be busy with a tool call.
        Thread { runBlocking { runCatching { RootShell.exec("pkill -f $BINARY", timeoutMs = 10_000) } } }.start()
        onUrl(null)
        onAction(null)
    }
}
