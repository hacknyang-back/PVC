package com.hacknyang.pvm.policy

import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate

/** Why a vault password was refused. The UI maps each reason to a plain-language sentence. */
enum class PasswordRejection {
    TOO_SHORT,
    NOT_DIGITS,
    SAME_DIGIT,
    SEQUENCE,
    REPEATED_PATTERN,
    DATE,
    COMMON,
}

object VaultPasswordPolicy {
    const val MIN_LENGTH = 8

    /** Text passwords are NFC-normalized before the KDF so Korean input matches across keyboards. */
    fun normalize(password: String): String = Normalizer.normalize(password, Normalizer.Form.NFC)

    /** The bytes fed to Argon2id. */
    fun toKdfInput(password: String): ByteArray = normalize(password).toByteArray(Charsets.UTF_8)

    /**
     * Returns null when the password is allowed.
     * @param digitsOnly true for the numeric keypad mode, which accepts digits only.
     */
    fun check(password: String, digitsOnly: Boolean): PasswordRejection? {
        val p = normalize(password)
        if (digitsOnly && !p.all { it in '0'..'9' }) return PasswordRejection.NOT_DIGITS
        if (p.codePointCount(0, p.length) < MIN_LENGTH) return PasswordRejection.TOO_SHORT
        if (p.toSet().size == 1) return PasswordRejection.SAME_DIGIT
        if (isSequence(p)) return PasswordRejection.SEQUENCE
        if (isRepeatedPattern(p)) return PasswordRejection.REPEATED_PATTERN
        if (isDate(p)) return PasswordRejection.DATE
        if (p.lowercase() in CommonPasswords.SET) return PasswordRejection.COMMON
        return null
    }

    /** 12345678, 87654321, 90123456 (wrapping), abcdefgh. */
    private fun isSequence(p: String): Boolean {
        if (p.all { it in '0'..'9' }) {
            val d = p.map { it - '0' }
            val up = (1 until d.size).all { d[it] == (d[it - 1] + 1) % 10 }
            val down = (1 until d.size).all { d[it] == (d[it - 1] + 9) % 10 }
            return up || down
        }
        val up = (1 until p.length).all { p[it] == p[it - 1] + 1 }
        val down = (1 until p.length).all { p[it] == p[it - 1] - 1 }
        return up || down
    }

    /** 12121212, 123123123, 12341234: the whole string is a unit of at most half its length, repeated. */
    private fun isRepeatedPattern(p: String): Boolean {
        for (unit in 1..p.length / 2) {
            if ((0 until p.length).all { p[it] == p[it % unit] }) return true
        }
        return false
    }

    /** Eight digits that read as a real date: YYYYMMDD, MMDDYYYY or DDMMYYYY, years 1900 to 2099. */
    private fun isDate(p: String): Boolean {
        if (p.length != 8 || !p.all { it in '0'..'9' }) return false
        fun valid(y: Int, m: Int, d: Int): Boolean =
            y in 1900..2099 && try {
                LocalDate.of(y, m, d)
                true
            } catch (e: DateTimeException) {
                false
            }
        val a = p.substring(0, 2).toInt()
        val b = p.substring(2, 4).toInt()
        val head = p.substring(0, 4).toInt()
        val tail = p.substring(4, 8).toInt()
        return valid(head, p.substring(4, 6).toInt(), p.substring(6, 8).toInt()) ||
            valid(tail, a, b) || valid(tail, b, a)
    }
}

/** Small built-in list of common PINs and passwords of eight or more characters. Lowercase. */
internal object CommonPasswords {
    val SET: Set<String> = setOf(
        "12345678", "123456789", "1234567890", "0123456789", "01234567", "87654321", "987654321",
        "9876543210", "00000000", "11111111", "88888888", "12341234", "11223344", "12344321",
        "11112222", "12312312", "10203040", "01020304", "13579246", "13572468", "24681357",
        "24681012", "14725836", "147258369", "36925814", "15975346", "11235813", "31415926",
        "27182818", "12131415", "10101010", "69696969", "12345670", "12345679", "11111112",
        "password", "password1", "password12", "password123", "passw0rd", "qwertyui", "qwertyuiop",
        "qwer1234", "1q2w3e4r", "1q2w3e4r5t", "q1w2e3r4", "asdfghjk", "asdfasdf", "zxcvbnm1",
        "1qaz2wsx", "abcd1234", "abc12345", "a1234567", "a12345678", "iloveyou", "iloveyou1",
        "letmein1", "welcome1", "admin123", "administrator", "football", "baseball", "superman",
        "trustno1", "sunshine", "princess", "starwars", "computer", "internet", "samsung1",
        "asdf1234", "qwerasdf", "1234qwer", "12345678a", "aa123456", "love1234", "korea1234",
    )
}
