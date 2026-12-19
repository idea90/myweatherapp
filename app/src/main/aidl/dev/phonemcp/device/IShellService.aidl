package dev.phonemcp.device;

// Runs shell commands for Phone MCP inside a Shizuku user service (uid 2000 when Shizuku was
// started with adb, uid 0 when it was started with root). See ShellService and ShizukuShell.
interface IShellService {
    // Called by Shizuku when the service should go away (transaction code fixed by Shizuku).
    void destroy() = 16777114;

    // Runs `sh -c command` with stderr merged into stdout. Returns "<exit code>\n<output>".
    String exec(String command, long timeoutMs) = 1;

    // Runs `sh -c command`; its stdout comes through the returned pipe (stderr is dropped).
    // Closing the pipe stops the command.
    ParcelFileDescriptor open(String command) = 2;

    int uid() = 3;
}
