package dev.phonemcp.device

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/** How Phone MCP gets the privileges it needs. */
enum class Backend(val label: String) {
    ROOT("Root"),
    SHIZUKU("Shizuku"),
}

/** What the user picked in the app. */
enum class BackendChoice { AUTO, ROOT, SHIZUKU }

/**
 * Every privileged command goes through here, to whichever backend the server started with: one
 * long-lived `su` shell ([RootShell]) or a Shizuku user service ([ShizukuShell]). Commands are the
 * same for both; Shizuku started with adb runs them as the shell user (uid 2000), which can do
 * everything Phone MCP needs except the Tailscale helper.
 */
object Shell {
    @Volatile var backend: Backend = Backend.ROOT

    private var cacheDir: File? = null
    private var appUid: Int = -1

    fun init(context: Context) {
        cacheDir = context.cacheDir
        appUid = android.os.Process.myUid()
    }

    /** Text for the user and for Claude: "Root", "Shizuku (shell)" or "Shizuku (root)". */
    fun describe(): String = when (backend) {
        Backend.ROOT -> "Root"
        Backend.SHIZUKU -> if (ShizukuShell.uid() == 0) "Shizuku (root)" else "Shizuku (shell)"
    }

    suspend fun exec(command: String, timeoutMs: Long = 15_000): ShellResult = when (backend) {
        Backend.ROOT -> RootShell.exec(command, timeoutMs)
        Backend.SHIZUKU -> ShizukuShell.exec(command, timeoutMs)
    }

    fun quote(s: String) = RootShell.quote(s)

    /**
     * Runs [command] and returns its standard output as bytes (stderr is dropped), for binary output
     * like `screencap -p` or a file's content. Empty when the command printed nothing or failed.
     */
    suspend fun readBytes(command: String, timeoutMs: Long = 20_000, maxBytes: Int = 32 * 1024 * 1024): ByteArray =
        withContext(Dispatchers.IO) {
            when (backend) {
                Backend.ROOT -> {
                    // The root shell reads text lines, so binary output goes through a file the app can read.
                    val dir = cacheDir ?: throw IllegalStateException("Shell not initialised")
                    val f = File(dir, "out-${System.nanoTime()}.bin")
                    val q = quote(f.absolutePath)
                    try {
                        RootShell.exec("${RootShell.wrap(command, timeoutMs)} >$q 2>/dev/null; chown $appUid:$appUid $q; chmod 600 $q", timeoutMs + 2_000)
                        if (!f.exists()) ByteArray(0) else f.inputStream().use { readAtMost(it, maxBytes) }
                    } finally {
                        f.delete()
                    }
                }
                Backend.SHIZUKU -> {
                    // A stuck command would block this read for good: close the stream when time is up.
                    val input = ShizukuShell.open(command)
                    val dog = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                        kotlinx.coroutines.delay(timeoutMs); runCatching { input.close() }
                    }
                    try { input.use { runCatching { readAtMost(it, maxBytes) }.getOrDefault(ByteArray(0)) } } finally { dog.cancel() }
                }
            }
        }

    private fun readAtMost(input: InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Starts a command that keeps running (like `getevent`) and returns its standard output.
     * Close the stream to stop it; [stopCommand] is also run then, in case the process outlives its pipe.
     */
    fun stream(command: String): InputStream = when (backend) {
        Backend.ROOT -> {
            val p = ProcessBuilder("su", "-c", "$command 2>/dev/null").start()
            runCatching { p.outputStream.close() }
            object : java.io.FilterInputStream(p.inputStream) {
                override fun close() {
                    runCatching { super.close() }
                    p.destroy()
                }
            }
        }
        Backend.SHIZUKU -> ShizukuShell.open(command)
    }
}
