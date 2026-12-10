package com.hacknyang.pvm.policy

import com.hacknyang.pvm.crypto.RandomSource
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AUTH: vault password policy. REC: recovery code format and check digits. */
class PolicyTest {

    private fun digits(p: String) = VaultPasswordPolicy.check(p, digitsOnly = true)
    private fun text(p: String) = VaultPasswordPolicy.check(p, digitsOnly = false)

    @Test
    fun acceptsOrdinaryEightDigitNumbers() {
        for (p in listOf("40718263", "58203917", "90417352", "7300418265", "26539104")) assertNull(digits(p), p)
    }

    @Test
    fun rejectsShortAndNonDigitInput() {
        assertEquals(PasswordRejection.TOO_SHORT, digits("4071826"))
        assertEquals(PasswordRejection.TOO_SHORT, digits(""))
        assertEquals(PasswordRejection.NOT_DIGITS, digits("4071826a"))
        assertEquals(PasswordRejection.NOT_DIGITS, digits("4071 8263"))
    }

    @Test
    fun rejectsSameDigit() {
        for (d in '0'..'9') assertEquals(PasswordRejection.SAME_DIGIT, digits(d.toString().repeat(8)))
        assertEquals(PasswordRejection.SAME_DIGIT, digits("7".repeat(12)))
    }

    @Test
    fun rejectsSequences() {
        for (p in listOf("12345678", "23456789", "01234567", "87654321", "98765432", "76543210", "90123456", "1234567890", "21098765")) {
            assertEquals(PasswordRejection.SEQUENCE, digits(p), p)
        }
        assertEquals(PasswordRejection.SEQUENCE, text("abcdefgh"))
    }

    @Test
    fun rejectsRepeatedPatterns() {
        for (p in listOf("12121212", "12341234", "123123123", "90909090", "4071840718", "ababababab")) {
            assertEquals(PasswordRejection.REPEATED_PATTERN, text(p), p)
        }
    }

    @Test
    fun rejectsRealDatesInThreeLayouts() {
        for (p in listOf("19580314", "20240229", "20001231", "03141958", "14031958", "12252001", "31122001")) {
            assertEquals(PasswordRejection.DATE, digits(p), p)
        }
        // Not real dates: month 13 in every layout, 30 February, year out of range.
        for (p in listOf("20241332", "20230230", "18991231", "32132001")) assertNull(digits(p), p)
    }

    @Test
    fun rejectsCommonPasswords() {
        for (p in listOf("11223344", "13579246", "31415926", "password", "Password", "1q2w3e4r", "qwer1234")) {
            assertEquals(PasswordRejection.COMMON, text(p), p)
        }
    }

    @Test
    fun textPasswordsAreNfcNormalizedBeforeTheKdf() {
        val composed = "한글비밀번호금고" // 한글비밀번호금고, precomposed
        val decomposed = java.text.Normalizer.normalize(composed, java.text.Normalizer.Form.NFD)
        assertNotEquals(composed, decomposed)
        assertContentEquals(VaultPasswordPolicy.toKdfInput(composed), VaultPasswordPolicy.toKdfInput(decomposed))
        assertNull(text(composed))
        // Length counts characters after normalization, not jamo.
        assertEquals(PasswordRejection.TOO_SHORT, text(java.text.Normalizer.normalize("한글비", java.text.Normalizer.Form.NFD)))
    }

    // --- recovery code ---

    @Test
    fun generatedCodeHasTheCardShapeAndValidates() {
        repeat(200) {
            val code = RecoveryCode.generate()
            assertTrue(Regex("""(\d{4}-){10}\d{4}""").matches(code), code)
            assertEquals(54, code.length)
            assertEquals(RecoveryCode.ParseResult.Valid(code), RecoveryCode.parse(code))
            assertEquals(54, RecoveryCode.toKdfInput(code).size)
        }
    }

    @Test
    fun generatedDigitsAreUnbiasedEnoughAndDoNotRepeat() {
        val counts = IntArray(10)
        val seen = HashSet<String>()
        repeat(5_000) {
            val code = RecoveryCode.generate()
            assertTrue(seen.add(code))
            code.filter(Char::isDigit).take(40).forEach { counts[it - '0']++ }
        }
        // 200,000 digits, expected 20,000 each; a loose 5 percent band catches a broken sampler.
        for (c in counts) assertTrue(c in 19_000..21_000, counts.joinToString())
    }

    @Test
    fun rejectionSamplingDiscardsValuesAbove249() {
        // A source that yields only 250..255 first, then zeros: the high bytes must not become digits.
        var call = 0
        val rng = RandomSource { n -> ByteArray(n) { if (call == 0) 250.toByte() else 7 }.also { call++ } }
        val code = RecoveryCode.generate(rng)
        assertTrue(code.startsWith("7777-7777-"), code)
    }

    @Test
    fun checkDigitsFollowTheDocumentedRule() {
        val random = "1234567890".repeat(4)
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(random.toByteArray())
        val expected = java.math.BigInteger(1, hash.copyOf(8)).mod(java.math.BigInteger.valueOf(10_000)).toInt()
        assertEquals("%04d".format(expected), RecoveryCode.checkDigits(random))
    }

    @Test
    fun anySingleWrongDigitIsDetectedButNotLocated() {
        val code = RecoveryCode.generate()
        val digits = code.filter(Char::isDigit)
        var detected = 0
        var total = 0
        for (i in 0 until 40) {
            for (d in '0'..'9') {
                if (d == digits[i]) continue
                total++
                val result = RecoveryCode.parse(digits.replaceRange(i, i + 1, d.toString()))
                if (result is RecoveryCode.ParseResult.CheckFailed) {
                    detected++
                    assertEquals(11, result.groups.size)
                }
            }
        }
        // A 4-digit check misses about 1 in 10,000 errors by chance; it cannot be exactly all.
        assertTrue(detected >= total - 2, "$detected of $total")
    }

    @Test
    fun inputCleanupAcceptsSpacesFullWidthDigitsAndOtherDashes() {
        val code = RecoveryCode.generate()
        val digits = code.filter(Char::isDigit)
        val fullWidth = digits.map { '０' + (it - '0') }.joinToString("")
        val variants = listOf(
            digits,
            code.replace("-", " "),
            code.replace("-", " - "),
            "  $code\n",
            fullWidth,
            code.replace('-', '–'),
            code.replace('-', '－'),
        )
        for (v in variants) assertEquals(RecoveryCode.ParseResult.Valid(code), RecoveryCode.parse(v), v)
    }

    @Test
    fun incompleteOrNonNumericInputIsNotAccepted() {
        val code = RecoveryCode.generate()
        assertIs<RecoveryCode.ParseResult.Incomplete>(RecoveryCode.parse(code.dropLast(1)))
        assertIs<RecoveryCode.ParseResult.Incomplete>(RecoveryCode.parse(code + "1"))
        assertIs<RecoveryCode.ParseResult.Incomplete>(RecoveryCode.parse(code.replaceRange(0, 1, "O")))
        assertIs<RecoveryCode.ParseResult.Incomplete>(RecoveryCode.parse(""))
    }
}
