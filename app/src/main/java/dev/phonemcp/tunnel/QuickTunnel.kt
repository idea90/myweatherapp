package dev.phonemcp.tunnel

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.net.Inet6Address

/**
 * Runs cloudflared as a child process to open a Cloudflare quick tunnel (a random
 * https://xxxx.trycloudflare.com URL, no account needed) to the local server.
 *
 * The binary ships inside the APK as libcloudflared.so so Android installs it executable.
 * If cloudflared exits (network change, Cloudflare drop), it is restarted with backoff. A restart
 * gets a NEW quick-tunnel URL, so the Claude connector has to be updated: onUrl reports it.
 */
class QuickTunnel(
    private val context: Context,
    private val localPort: Int,
    private val scope: CoroutineScope,
    private val onUrl: (String?) -> Unit,
    private val onLog: (String) -> Unit,
    /** Human-readable status while not connected (waiting, rate limited...). */
    private val onStatus: (String) -> Unit = {},
    /** Set for a named tunnel on the user's own domain; null for a quick tunnel. */
    private val named: NamedTunnelConfig? = null,
) : Tunnel {
    private var job: Job? = null
    @Volatile private var process: Process? = null

    private val urlRegex = Regex("""https://[a-z0-9-]+\.trycloudflare\.com""")

    /** Set when Cloudflare answers 429: every restart asks for a NEW quick tunnel, so retrying fast makes it worse. */
    @Volatile private var rateLimited = false

    companion object {
        private const val MIN_BACKOFF_MS = 5_000L
        private const val MAX_BACKOFF_MS = 5 * 60_000L
        private const val RATE_LIMIT_WAIT_MS = 10 * 60_000L
    }

    override fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            var backoffMs = MIN_BACKOFF_MS
            while (isActive) {
                val startedAt = System.currentTimeMillis()
                rateLimited = false
                try {
                    runOnce()
                } catch (e: Exception) {
                    if (!isActive) break
                    onLog("tunnel error: ${e.message}")
                }
                onUrl(null)
                if (!isActive) break
                if (System.currentTimeMillis() - startedAt > 60_000) backoffMs = MIN_BACKOFF_MS
                if (rateLimited) {
                    val min = RATE_LIMIT_WAIT_MS / 60_000
                    onLog("Cloudflare is rate-limiting new quick tunnels from this IP; waiting $min min")
                    onStatus("Cloudflare is limiting new quick tunnels from your connection (too many restarts). " +
                        "Retrying in $min min. Switching Wi-Fi/mobile data gives a new IP.")
                    delay(RATE_LIMIT_WAIT_MS)
                    continue
                }
                onLog("cloudflared stopped; restarting in ${backoffMs / 1000}s")
                onStatus("Tunnel stopped; retrying in ${backoffMs / 1000}s")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
        }
    }

    private suspend fun runOnce() {
        val bin = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")
        if (!bin.exists()) throw IllegalStateException("cloudflared binary missing from APK (${bin.path})")
        val home = File(context.filesDir, "cloudflared").apply { mkdirs() }
        val args = if (named == null) listOf(bin.absolutePath, "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:$localPort")
            else listOf(bin.absolutePath, "tunnel", "--no-autoupdate", "run")
        val pb = ProcessBuilder(args).redirectErrorStream(true).directory(home)
        pb.environment().apply {
            // The token goes in the environment, not the command line, so other processes can't read it.
            if (named != null) put("TUNNEL_TOKEN", named.token)
            put("HOME", home.absolutePath)
            put("CLOUDFLARED_DNS", dnsServers().joinToString(","))
            // Go on linux/arm64 does not know where Android keeps CA certificates.
            put("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts")
            put("NO_AUTOUPDATE", "true")
        }
        val p = pb.start()
        process = p
        try {
            runInterruptible {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        onLog((if (named == null) line else line.replace(named.token, "[token]")).take(300))
                        if (named != null) {
                            if ("Registered tunnel connection" in line) onUrl("https://${named.hostname}")
                            continue
                        }
                        if ("status 429" in line) rateLimited = true
                        urlRegex.find(line)?.let { onUrl(it.value) }
                    }
                }
            }
            val code = runInterruptible { p.waitFor() }
            onLog("cloudflared exited with code $code")
        } finally {
            p.destroy()
            process = null
        }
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
        onUrl(null)
    }
}
