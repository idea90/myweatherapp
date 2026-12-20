package dev.phonemcp.device

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        lastCheck = ok
        return ok
    }

    /**
     * Each command runs in its own child shell, so nothing it does (exit, exec, cd, set -e, an unclosed
     * quote) can break the shared root shell for the calls after it. `timeout` stops a command that runs
     * too long; if even that fails, a watchdog kills the shell so the read can't block every later call.
     */
    suspend fun exec(command: String, timeoutMs: Long = 15_000): ShellResult = lock.withLock {
        withContext(Dispatchers.IO) {
            ensureStarted()
            val marker = "__PHONEMCP_${UUID.randomUUID().toString().replace("-", "")}__"
            val p = process!!
            val w = writer!!
            val r = reader!!
            w.write(wrap(command, timeoutMs) + " </dev/null 2>&1; echo \"$marker \$?\"\n")
            w.flush()
            val out = StringBuilder()
            var timedOut = false
            try {
                coroutineScope {
                    val dog = launch {
                        delay(timeoutMs + 3_000)
                        timedOut = true
                        runCatching { p.destroy() }
                        runCatching { r.close() }
                    }
                    try { ShellResult(readUntil(r, marker, out), out.toString().trimEnd()) } finally { dog.cancel() }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // The shell died or was killed: start a fresh one next time.
                destroyLocked()
                if (timedOut) ShellResult(124, out.toString() + "\n[timed out after ${timeoutMs}ms]")
                else throw IllegalStateException("root shell exited")
            }
        }
    }

    /** The command in a child shell, under `timeout` where the phone has it (exit code 124 or 137 on timeout). */
    internal fun wrap(command: String, timeoutMs: Long): String {
        val secs = ((timeoutMs + 999) / 1000).coerceAtLeast(1)
        val q = quote(command)
        return "if command -v timeout >/dev/null 2>&1; then timeout $secs sh -c $q; else sh -c $q; fi"
    }

    private fun readUntil(r: BufferedReader, marker: String, out: StringBuilder): Int {
        while (true) {
            val line = r.readLine() ?: throw IllegalStateException("root shell exited")
            // A command whose output does not end in a newline puts the marker on the same line.
            val idx = line.indexOf(marker)
            if (idx >= 0) {
                out.append(line, 0, idx)
                return line.substring(idx + marker.length).trim().toIntOrNull() ?: -1
            }
            // Keep at most 4 MB: a runaway command can't fill memory.
            if (out.length < 4_000_000) out.append(line).append('\n')
        }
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
