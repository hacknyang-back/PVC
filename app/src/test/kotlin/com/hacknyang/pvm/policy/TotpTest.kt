package com.hacknyang.pvm.policy

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TotpTest {
    // RFC 6238 appendix B: the ASCII seeds "12345678901234567890" repeated to the hash size, 8 digits.
    private fun uri(seed: String, algorithm: String) =
        "otpauth://totp/Test:alice?secret=${Totp.base32(seed.toByteArray())}&algorithm=$algorithm&digits=8&period=30"

    private val sha1 = uri("12345678901234567890", "SHA1")
    private val sha256 = uri("12345678901234567890123456789012", "SHA256")
    private val sha512 = uri("1234567890123456789012345678901234567890123456789012345678901234", "SHA512")

    @Test
    fun rfc6238Vectors() {
        val cases = listOf(
            59L to listOf("94287082", "46119246", "90693936"),
            1111111109L to listOf("07081804", "68084774", "25091201"),
            1111111111L to listOf("14050471", "67062674", "99943326"),
            1234567890L to listOf("89005924", "91819424", "93441116"),
            2000000000L to listOf("69279037", "90698825", "38618901"),
            20000000000L to listOf("65353130", "77737706", "47863826"),
        )
        for ((t, codes) in cases) {
            assertEquals(codes[0], Totp.parse(sha1).code(t), "SHA1 at $t")
            assertEquals(codes[1], Totp.parse(sha256).code(t), "SHA256 at $t")
            assertEquals(codes[2], Totp.parse(sha512).code(t), "SHA512 at $t")
        }
    }

    @Test
    fun bareSetupKeyWithSpacesAndLowercaseWorks() {
        val key = Totp.base32("12345678901234567890".toByteArray()).lowercase().chunked(4).joinToString(" ")
        val totp = Totp.parse(key, issuer = "Example", account = "alice")
        assertEquals(6, totp.digits)
        assertEquals("287082", totp.code(59))
        assertEquals(1, totp.secondsLeft(59))
    }

    @Test
    fun uriSurvivesAWriteAndReadBack() {
        val made = Totp.parse(sha256).toUri()
        val again = Totp.parse(made)
        assertEquals("68084774", again.code(1111111109L))
        assertEquals("Test", again.issuer)
        assertEquals("alice", again.account)
        val korean = Totp.parse("JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP", issuer = "네이버", account = "홍 길동").toUri()
        assertEquals("네이버", Totp.parse(korean).issuer)
        assertEquals("홍 길동", Totp.parse(korean).account)
    }

    @Test
    fun badInputIsRefusedNotGuessed() {
        for (bad in listOf("", "1234", "not a key at all 0189", "otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP",
            "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&algorithm=MD5", "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&digits=4",
            "otpauth://totp/x?issuer=a", "otpauth://totp/Steam:x?secret=JBSWY3DPEHPK3PXP&encoder=steam")) {
            assertFailsWith<Totp.InvalidKey>(bad) { Totp.parse(bad) }
        }
        assertTrue(Totp.isValid("JBSWY3DPEHPK3PXP"))
    }
}