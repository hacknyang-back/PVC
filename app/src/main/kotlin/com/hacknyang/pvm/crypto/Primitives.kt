package com.hacknyang.pvm.crypto

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Thrown when an AEAD tag does not verify: wrong key, wrong AAD, or modified data. */
class AuthenticationFailedException : Exception("authentication failed")

/** AES-256-GCM with a 96-bit nonce and a 128-bit tag. Output is ciphertext followed by the tag. */
object Aead {
    const val KEY_LENGTH = 32
    const val NONCE_LENGTH = 12
    const val TAG_LENGTH = 16

    fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        run(Cipher.ENCRYPT_MODE, key, nonce, plaintext, aad)

    @Throws(AuthenticationFailedException::class)
    fun open(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray =
        try {
            run(Cipher.DECRYPT_MODE, key, nonce, ciphertext, aad)
        } catch (e: GeneralSecurityException) {
            throw AuthenticationFailedException()
        }

    private fun run(mode: Int, key: ByteArray, nonce: ByteArray, input: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == KEY_LENGTH) { "key must be 32 bytes" }
        require(nonce.size == NONCE_LENGTH) { "nonce must be 12 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LENGTH * 8, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(input)
    }
}

data class Argon2Params(val memoryKiB: Int, val iterations: Int, val parallelism: Int) {
    companion object {
        /** Initial candidate from the master instruction 2.4. Confirmed on real devices in check (h). */
        val DEFAULT = Argon2Params(memoryKiB = 64 * 1024, iterations = 3, parallelism = 1)
    }
}

object Kdf {
    /** Argon2id, version 1.3. */
    fun argon2id(secret: ByteArray, salt: ByteArray, params: Argon2Params, outputLength: Int = 32): ByteArray {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(params.memoryKiB)
                .withIterations(params.iterations)
                .withParallelism(params.parallelism)
                .build(),
        )
        val out = ByteArray(outputLength)
        generator.generateBytes(secret, out)
        return out
    }

    /** HKDF-SHA256 (RFC 5869), extract then expand. */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, outputLength: Int = 32): ByteArray {
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(outputLength)
        generator.generateBytes(out, 0, outputLength)
        return out
    }
}

/** Source of randomness. Tests may substitute a recording source to check nonce uniqueness. */
fun interface RandomSource {
    fun bytes(length: Int): ByteArray

    companion object {
        val SYSTEM: RandomSource = object : RandomSource {
            private val random = SecureRandom()
            override fun bytes(length: Int): ByteArray = ByteArray(length).also(random::nextBytes)
        }
    }
}
