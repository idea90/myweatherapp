package dev.phonemcp.device

import android.os.ParcelFileDescriptor
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * The Shizuku user service: runs in its own process with Shizuku's identity (shell, or root when
 * Shizuku itself was started with root). It is not a normal app process, so it only runs commands.
 */
class ShellService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String, timeoutMs: Long): String {
        val p = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        runCatching { p.outputStream.close() }
        // Read in pieces, so output read before a timeout isn't lost, and keep at most MAX chars: one reply
        // over Binder can't carry much more, and a too-big one used to cut the whole connection.
        val text = StringBuilder()
        var cut = false
        val reader = thread(name = "phonemcp-exec") {
            runCatching {
                val r = p.inputStream.bufferedReader(Charsets.UTF_8)
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf); if (n < 0) break
                    synchronized(text) { if (text.length < MAX) text.append(buf, 0, minOf(n, MAX - text.length)) else cut = true }
                }
            }
        }
        val done = p.waitFor(timeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
        if (!done) {
            // Children first (a pipeline like logcat | grep), then the shell.
            val id = pid(p)
            if (id > 0) runCatching { Runtime.getRuntime().exec(arrayOf("sh", "-c", "pkill -KILL -P $id")).waitFor(2, TimeUnit.SECONDS) }
            p.destroyForcibly()
        }
        reader.join(if (done) 3_000 else 1_000)
        // A background child can keep the output open: stop waiting for it.
        runCatching { p.inputStream.close() }
        val out = synchronized(text) { text.toString() } + if (cut) "\n[output cut]" else ""
        return if (!done) "124\n$out\n[timed out after ${timeoutMs}ms]" else "${p.exitValue()}\n$out"
    }

    private fun pid(p: Process): Int = runCatching {
        p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p)
    }.getOrDefault(-1)

    private companion object { const val MAX = 400_000 }

    override fun open(command: String): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val p = ProcessBuilder("sh", "-c", "$command 2>/dev/null").start()
        runCatching { p.outputStream.close() }
        thread(name = "phonemcp-open") {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    p.inputStream.use { it.copyTo(out, 64 * 1024) }
                }
            } catch (_: IOException) {
                // The reader closed its end: stop the command.
            } finally {
                p.destroy()
            }
        }
        return pipe[0]
    }

    override fun uid(): Int = android.os.Process.myUid()
}
