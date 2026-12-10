package com.hacknyang.pvm.crypto

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

internal fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** CRY: published test vectors for the primitives this app relies on. */
class StandardVectorsTest {

    // AES-256-GCM, McGrew and Viega "The Galois/Counter Mode of Operation", test cases 13, 14, 16.
    @Test
    fun aesGcm_testCase13_emptyPlaintext() {
        val out = Aead.seal(ByteArray(32), ByteArray(12), ByteArray(0), ByteArray(0))
        assertContentEquals(hex("530f8afbc74536b9a963b4f1c4cb738b"), out)
    }

    @Test
    fun aesGcm_testCase14() {
        val out = Aead.seal(ByteArray(32), ByteArray(12), ByteArray(16), ByteArray(0))
        assertContentEquals(hex("cea7403d4d606b6e074ec5d3baf39d18" + "d0d1c8a799996bf0265b98b5d48ab919"), out)
    }

    private val tc16Key = hex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308")
    private val tc16Nonce = hex("cafebabefacedbaddecaf888")
    private val tc16Aad = hex("feedfacedeadbeeffeedfacedeadbeefabaddad2")
    private val tc16Plain = hex(
        "d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a72" +
            "1c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39",
    )
    private val tc16Sealed = hex(
        "522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa" +
            "8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662" +
            "76fc6ece0f4e1768cddf8853bb2d551b",
    )

    @Test
    fun aesGcm_testCase16_withAad() {
        assertContentEquals(tc16Sealed, Aead.seal(tc16Key, tc16Nonce, tc16Plain, tc16Aad))
        assertContentEquals(tc16Plain, Aead.open(tc16Key, tc16Nonce, tc16Sealed, tc16Aad))
    }

    @Test
    fun aesGcm_rejectsModifiedCiphertextTagAadKeyAndNonce() {
        for (i in tc16Sealed.indices) {
            val bad = tc16Sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertFailsWith<AuthenticationFailedException> { Aead.open(tc16Key, tc16Nonce, bad, tc16Aad) }
        }
        val badAad = tc16Aad.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFailsWith<AuthenticationFailedException> { Aead.open(tc16Key, tc16Nonce, tc16Sealed, badAad) }
        val badKey = tc16Key.copyOf().also { it[31] = (it[31].toInt() xor 1).toByte() }
        assertFailsWith<AuthenticationFailedException> { Aead.open(badKey, tc16Nonce, tc16Sealed, tc16Aad) }
        val badNonce = tc16Nonce.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFailsWith<AuthenticationFailedException> { Aead.open(tc16Key, badNonce, tc16Sealed, tc16Aad) }
    }

    // HKDF-SHA256, RFC 5869 appendix A.1 and A.3.
    @Test
    fun hkdf_rfc5869_case1() {
        val okm = Kdf.hkdfSha256(
            ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            outputLength = 42,
        )
        assertContentEquals(
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
            okm,
        )
    }

    @Test
    fun hkdf_rfc5869_case3_emptySaltAndInfo() {
        val okm = Kdf.hkdfSha256(
            ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
            salt = ByteArray(0),
            info = ByteArray(0),
            outputLength = 42,
        )
        assertContentEquals(
            hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
            okm,
        )
    }

    // Argon2id, RFC 9106 section 5.3. Uses the secret and associated data inputs, so it calls the
    // Bouncy Castle generator directly to validate the library itself.
    @Test
    fun argon2id_rfc9106() {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(ByteArray(16) { 2 })
                .withSecret(ByteArray(8) { 3 })
                .withAdditional(ByteArray(12) { 4 })
                .withMemoryAsKB(32)
                .withIterations(3)
                .withParallelism(4)
                .build(),
        )
        val out = ByteArray(32)
        generator.generateBytes(ByteArray(32) { 1 }, out)
        assertContentEquals(hex("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659"), out)
    }

    // Argon2id through this app's wrapper, from the reference implementation's test suite
    // (phc-winner-argon2 src/test.c, version 0x13: t=2, m=2^16 KiB, p=1, "password", "somesalt").
    @Test
    fun argon2id_referenceImplementationVector() {
        val out = Kdf.argon2id(
            secret = "password".toByteArray(),
            salt = "somesalt".toByteArray(),
            params = Argon2Params(memoryKiB = 65536, iterations = 2, parallelism = 1),
        )
        assertContentEquals(hex("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7"), out)
    }
}
