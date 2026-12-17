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
) {
    private var job: Job? = null
    @Volatile private var process: Process? = null

    private val urlRegex = Regex("""https://[a-z0-9-]+\.trycloudflare\.com""")

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            var backoffMs = 2_000L
            while (isActive) {
                val startedAt = System.currentTimeMillis()
                try {
                    runOnce()
                } catch (e: Exception) {
                    if (!isActive) break
                    onLog("tunnel error: ${e.message}")
                }
                onUrl(null)
                if (!isActive) break
                if (System.currentTimeMillis() - startedAt > 60_000) backoffMs = 2_000L
                onLog("cloudflared stopped; restarting in ${backoffMs / 1000}s")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    private suspend fun runOnce() {
        val bin = File(context.applicationInfo.nativeLibraryDir, "libcloudflared.so")
        if (!bin.exists()) throw IllegalStateException("cloudflared binary missing from APK (${bin.path})")
        val home = File(context.filesDir, "cloudflared").apply { mkdirs() }
        val pb = ProcessBuilder(
            bin.absolutePath, "tunnel", "--no-autoupdate",
            "--url", "http://127.0.0.1:$localPort",
        ).redirectErrorStream(true).directory(home)
        pb.environment().apply {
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
                        onLog(line.take(300))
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

    fun stop() {
        job?.cancel()
        job = null
        process?.destroy()
        process = null
        onUrl(null)
    }
}
