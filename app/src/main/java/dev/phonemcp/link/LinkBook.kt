package dev.phonemcp.link

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** An app the user let control the phone. [cert] is the SHA-256 of its signing certificate: a look-alike with the same name has another. */
data class LinkedApp(val pkg: String, val cert: String, val name: String)

/** Where the list of connected apps is kept: one JSON string. */
interface LinkStorage {
    fun load(): String?
    fun save(state: String)
}

/**
 * The apps the user connected, and the pass each one gets while the server runs. A pass is random, is never
 * saved, and dies with the server, so an app that later opens the same port can't have collected a useful one.
 */
class LinkBook(private val storage: LinkStorage, private val random: SecureRandom = SecureRandom()) {
    private val lock = Any()
    private var apps: List<LinkedApp> = read()
    /** SHA-256 of a pass to the package it was given to. */
    private val passes = HashMap<String, String>()
    private var port: Int? = null

    fun all(): List<LinkedApp> = synchronized(lock) { apps }
    fun packages(): Set<String> = synchronized(lock) { apps.mapTo(HashSet()) { it.pkg } }

    /** The connected app among [candidates] (package to certificate), or null. */
    fun find(candidates: List<Pair<String, String>>): LinkedApp? =
        synchronized(lock) { apps.firstOrNull { (it.pkg to it.cert) in candidates } }

    fun add(app: LinkedApp) = synchronized(lock) {
        forget(app.pkg)
        apps = apps + app
        write()
    }

    fun remove(pkg: String) = synchronized(lock) {
        forget(pkg)
        write()
    }

    private fun forget(pkg: String) {
        apps = apps.filter { it.pkg != pkg }
        passes.values.removeAll { it == pkg }
    }

    /** The server is up on [port]. */
    fun open(port: Int) = synchronized(lock) { passes.clear(); this.port = port }
    fun close() = synchronized(lock) { passes.clear(); port = null }
    val isOpen: Boolean get() = synchronized(lock) { port != null }

    /** Address and a new pass for [app], or null while the server is off. The app's earlier pass stops working. */
    fun issue(app: LinkedApp): Pair<String, String>? = synchronized(lock) {
        val p = port ?: return null
        if (app !in apps) return null
        val pass = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        passes.values.removeAll { it == app.pkg }
        passes[hash(pass)] = app.pkg
        "http://127.0.0.1:$p$PATH" to pass
    }

    /** The app an Authorization header belongs to, or null. */
    fun appFor(authorization: String?): LinkedApp? {
        val v = authorization?.trim() ?: return null
        if (!v.startsWith("Bearer ", ignoreCase = true)) return null
        return synchronized(lock) {
            val pkg = passes[hash(v.substring(7).trim())] ?: return null
            apps.firstOrNull { it.pkg == pkg }
        }
    }

    private fun write() = storage.save(buildJsonArray {
        apps.forEach { a -> add(buildJsonObject { put("pkg", a.pkg); put("cert", a.cert); put("name", a.name) }) }
    }.toString())

    private fun read(): List<LinkedApp> {
        val list = runCatching { Json.parseToJsonElement(storage.load() ?: return emptyList()) as JsonArray }.getOrNull() ?: return emptyList()
        return list.mapNotNull { e ->
            fun s(k: String) = ((e as? JsonObject)?.get(k) as? JsonPrimitive)?.contentOrNull
            LinkedApp(s("pkg") ?: return@mapNotNull null, s("cert") ?: return@mapNotNull null, s("name") ?: return@mapNotNull null)
        }
    }

    companion object {
        const val PATH = "/local"

        private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        /**
         * Only requests made on this phone may use [PATH]. A tunnel ends on the same port, but it passes on the
         * public host name.
         */
        fun isLocalHost(host: String?): Boolean = host != null && Regex("""^127\.0\.0\.1(:\d{1,5})?$""").matches(host)
    }
}
