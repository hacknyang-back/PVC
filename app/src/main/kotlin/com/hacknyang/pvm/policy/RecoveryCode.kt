package com.hacknyang.pvm.policy

import com.hacknyang.pvm.crypto.RandomSource
import java.security.MessageDigest

/**
 * Emergency recovery code: 11 groups of 4 digits joined by hyphens. The first 40 digits are random
 * (about 132.9 bits); the last 4 are check digits and carry no entropy.
 *
 * The canonical string, hyphens included, is the KDBX password and the rk slot KDF input (ADR-007).
 */
object RecoveryCode {
    const val RANDOM_DIGITS = 40
    const val CHECK_DIGITS = 4
    const val GROUP_SIZE = 4
    const val GROUPS = (RANDOM_DIGITS + CHECK_DIGITS) / GROUP_SIZE

    sealed interface ParseResult {
        /** [canonical] is safe to hand to the KDF. */
        data class Valid(val canonical: String) : ParseResult

        /** Not 44 digits yet, or contains something that is not a digit. */
        data object Incomplete : ParseResult

        /**
         * 44 digits but the check digits do not match. A single check cannot say which group is
         * wrong, so the UI only says that something is wrong and shows [groups] for comparison.
         */
        data class CheckFailed(val groups: List<String>) : ParseResult
    }

    fun generate(rng: RandomSource = RandomSource.SYSTEM): String {
        val digits = StringBuilder(RANDOM_DIGITS)
        while (digits.length < RANDOM_DIGITS) {
            for (b in rng.bytes(64)) {
                val v = b.toInt() and 0xFF
                // Rejection sampling: 250 is the largest multiple of 10 below 256.
                if (v < 250 && digits.length < RANDOM_DIGITS) digits.append('0' + v % 10)
            }
        }
        return format(digits.toString() + checkDigits(digits.toString()))
    }

    /** Check digits: the first 8 bytes of SHA-256 over the 40 ASCII digits, as an unsigned number, mod 10000. */
    fun checkDigits(randomDigits: String): String {
        require(randomDigits.length == RANDOM_DIGITS && randomDigits.all { it in '0'..'9' })
        val hash = MessageDigest.getInstance("SHA-256").digest(randomDigits.toByteArray(Charsets.US_ASCII))
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (hash[i].toLong() and 0xFF)
        return java.lang.Long.remainderUnsigned(value, 10_000L).toString().padStart(CHECK_DIGITS, '0')
    }

    private fun format(digits: String): String = digits.chunked(GROUP_SIZE).joinToString("-")

    /**
     * Cleans up what a person typed: drops spaces and any kind of dash, converts full-width and
     * other Unicode decimal digits to ASCII. Used only inside this app; KeePassXC gets the card text as is.
     */
    fun digitsOf(input: String): String? {
        val out = StringBuilder()
        for (ch in input) {
            when {
                ch.isWhitespace() -> Unit
                Character.getType(ch) == Character.DASH_PUNCTUATION.toInt() || ch == '−' || ch == 'ー' -> Unit
                Character.isDigit(ch) -> out.append('0' + Character.digit(ch, 10))
                else -> return null
            }
        }
        return out.toString()
    }

    fun parse(input: String): ParseResult {
        val digits = digitsOf(input) ?: return ParseResult.Incomplete
        if (digits.length != RANDOM_DIGITS + CHECK_DIGITS) return ParseResult.Incomplete
        val expected = checkDigits(digits.substring(0, RANDOM_DIGITS))
        return if (expected == digits.substring(RANDOM_DIGITS)) {
            ParseResult.Valid(format(digits))
        } else {
            ParseResult.CheckFailed(digits.chunked(GROUP_SIZE))
        }
    }

    /** The bytes fed to Argon2id for the rk slot and used as the KDBX password. */
    fun toKdfInput(canonical: String): ByteArray = canonical.toByteArray(Charsets.US_ASCII)
}
