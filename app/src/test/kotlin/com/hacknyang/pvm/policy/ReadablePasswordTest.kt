package com.hacknyang.pvm.policy

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadablePasswordTest {
    @Test
    fun readableHasWordsOfThreeSyllablesAndADigit() {
        repeat(200) {
            val p = PasswordGenerator.generate(PasswordGenerator.Style.READABLE, 4)
            assertTrue(Regex("^[A-Z][a-z]{5}(-[a-z]{6}){3}[0-9]$").matches(p), p)
        }
        assertTrue(Regex("^[A-Z][a-z]{5}(-[a-z]{6}){7}[0-9]$").matches(PasswordGenerator.generate(PasswordGenerator.Style.READABLE, 8)))
    }

    @Test
    fun strengthFollowsBits() {
        val s = PasswordGenerator.Style.READABLE
        // 4 words: 12 syllables of 80 choices plus one digit, about 79 bits.
        assertEquals(79, PasswordGenerator.bits(s, 4).toInt())
        assertEquals(PasswordGenerator.Strength.STRONG, PasswordGenerator.strength(PasswordGenerator.bits(s, 4)))
        assertEquals(PasswordGenerator.Strength.WEAK, PasswordGenerator.strength(PasswordGenerator.bits(PasswordGenerator.Style.DIGITS, 6)))
        assertEquals(PasswordGenerator.Strength.VERY_STRONG, PasswordGenerator.strength(PasswordGenerator.bits(PasswordGenerator.Style.STRONG, 16)))
    }
}