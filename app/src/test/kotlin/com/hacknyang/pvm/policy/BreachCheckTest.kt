package com.hacknyang.pvm.policy

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BreachCheckTest {
    @Test
    fun fingerprintAndOnlyFiveLettersAreAsked() {
        val hash = BreachCheck.sha1Hex("password")
        assertEquals("5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8", hash)
        val asked = mutableListOf<String>()
        val body = "0018A45C4D1DEF81644B54AB7F969B88D65:1\r\n1E4C9B93F3F0682250B6CF8331B7EE68FD8:9545824\r\n" +
            "1E4C9B93F3F0682250B6CF8331B7EE68FD9:0\r\n"
        val result = BreachCheck.check(mapOf("a" to hash, "b" to BreachCheck.sha1Hex("Zq8-wuko-Rapi-Seta7"))) { prefix ->
            asked += prefix
            if (prefix == "5BAA6") body else "1E4C9B93F3F0682250B6CF8331B7EE68FD8:3\r\n"
        }
        assertEquals(9545824, result["a"])
        assertEquals(0, result["b"])
        // Only prefixes go out, never a whole fingerprint or the password.
        assertEquals(2, asked.size)
        assertEquals(true, asked.all { it.length == 5 })
    }

    @Test
    fun paddingAndOddLinesCountZero() {
        val hash = BreachCheck.sha1Hex("password")
        assertEquals(0, BreachCheck.countIn("1E4C9B93F3F0682250B6CF8331B7EE68FD8:0\n", hash))
        assertEquals(0, BreachCheck.countIn("garbage\n:12\n1E4C9B93F3F0682250B6CF8331B7EE68FD:5\n", hash))
        assertEquals(7, BreachCheck.countIn("1e4c9b93f3f0682250b6cf8331b7ee68fd8:7", hash))
    }

    @Test
    fun onlyHexPrefixesAreFetched() {
        assertFailsWith<IllegalArgumentException> { BreachCheck.fetchRange("pass") }
        assertFailsWith<IllegalArgumentException> { BreachCheck.fetchRange("5baa6/../x") }
    }
}