package com.hacknyang.pvm.policy

import com.hacknyang.pvm.crypto.RandomSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GeneratorAndSearchTest {
    @Test
    fun strongHasEveryKindAndTheRightLength() {
        repeat(200) {
            val p = PasswordGenerator.generate(PasswordGenerator.Style.STRONG)
            assertEquals(16, p.length)
            assertTrue(p.any { it.isUpperCase() } && p.any { it.isLowerCase() } && p.any { it.isDigit() } && p.any { !it.isLetterOrDigit() }, p)
        }
    }

    @Test
    fun easyAvoidsLookAlikes() {
        repeat(200) {
            val p = PasswordGenerator.generate(PasswordGenerator.Style.EASY, 20)
            assertTrue(p.none { it in "l1o0IO" } && p.all { it.isLowerCase() || it.isDigit() }, p)
        }
    }

    @Test
    fun digitsAreDigits() {
        val p = PasswordGenerator.generate(PasswordGenerator.Style.DIGITS, 8)
        assertEquals(8, p.length)
        assertTrue(p.all { it.isDigit() })
    }

    @Test
    fun rejectionSamplingSkipsTheUnevenTail() {
        // 10 digits: bytes 250..255 must be thrown away. Feed 255 then 3: the result is "3".
        val bytes = ArrayDeque(listOf(255, 3, 255, 4, 5, 6))
        val rng = RandomSource { n -> ByteArray(n) { bytes.removeFirst().toByte() } }
        assertEquals("3456", PasswordGenerator.generate(PasswordGenerator.Style.DIGITS, 4, rng))
    }

    @Test
    fun lengthOutsideTheRangeIsRefused() {
        kotlin.test.assertFailsWith<IllegalArgumentException> { PasswordGenerator.generate(PasswordGenerator.Style.STRONG, 6) }
    }

    @Test
    fun initialConsonantSearch() {
        assertTrue(KoreanSearch.matches("네이버", "ㄴㅇㅂ"))
        assertTrue(KoreanSearch.matches("네이버 메일", "ㄴ이ㅂ"))
        assertTrue(KoreanSearch.matches("우리은행", "ㅇㅎ"))
        assertFalse(KoreanSearch.matches("네이버", "ㄷㅇㅂ"))
        assertTrue(KoreanSearch.matches("Coupang", "coup"))
        assertTrue(KoreanSearch.matches("anything", "  "))
        assertFalse(KoreanSearch.matches("네이버", "카카오"))
        assertTrue(KoreanSearch.matches("카카오톡", "카카오"))
    }

    @Test
    fun siteNameSuggestions() {
        assertEquals(listOf("네이버"), SiteNames.suggest("ㄴㅇㅂ"))
        assertTrue(SiteNames.suggest("은행").all { it.contains("은행") })
        assertTrue(SiteNames.suggest("네이버").isEmpty())
        assertEquals(6, SiteNames.suggest("").size)
    }
}