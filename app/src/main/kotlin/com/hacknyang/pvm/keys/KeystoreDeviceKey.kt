package com.hacknyang.pvm.keys

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.hacknyang.pvm.vault.DeviceBinder
import com.hacknyang.pvm.vault.DeviceKeyUnavailableException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * The device key that the pw slot is bound to (ADR-016): an HMAC-SHA256 key generated inside the
 * Android Keystore and not exportable. StrongBox is asked for first; when the phone has none, the
 * key is made in the TEE instead and [Level] says so.
 *
 * The key needs no user authentication: its job is to tie password guessing to this phone, not to
 * prove who is holding it. Code running as this app on this phone can call it.
 */
object KeystoreDeviceKey {
    private const val PROVIDER = "AndroidKeyStore"
    private const val PREFIX = "pvm.device."

    /** Where the key lives, as reported by the system. Shown to the user as is; never guessed. */
    enum class Level { STRONGBOX, TEE, SOFTWARE, UNKNOWN }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun prefixFor(vaultId: ByteArray): String = PREFIX + hex(vaultId) + "."

    /**
     * A name for a key that does not exist yet. Every binding gets its own key name, so making a new
     * key can never destroy the key that the file on disk still depends on. The old key is deleted
     * with [deleteOthers] only after the new file has been written and verified.
     */
    fun newAlias(vaultId: ByteArray): String =
        prefixFor(vaultId) + hex(ByteArray(8).also(java.security.SecureRandom()::nextBytes))

    /** Every device key of this vault: one normally, two after an interrupted change. */
    fun aliasesFor(vaultId: ByteArray): List<String> = aliases().filter { it.startsWith(prefixFor(vaultId)) }.sorted()

    /**
     * Not safe to call while an archived vault with the same vault ID exists (a restored vault keeps
     * the ID of its backup, ADR-008): the archive's key would look like a leftover. The restore
     * feature must settle how the archive's key is told apart before it uses this (ADR-016, open item).
     */
    fun deleteOthers(vaultId: ByteArray, keep: String) {
        aliasesFor(vaultId).filter { it != keep }.forEach(::delete)
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    fun exists(alias: String): Boolean = keyStore().containsAlias(alias)

    fun delete(alias: String) {
        keyStore().deleteEntry(alias)
    }

    fun aliases(): List<String> = keyStore().aliases().toList().filter { it.startsWith(PREFIX) }

    /** Creates the key under a name from [newAlias] and returns where it ended up. */
    @Throws(GeneralSecurityException::class)
    fun create(alias: String): Level {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                generate(alias, strongBox = true)
                return level(alias)
            } catch (e: StrongBoxUnavailableException) {
                // No StrongBox on this phone, or it refused: fall through to the TEE.
            }
        }
        generate(alias, strongBox = false)
        return level(alias)
    }

    private fun generate(alias: String, strongBox: Boolean) {
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setKeySize(256)
        if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) builder.setIsStrongBoxBacked(true)
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, PROVIDER).apply { init(builder.build()) }.generateKey()
    }

    private fun key(alias: String): SecretKey? = keyStore().getKey(alias, null) as? SecretKey

    fun level(alias: String): Level {
        val key = key(alias) ?: return Level.UNKNOWN
        return try {
            val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> Level.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> Level.TEE
                    KeyProperties.SECURITY_LEVEL_SOFTWARE -> Level.SOFTWARE
                    else -> Level.UNKNOWN
                }
            } else {
                // Before API 31 the system only says "inside secure hardware" without saying which.
                @Suppress("DEPRECATION")
                if (info.isInsideSecureHardware) Level.TEE else Level.SOFTWARE
            }
        } catch (e: GeneralSecurityException) {
            Level.UNKNOWN
        }
    }

    /** A binder for the key under [alias]. A missing or unusable key surfaces when it is used. */
    fun binder(alias: String): DeviceBinder = DeviceBinder { input ->
        try {
            val key = key(alias) ?: throw DeviceKeyUnavailableException()
            Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(input)
        } catch (e: GeneralSecurityException) {
            throw DeviceKeyUnavailableException(e)
        } catch (e: ProviderException) {
            throw DeviceKeyUnavailableException(e)
        }
    }
}
