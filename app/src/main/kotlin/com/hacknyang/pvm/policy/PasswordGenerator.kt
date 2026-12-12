package com.hacknyang.pvm.policy

import com.hacknyang.pvm.crypto.RandomSource

/**
 * "Make a safe password" (spec 2.8). Characters are drawn from a system CSPRNG with rejection
 * sampling, so every character of the set is equally likely.
 */
object PasswordGenerator {
    enum class Style(val defaultLength: Int, val minLength: Int, val maxLength: Int) {
        /** Upper and lower case, digits and symbols. At least one of each. */
        STRONG(16, 12, 40),

        /** Lower case and digits without look-alikes (l, 1, o, 0), for typing on another device. */
        EASY(14, 10, 40),

        /** Digits only, for door locks and the like. Weak by nature: the screen says so. */
        DIGITS(6, 4, 12),
    }

    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijkmnpqrstuvwxyz"
    private const val DIGIT = "23456789"
    private const val SYMBOL = "!@#$%^&*-_=+?"
    private const val ALL_DIGITS = "0123456789"

    private fun sets(style: Style): List<String> = when (style) {
        Style.STRONG -> listOf(UPPER, LOWER, DIGIT, SYMBOL)
        Style.EASY -> listOf(LOWER, DIGIT)
        Style.DIGITS -> listOf(ALL_DIGITS)
    }

    fun generate(style: Style, length: Int = style.defaultLength, rng: RandomSource = RandomSource.SYSTEM): String {
        require(length in style.minLength..style.maxLength)
        val sets = sets(style)
        val alphabet = sets.joinToString("")
        // Draw whole passwords until one has every required kind; with these lengths that is quick.
        while (true) {
            val chars = CharArray(length) { alphabet[uniform(alphabet.length, rng)] }
            if (sets.all { set -> chars.any { it in set } }) return String(chars)
        }
    }

    /** Bits of randomness of a password made with these settings (before the "every kind" rule). */
    fun bits(style: Style, length: Int): Double = length * Math.log(sets(style).sumOf { it.length }.toDouble()) / Math.log(2.0)

    /** A uniform number in [0, bound) from one random byte at a time, rejecting the uneven tail. */
    private fun uniform(bound: Int, rng: RandomSource): Int {
        require(bound in 1..256)
        val limit = 256 - 256 % bound
        while (true) {
            val v = rng.bytes(1)[0].toInt() and 0xFF
            if (v < limit) return v % bound
        }
    }
}
