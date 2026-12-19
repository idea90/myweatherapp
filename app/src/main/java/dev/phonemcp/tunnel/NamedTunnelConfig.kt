package dev.phonemcp.tunnel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Base64

/**
 * A Cloudflare named tunnel on the user's own domain: a fixed https://<hostname> URL. The tunnel is made
 * in the Cloudflare dashboard (Zero Trust, Networks, Tunnels) with a public hostname whose service is
 * http://127.0.0.1:<port>; the app runs it with the token the dashboard shows. Pure Kotlin, unit tested.
 */
data class NamedTunnelConfig(val token: String, val hostname: String, val port: Int) {
    companion object {
        const val DEFAULT_PORT = 8765

        /** "https://phone.example.com/mcp" or "Phone.Example.com" -> "phone.example.com". Empty when not a hostname. */
        fun cleanHostname(input: String): String {
            val h = input.trim().removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore(':').lowercase()
            val label = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"
            return if (Regex("^$label(\\.$label)+$").matches(h)) h else ""
        }

        /**
         * The tunnel id inside a dashboard token (base64 JSON with "a", "t" and "s"), or null when it isn't
         * one. People often paste the whole install command, so a token inside it is found too.
         */
        fun tunnelId(token: String): String? = runCatching {
            val raw = extractToken(token) ?: return null
            val decoded = String(Base64.getDecoder().decode(raw.padEnd((raw.length + 3) / 4 * 4, '=')))
            val o = Json.parseToJsonElement(decoded) as JsonObject
            val t = (o["t"] as? JsonPrimitive)?.contentOrNull
            if (t.isNullOrBlank() || (o["s"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) null else t
        }.getOrNull()

        /** The token alone, from a token or a pasted `cloudflared service install <token>` command. */
        fun extractToken(input: String): String? =
            input.trim().split(Regex("\\s+")).lastOrNull { it.length >= 40 && Regex("^[A-Za-z0-9+/=_-]+$").matches(it) }

        fun validPort(p: Int) = p in 1024..65535
    }
}
