package com.hacknyang.pvm.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Site icons, off until the owner turns them on. Each icon comes straight from the site itself
 * (https://site/favicon.ico), never from a third party, so no one learns the whole list of sites;
 * a site only sees that its icon was fetched. Only the domain is used, never an id or password.
 * Icons are kept on the phone under hashed names and deleted when the option is turned off.
 */
object SiteIcons {
    private const val MAX_BYTES = 200 * 1024
    private const val RETRY_MS = 7L * 24 * 3600 * 1000
    private val loader = Executors.newFixedThreadPool(2)
    private val asked = HashSet<String>()

    val icons = mutableStateMapOf<String, ImageBitmap>()
    val enabled = mutableStateOf(false)
    private lateinit var dir: File
    private lateinit var flag: File

    fun init(context: Context) {
        if (::dir.isInitialized) return
        dir = File(context.noBackupFilesDir, "site-icons")
        flag = File(context.noBackupFilesDir, "site-icons-on")
        enabled.value = flag.exists()
    }

    fun setEnabled(on: Boolean) {
        enabled.value = on
        if (on) {
            flag.writeText("1")
        } else {
            flag.delete()
            synchronized(asked) { asked.clear() }
            icons.clear()
            loader.execute { dir.deleteRecursively() }
        }
    }

    private fun nameFor(domain: String) =
        MessageDigest.getInstance("SHA-256").digest(domain.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    /** Starts loading the icon of [domain] once; it appears in [icons] when ready. */
    fun request(domain: String?) {
        if (domain.isNullOrBlank() || !enabled.value || !::dir.isInitialized) return
        val d = domain.lowercase()
        if (!d.matches(Regex("[a-z0-9.-]+\\.[a-z]{2,}"))) return
        synchronized(asked) { if (!asked.add(d)) return }
        loader.execute {
            val file = File(dir, nameFor(d))
            val bytes = when {
                file.exists() && (file.length() > 0 || System.currentTimeMillis() - file.lastModified() < RETRY_MS) -> file.readBytes()
                !enabled.value -> null
                else -> (fetch("https://$d/favicon.ico") ?: fetch("https://$d/apple-touch-icon.png") ?: fetch("https://www.$d/favicon.ico"))
                    .also { dir.mkdirs(); file.writeBytes(it ?: ByteArray(0)) }
            }
            val bitmap = bytes?.takeIf { it.isNotEmpty() }?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
            if (bitmap != null && enabled.value) android.os.Handler(android.os.Looper.getMainLooper()).post { icons[d] = bitmap.asImageBitmap() }
        }
    }

    /** One GET with no cookies or identity; https only, also after redirects. */
    private fun fetch(url: String): ByteArray? = try {
        var target = URL(url)
        var result: ByteArray? = null
        for (hop in 0 until 3) {
            val c = target.openConnection() as HttpsURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 8_000
            c.readTimeout = 8_000
            c.useCaches = false
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) icon")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val next = URL(target, c.getHeaderField("Location") ?: break)
                    if (next.protocol != "https") break
                    target = next
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK) break
                val type = c.contentType.orEmpty()
                if (type.isNotEmpty() && !type.startsWith("image/") && !type.contains("octet-stream")) break
                result = c.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    while (out.size() <= MAX_BYTES) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        out.write(chunk, 0, n)
                    }
                    out.toByteArray().takeIf { it.size in 1..MAX_BYTES }
                }
                break
            } finally {
                c.disconnect()
            }
        }
        result
    } catch (e: Exception) {
        null
    }
}