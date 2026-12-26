package com.glassmail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * Sender pictures: the person's Gravatar, or for companies their site icon. Each image is cached once
 * per source, so senders at the same company share one file.
 */
object Avatars {
    private val memory = LruCache<String, Bitmap>(100)
    private val limit = Semaphore(3)
    private val personal = setOf("gmail.com", "googlemail.com", "outlook.com", "hotmail.com", "live.com", "msn.com",
        "yahoo.com", "yahoo.co.in", "icloud.com", "me.com", "aol.com", "proton.me", "protonmail.com", "rediffmail.com", "zoho.com")

    fun cached(address: String): Bitmap? = memory.get(address.lowercase())

    suspend fun load(context: Context, address: String): Bitmap? {
        val email = address.trim().lowercase()
        if ('@' !in email) return null
        memory.get(email)?.let { return it }
        return limit.withPermit {
            withContext(Dispatchers.IO) {
                val domain = email.substringAfter('@')
                val site = site(domain)
                // sharpest source first
                val image = fetch(context, "https://www.gravatar.com/avatar/${sha256(email)}?s=256&d=404")
                    ?: if (domain in personal) null else fetch(context, "https://$site/apple-touch-icon.png")
                        ?: fetch(context, "https://www.google.com/s2/favicons?domain=$site&sz=256")?.takeIf { it.width >= 48 }
                        ?: fetch(context, "https://icons.duckduckgo.com/ip3/$site.ico")
                image?.also { memory.put(email, it) }
            }
        }
    }

    /** news.mail.asus.com -> asus.com, but keeps example.co.in */
    private fun site(domain: String): String {
        val p = domain.split('.')
        val keep = if (p.size > 2 && p.last().length == 2 && p[p.size - 2] in setOf("co", "com", "org", "net", "ac", "gov", "edu")) 3 else 2
        return p.takeLast(keep).joinToString(".")
    }

    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun fetch(context: Context, url: String): Bitmap? = runCatching {
        val file = File(File(context.cacheDir, "avatars").apply { mkdirs() }, sha256(url))
        // an empty file remembers "no picture" for a week
        val stale = file.exists() && file.length() == 0L && System.currentTimeMillis() - file.lastModified() > 7 * 86_400_000L
        if (!file.exists() || stale) {
            val c = URL(url).openConnection() as HttpsURLConnection
            c.connectTimeout = 6000; c.readTimeout = 6000
            val bytes = try {
                when (c.responseCode) {
                    200 -> c.inputStream.use { it.readNBytes(1_000_000) }
                    404 -> ByteArray(0)
                    else -> throw FileNotFoundException() // temporary problem: try again another time
                }
            } finally {
                c.disconnect()
            }
            file.writeBytes(bytes)
        }
        BitmapFactory.decodeFile(file.path)
    }.getOrNull()
}
