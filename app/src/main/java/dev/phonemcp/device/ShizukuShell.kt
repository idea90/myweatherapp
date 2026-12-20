package dev.phonemcp.device

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import dev.phonemcp.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.InputStream

/**
 * The Shizuku backend: commands run in [ShellService], which Shizuku starts with shell (adb) or root
 * identity. Works on phones without root, once the user has started Shizuku and allowed Phone MCP in it.
 */
object ShizukuShell {
    private const val REQUEST_CODE = 7301

    @Volatile private var service: IShellService? = null
    @Volatile private var connection: ServiceConnection? = null
    @Volatile private var args: Shizuku.UserServiceArgs? = null

    /** Shizuku is installed and its server is running. */
    fun running(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = running() && runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Asks the user in Shizuku's own dialog. Returns true once allowed. */
    suspend fun requestPermission(timeoutMs: Long = 60_000): Boolean {
        if (hasPermission()) return true
        if (!running()) return false
        val result = CompletableDeferred<Boolean>()
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != REQUEST_CODE) return
                Shizuku.removeRequestPermissionResultListener(this)
                result.complete(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        Shizuku.addRequestPermissionResultListener(listener)
        return try {
            Shizuku.requestPermission(REQUEST_CODE)
            withTimeoutOrNull(timeoutMs) { result.await() } ?: false
        } finally {
            Shizuku.removeRequestPermissionResultListener(listener)
        }
    }

    /** Starts (or reuses) the user service. */
    suspend fun connect(context: Context, timeoutMs: Long = 15_000): Boolean {
        service?.let { if (it.asBinder().pingBinder()) return true }
        if (!hasPermission()) return false
        val ready = CompletableDeferred<Boolean>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) {
                    service = IShellService.Stub.asInterface(binder)
                    ready.complete(true)
                } else ready.complete(false)
            }
            override fun onServiceDisconnected(name: ComponentName?) { service = null }
        }
        val a = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("shell")
            .tag("PhoneMcpShell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
        args = a; connection = conn
        withContext(Dispatchers.Main) { Shizuku.bindUserService(a, conn) }
        return withTimeoutOrNull(timeoutMs) { ready.await() } ?: false
    }

    fun disconnect() {
        val a = args; val c = connection
        if (a != null && c != null) runCatching { Shizuku.unbindUserService(a, c, true) }
        service = null; connection = null; args = null
    }

    private fun requireService(): IShellService =
        service ?: throw IllegalStateException("Shizuku isn't connected. Make sure Shizuku is running, then restart Phone MCP's server.")

    /** Identity the commands run with: 0 (root) or 2000 (shell). */
    fun uid(): Int? = runCatching { service?.uid() }.getOrNull()

    suspend fun exec(command: String, timeoutMs: Long): ShellResult = withContext(Dispatchers.IO) {
        try {
            val raw = requireService().exec(command, timeoutMs)
            val code = raw.substringBefore('\n').trim().toIntOrNull() ?: -1
            ShellResult(code, raw.substringAfter('\n', "").trimEnd())
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: android.os.DeadObjectException) {
            service = null
            ShellResult(125, "Shizuku connection failed: ${e.message}")
        } catch (e: Exception) {
            // Too much output for one reply, or another one-off failure: the service itself is still there.
            ShellResult(125, "The command failed through Shizuku: ${e.message}")
        }
    }

    /** Starts [command]; read its stdout from the stream and close it to stop the command. */
    fun open(command: String): InputStream =
        ParcelFileDescriptor.AutoCloseInputStream(requireService().open(command))
}
