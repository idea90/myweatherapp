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
        var text = ""
        val reader = thread(name = "phonemcp-exec") {
            text = runCatching { p.inputStream.bufferedReader(Charsets.UTF_8).readText() }.getOrDefault("")
        }
        val done = p.waitFor(timeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
        if (!done) {
            p.destroyForcibly()
            reader.join(1_000)
            return "124\n$text\n[timed out after ${timeoutMs}ms]"
        }
        reader.join(5_000)
        return "${p.exitValue()}\n$text"
    }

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
