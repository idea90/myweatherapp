package dev.phonemcp.mcp

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

object Secrets {
    /** 32 random bytes, URL-safe base64 without padding: 43 characters, 256 bits. */
    fun newSecret(random: SecureRandom = SecureRandom()): String {
        val b = ByteArray(32)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    /** Endpoint path for a secret. Only this exact path is served; everything else is a bare 404. */
    fun endpointPath(secret: String) = "/mcp/$secret"

    /** Constant-time check that a request path is the endpoint path (ignores a trailing slash and query). */
    fun pathMatches(requestPath: String, secret: String): Boolean {
        if (secret.length < 32) return false
        val path = requestPath.substringBefore('?').removeSuffix("/")
        return MessageDigest.isEqual(path.toByteArray(), endpointPath(secret).toByteArray())
    }
}

/**
 * Apps Claude may not see or touch. Checked on the server, before every tool that reads or acts on
 * the screen, against the app in the foreground at that moment.
 *
 * Limitation for now: a fixed list of package names. Banking apps differ by country and bank, so they
 * are not listed; the full design has an editable per-app allowlist instead.
 */
class AppGuard(private val blocked: Set<String>, private val connected: () -> Set<String> = { emptySet() }) {
    fun reasonBlocked(pkg: String?): String? = when {
        pkg == null -> null
        pkg in blocked -> "The app in front ($pkg) is on Phone MCP's block list, so it can't be seen or controlled. Ask the user to switch apps."
        // The AI's own chat app: it could answer the questions meant for the user, or read their API keys.
        pkg in connected() -> "The app in front ($pkg) is an AI app connected to Phone MCP, which is off limits. Use open_app to go to another app."
        else -> null
    }

    companion object {
        fun default(ownPackage: String, connected: () -> Set<String> = { emptySet() }) = AppGuard(setOf(
            ownPackage,
            // Root and privilege managers
            "com.topjohnwu.magisk", "io.github.huskydg.magisk", "me.weishu.kernelsu", "com.rifsxd.ksunext",
            "me.bmax.apatch", "moe.shizuku.privileged.api",
            // Password managers
            "com.x8bit.bitwarden", "com.bitwarden.authenticator", "com.kunzisoft.keepass.free", "com.kunzisoft.keepass.libre",
            "com.agilebits.onepassword", "com.lastpass.lpandroid", "com.dashlane", "proton.android.pass", "org.keepassdroid",
            "keepass2android.keepass2android", "keepass2android.keepass2android_nonet",
            // Authenticators
            "com.beemdevelopment.aegis", "org.fedorahosted.freeotp", "org.liberty.android.freeotpplus",
            "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy", "com.twofasapp",
            // System settings (would let Claude change permissions)
            "com.android.settings",
        ), connected)
    }
}
