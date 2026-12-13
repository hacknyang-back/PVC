package com.hacknyang.pvm.policy

import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * Asks Have I Been Pwned's "Pwned Passwords" list whether a password appeared in a known leak,
 * without ever sending the password: only the first 5 of the 40 letters of its SHA-1 fingerprint
 * leave the phone, the answer holds hundreds of fingerprints starting the same way (padded with
 * fake ones), and the comparison is made on the phone. Runs only when the owner taps the button.
 */
object BreachCheck {
    private const val RANGE_URL = "https://api.pwnedpasswords.com/range/"
    private const val MAX_BODY = 2 * 1024 * 1024

    fun sha1Hex(password: String): String =
        MessageDigest.getInstance("SHA-1").digest(password.toByteArray(Charsets.UTF_8)).joinToString("") { "%02X".format(it) }

    /** How often [hash] appears in one range answer ("SUFFIX:COUNT" lines). Padding lines count 0. */
    fun countIn(rangeBody: String, hash: String): Int {
        val suffix = hash.uppercase().drop(5)
        for (line in rangeBody.lineSequence()) {
            val i = line.indexOf(':')
            if (i == 35 && line.regionMatches(0, suffix, 0, 35, ignoreCase = true)) return line.substring(i + 1).trim().toIntOrNull() ?: 0
        }
        return 0
    }

    /** One request per 5-letter prefix. [fetch] is replaceable for tests. */
    fun check(hashes: Map<String, String>, fetch: (String) -> String = ::fetchRange): Map<String, Int> {
        val answers = hashes.values.map { it.take(5) }.toSet().associateWith(fetch)
        return hashes.mapValues { (_, hash) -> countIn(answers.getValue(hash.take(5)), hash) }
    }

    fun fetchRange(prefix: String): String {
        require(prefix.length == 5 && prefix.all { it in '0'..'9' || it in 'A'..'F' })
        val connection = URL(RANGE_URL + prefix).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.useCaches = false
            connection.setRequestProperty("Add-Padding", "true")
            connection.setRequestProperty("User-Agent", "Geumgonyang-password-check")
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val bytes = connection.inputStream.use { it.readNBytesCompat(MAX_BODY) }
            return String(bytes, Charsets.US_ASCII)
        } finally {
            connection.disconnect()
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = read(chunk, 0, minOf(chunk.size, limit - out.size()))
            if (n < 0) break
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }
}
