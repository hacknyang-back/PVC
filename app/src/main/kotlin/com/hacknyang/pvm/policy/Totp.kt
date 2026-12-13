package com.hacknyang.pvm.policy

import java.net.URLDecoder
import java.net.URLEncoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Two-step sign-in codes (TOTP, RFC 6238) computed on the phone with no network. The key is kept
 * as an otpauth:// URI, the form KeePassXC stores in its "otp" field, so a backup keeps working
 * there. Only HOTP over time is supported; Steam and other variants are rejected, not guessed.
 */
class Totp private constructor(
    val secret: ByteArray,
    val algorithm: String,
    val digits: Int,
    val period: Int,
    val issuer: String,
    val account: String,
) {
    /** The code for [epochSeconds], zero padded to [digits]. */
    fun code(epochSeconds: Long): String {
        val counter = epochSeconds / period
        val mac = Mac.getInstance("Hmac$algorithm")
        mac.init(SecretKeySpec(secret, "Hmac$algorithm"))
        val hash = mac.doFinal(ByteArray(8) { i -> (counter ushr (56 - 8 * i)).toByte() })
        val offset = hash.last().toInt() and 0x0f
        val binary = ((hash[offset].toInt() and 0x7f) shl 24) or
            ((hash[offset + 1].toInt() and 0xff) shl 16) or
            ((hash[offset + 2].toInt() and 0xff) shl 8) or
            (hash[offset + 3].toInt() and 0xff)
        val mod = POW10[digits]
        return (binary % mod).toString().padStart(digits, '0')
    }

    /** Seconds until the code changes. */
    fun secondsLeft(epochSeconds: Long): Int = (period - (epochSeconds % period)).toInt()

    /** The URI stored in the vault and in a backup. */
    fun toUri(): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val label = if (issuer.isNotEmpty() && account.isNotEmpty()) "${enc(issuer)}:${enc(account)}" else enc(account.ifEmpty { issuer })
        val params = buildList {
            add("secret=${base32(secret)}")
            if (issuer.isNotEmpty()) add("issuer=${enc(issuer)}")
            if (algorithm != "SHA1") add("algorithm=$algorithm")
            if (digits != 6) add("digits=$digits")
            if (period != 30) add("period=$period")
        }
        return "otpauth://totp/$label?${params.joinToString("&")}"
    }

    class InvalidKey(message: String) : Exception(message)

    companion object {
        private val POW10 = intArrayOf(1, 10, 100, 1000, 10000, 100000, 1000000, 10000000, 100000000)
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

        /**
         * Reads what a person pasted or typed: an otpauth://totp URI, or the bare setup key a site
         * shows (letters A-Z and digits 2-7, spaces and dashes allowed).
         */
        @Throws(InvalidKey::class)
        fun parse(input: String, issuer: String = "", account: String = ""): Totp {
            val text = input.trim()
            if (!text.startsWith("otpauth://", ignoreCase = true)) {
                return Totp(decodeBase32(text), "SHA1", 6, 30, issuer, account)
            }
            val rest = text.substring("otpauth://".length)
            if (!rest.startsWith("totp/", ignoreCase = true)) throw InvalidKey("only time based codes are supported")
            val path = rest.substring(5).substringBefore('?')
            val query = rest.substringAfter('?', "")
            val params = query.split('&').filter { it.contains('=') }.associate {
                it.substringBefore('=').lowercase() to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            val label = URLDecoder.decode(path, "UTF-8")
            val labelIssuer = label.substringBefore(':', "")
            val labelAccount = if (label.contains(':')) label.substringAfter(':').trim() else label
            val algorithm = (params["algorithm"] ?: "SHA1").uppercase()
            if (algorithm !in setOf("SHA1", "SHA256", "SHA512")) throw InvalidKey("unsupported algorithm")
            val digits = params["digits"]?.toIntOrNull() ?: 6
            if (digits !in 6..8) throw InvalidKey("unsupported digits")
            val period = params["period"]?.toIntOrNull() ?: 30
            if (period !in 10..300) throw InvalidKey("unsupported period")
            if (params.containsKey("encoder")) throw InvalidKey("unsupported encoder")
            val secret = decodeBase32(params["secret"] ?: throw InvalidKey("no secret"))
            return Totp(secret, algorithm, digits, period, params["issuer"] ?: labelIssuer, labelAccount)
        }

        /** True when [input] can be read by [parse]. */
        fun isValid(input: String): Boolean = runCatching { parse(input) }.isSuccess

        @Throws(InvalidKey::class)
        fun decodeBase32(text: String): ByteArray {
            val clean = text.uppercase().filter { it != ' ' && it != '-' && it != '=' }
            if (clean.length < 16) throw InvalidKey("key too short")
            var buffer = 0L
            var bits = 0
            val out = java.io.ByteArrayOutputStream()
            for (c in clean) {
                val v = ALPHABET.indexOf(c)
                if (v < 0) throw InvalidKey("not base32")
                buffer = (buffer shl 5) or v.toLong()
                bits += 5
                if (bits >= 8) {
                    out.write(((buffer shr (bits - 8)) and 0xff).toInt())
                    bits -= 8
                }
            }
            return out.toByteArray()
        }

        fun base32(bytes: ByteArray): String {
            val sb = StringBuilder()
            var buffer = 0
            var bits = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xff)
                bits += 8
                while (bits >= 5) {
                    sb.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                    bits -= 5
                }
            }
            if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 31])
            return sb.toString()
        }
    }
}
