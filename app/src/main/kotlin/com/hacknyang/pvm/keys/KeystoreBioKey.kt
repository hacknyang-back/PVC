package com.hacknyang.pvm.keys

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.hacknyang.pvm.crypto.Aead
import com.hacknyang.pvm.crypto.AuthenticationFailedException
import com.hacknyang.pvm.vault.BioWrapper
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Android Keystore key behind the bio slot (master instruction 2.6).
 *
 * The key is usable only inside a successful Class 3 biometric authentication, once per use, and is
 * destroyed by the system when a new biometric is enrolled. It never leaves secure hardware; this
 * class only ever sees a [Cipher] that BiometricPrompt has unlocked.
 */
object KeystoreBioKey {
    private const val PROVIDER = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    fun aliasFor(vaultId: ByteArray): String = "pvm.bio." + vaultId.joinToString("") { "%02x".format(it) }

    sealed interface CipherResult {
        /** Hand [cipher] to BiometricPrompt.CryptoObject. */
        class Ready(val cipher: Cipher) : CipherResult

        /** No key under this alias: the bio slot, if any, is dead (ADR-002). */
        data object Missing : CipherResult

        /** A new biometric was enrolled or the lock screen was removed. The key is gone for good. */
        data object Invalidated : CipherResult
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    fun exists(alias: String): Boolean = keyStore().containsAlias(alias)

    fun delete(alias: String) {
        keyStore().deleteEntry(alias)
    }

    /** All bio key aliases, for cleaning up keys that no slot points to. */
    fun aliases(): List<String> = keyStore().aliases().toList().filter { it.startsWith("pvm.bio.") }

    /** Creates (or replaces) the key. Throws when the device has no Class 3 biometric enrolled. */
    @Throws(GeneralSecurityException::class)
    fun create(alias: String) {
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Timeout 0: every single use needs its own Class 3 biometric authentication.
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            // Before API 30, -1 means "authenticate for every use" and only biometrics can do that.
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(builder.build()) }.generateKey()
    }

    /** Cipher for wrapping the DEK. The Keystore chooses the nonce. */
    fun encryptCipher(alias: String): CipherResult = cipher(alias) { key ->
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    /** Cipher for unwrapping the DEK with the nonce stored in the bio slot. */
    fun decryptCipher(alias: String, nonce: ByteArray): CipherResult = cipher(alias) { key ->
        Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(Aead.TAG_LENGTH * 8, nonce)) }
    }

    private fun cipher(alias: String, build: (SecretKey) -> Cipher): CipherResult {
        val key = keyStore().getKey(alias, null) as? SecretKey ?: return CipherResult.Missing
        return try {
            CipherResult.Ready(build(key))
        } catch (e: KeyPermanentlyInvalidatedException) {
            CipherResult.Invalidated
        }
    }

    /** Wraps a cipher that BiometricPrompt has just authenticated. One use only. */
    class AuthenticatedWrapper(private val cipher: Cipher) : BioWrapper {
        override fun wrap(dek: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
            cipher.updateAAD(aad)
            val wrapped = cipher.doFinal(dek)
            return cipher.iv to wrapped
        }

        override fun unwrap(nonce: ByteArray, wrappedDek: ByteArray, aad: ByteArray): ByteArray =
            try {
                check(nonce.contentEquals(cipher.iv)) { "cipher was prepared for a different slot" }
                cipher.updateAAD(aad)
                cipher.doFinal(wrappedDek)
            } catch (e: GeneralSecurityException) {
                throw AuthenticationFailedException()
            }
    }
}
