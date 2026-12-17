package dev.phonemcp.device

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

data class ShellResult(val exitCode: Int, val output: String) {
    val ok get() = exitCode == 0
}

/**
 * One long-lived `su` process, so the root manager (Magisk, KernelSU, APatch) is asked once
 * instead of on every command. Commands run one at a time; stderr is merged into stdout.
 *
 * This is the "root" backend of the full design. libsu would do the same job but is only
 * published on JitPack, which this build environment cannot reach.
 */
object RootShell {
    private val lock = Mutex()
    private var process: Process? = null
    private var writer: OutputStreamWriter? = null
    private var reader: BufferedReader? = null

    @Volatile var lastCheck: Boolean? = null
        private set

    /** Starts the shell if needed and checks we really are uid 0. Triggers the root prompt the first time. */
    suspend fun isAvailable(): Boolean {
        val ok = try {
            exec("id -u", timeoutMs = 20_000).output.trim() == "0"
        } catch (e: Exception) {
            false
        }
        lastCheck = ok
        return ok
    }

    suspend fun exec(command: String, timeoutMs: Long = 15_000): ShellResult = lock.withLock {
        withContext(Dispatchers.IO) {
            ensureStarted()
            val marker = "__PHONEMCP_${UUID.randomUUID().toString().replace("-", "")}__"
            val w = writer!!
            val r = reader!!
            w.write("{ $command\n} </dev/null 2>&1; echo \"$marker \$?\"\n")
            w.flush()
            val out = StringBuilder()
            val code = withTimeoutOrNull(timeoutMs) {
                runInterruptibleRead(r, marker, out)
            }
            if (code == null) {
                // Command hung: kill the shell so the next call starts clean.
                destroyLocked()
                ShellResult(124, out.toString() + "\n[timed out after ${timeoutMs}ms]")
            } else {
                ShellResult(code, out.toString().trimEnd())
            }
        }
    }

    private suspend fun runInterruptibleRead(r: BufferedReader, marker: String, out: StringBuilder): Int =
        kotlinx.coroutines.runInterruptible {
            var code: Int? = null
            while (code == null) {
                val line = r.readLine() ?: throw IllegalStateException("root shell exited")
                // A command whose output does not end in a newline puts the marker on the same line.
                val idx = line.indexOf(marker)
                if (idx >= 0) {
                    out.append(line, 0, idx)
                    code = line.substring(idx + marker.length).trim().toIntOrNull() ?: -1
                } else {
                    out.append(line).append('\n')
                }
            }
            code
        }

    private fun ensureStarted() {
        val p = process
        if (p != null && p.isAlive) return
        val np = ProcessBuilder("su").redirectErrorStream(true).start()
        process = np
        writer = OutputStreamWriter(np.outputStream, Charsets.UTF_8)
        reader = BufferedReader(InputStreamReader(np.inputStream, Charsets.UTF_8))
    }

    private fun destroyLocked() {
        try { process?.destroy() } catch (_: Exception) {}
        process = null; writer = null; reader = null
    }

    suspend fun close() = lock.withLock { destroyLocked() }

    /** Quotes a string for the shell: wraps it in single quotes. */
    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
