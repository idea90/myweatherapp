package dev.phonemcp.link

import android.content.Context
import android.content.pm.PackageManager
import java.security.MessageDigest

/** The app's single [LinkBook], and what Android knows about the apps in it. */
object Links {
    @Volatile private var instance: LinkBook? = null

    fun book(context: Context): LinkBook = instance ?: synchronized(this) {
        instance ?: LinkBook(PrefsStorage(context.applicationContext)).also { instance = it }
    }

    private class PrefsStorage(context: Context) : LinkStorage {
        private val p = context.getSharedPreferences("phone_mcp_links", Context.MODE_PRIVATE)
        override fun load(): String? = p.getString("apps", null)
        override fun save(state: String) { p.edit().putString("apps", state).apply() }
    }

    /** SHA-256 of the certificate (or certificates) [pkg] is signed with now, or null if it isn't installed. */
    fun certificate(context: Context, pkg: String): String? {
        val info = try {
            context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } ?: return null
        // The history lists the certificates before a key change too, oldest first.
        val certs = if (info.hasMultipleSigners()) info.apkContentsSigners.toList() else listOfNotNull(info.signingCertificateHistory?.lastOrNull())
        if (certs.isEmpty()) return null
        return certs.map { c -> MessageDigest.getInstance("SHA-256").digest(c.toByteArray()).joinToString("") { "%02x".format(it) } }.sorted().joinToString("+")
    }

    /** The connected app that runs as [uid], or null. */
    fun appOf(context: Context, uid: Int): LinkedApp? = book(context).find(
        context.packageManager.getPackagesForUid(uid).orEmpty().mapNotNull { pkg -> certificate(context, pkg)?.let { pkg to it } },
    )
}
