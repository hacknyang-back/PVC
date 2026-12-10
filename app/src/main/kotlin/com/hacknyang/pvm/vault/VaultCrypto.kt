package com.hacknyang.pvm.vault

import com.hacknyang.pvm.crypto.Aead
import com.hacknyang.pvm.crypto.Argon2Params
import com.hacknyang.pvm.crypto.AuthenticationFailedException
import com.hacknyang.pvm.crypto.Kdf
import com.hacknyang.pvm.crypto.RandomSource
import java.io.ByteArrayOutputStream

/** The secret did not unwrap its slot. Indistinguishable from a damaged slot by design. */
class WrongSecretException : Exception("wrong secret")

/** The requested slot does not exist in this vault file. */
class MissingSlotException(type: SlotType) : Exception("no ${type.label} slot")

/** The key unwrapped but the body did not authenticate: the file is damaged or was tampered with. */
class VaultCorruptException : Exception("vault body failed authentication")

/**
 * Wraps the DEK with a key that lives outside this code, namely the Android Keystore key behind
 * BiometricPrompt. The implementation must use an AEAD and bind [aad].
 */
interface BioWrapper {
    /** Returns nonce (12 bytes) and wrapped DEK (48 bytes). */
    fun wrap(dek: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray>

    @Throws(AuthenticationFailedException::class)
    fun unwrap(nonce: ByteArray, wrappedDek: ByteArray, aad: ByteArray): ByteArray
}

/** A vault held open in memory. Callers drop every reference on lock. */
class UnlockedVault internal constructor(
    val header: VaultHeader,
    internal val dek: ByteArray,
    val body: ByteArray,
)

/** Result of an operation that produced new file bytes to commit. */
class SealedVault(val fileBytes: ByteArray, val state: UnlockedVault)

object VaultCrypto {
    private const val SLOT_AAD_LABEL = "pvm/v1/slot"

    fun slotAad(vaultId: ByteArray, formatVersion: Int, type: SlotType): ByteArray =
        ByteArrayOutputStream().apply {
            write(SLOT_AAD_LABEL.toByteArray(Charsets.US_ASCII))
            write(vaultId)
            write(formatVersion ushr 8)
            write(formatVersion)
            write(type.code)
        }.toByteArray()

    fun deriveKek(type: SlotType, secret: ByteArray, salt: ByteArray, params: Argon2Params, vaultId: ByteArray): ByteArray {
        require(type != SlotType.BIO) { "bio slots have no password KEK" }
        val stretched = Kdf.argon2id(secret, salt, params)
        try {
            return Kdf.hkdfSha256(stretched, vaultId, "pvm/v1/kek/${type.label}".toByteArray(Charsets.US_ASCII))
        } finally {
            stretched.fill(0)
        }
    }

    private fun newSecretSlot(
        type: SlotType,
        secret: ByteArray,
        dek: ByteArray,
        vaultId: ByteArray,
        params: Argon2Params,
        rng: RandomSource,
    ): Slot {
        VaultFormat.checkParams(params)
        val salt = rng.bytes(VaultFormat.SALT_LENGTH)
        val nonce = rng.bytes(Aead.NONCE_LENGTH)
        val kek = deriveKek(type, secret, salt, params, vaultId)
        try {
            val wrapped = Aead.seal(kek, nonce, dek, slotAad(vaultId, VaultFormat.FORMAT_VERSION, type))
            return Slot(type, salt, params, nonce, wrapped)
        } finally {
            kek.fill(0)
        }
    }

    private fun newBioSlot(wrapper: BioWrapper, dek: ByteArray, vaultId: ByteArray): Slot {
        val (nonce, wrapped) = wrapper.wrap(dek, slotAad(vaultId, VaultFormat.FORMAT_VERSION, SlotType.BIO))
        return Slot(SlotType.BIO, ByteArray(0), null, nonce, wrapped)
    }

    private fun seal(header: VaultHeader, dek: ByteArray, body: ByteArray, rng: RandomSource): SealedVault {
        val nonce = rng.bytes(Aead.NONCE_LENGTH)
        val ciphertext = Aead.seal(dek, nonce, body, header.encode())
        return SealedVault(VaultFormat.encode(header, nonce, ciphertext), UnlockedVault(header, dek, body))
    }

    private fun next(state: UnlockedVault, slots: List<Slot> = state.header.slots): VaultHeader =
        VaultHeader(state.header.formatVersion, state.header.vaultId, state.header.fileRevision + 1, slots)

    private fun List<Slot>.replacing(slot: Slot): List<Slot> =
        (filter { it.type != slot.type } + slot).sortedBy { it.type.code }

    /** Creates a new vault with a pw slot and an rk slot. */
    fun create(
        password: ByteArray,
        recoveryCode: ByteArray,
        body: ByteArray,
        pwParams: Argon2Params,
        rkParams: Argon2Params,
        rng: RandomSource = RandomSource.SYSTEM,
        vaultId: ByteArray = rng.bytes(VaultFormat.VAULT_ID_LENGTH),
    ): SealedVault {
        val dek = rng.bytes(Aead.KEY_LENGTH)
        val slots = listOf(
            newSecretSlot(SlotType.PW, password, dek, vaultId, pwParams, rng),
            newSecretSlot(SlotType.RK, recoveryCode, dek, vaultId, rkParams, rng),
        )
        return seal(VaultHeader(VaultFormat.FORMAT_VERSION, vaultId, 1, slots), dek, body, rng)
    }

    @Throws(WrongSecretException::class, MissingSlotException::class, VaultCorruptException::class)
    fun openWithSecret(parsed: ParsedVault, type: SlotType, secret: ByteArray): UnlockedVault {
        val header = parsed.header
        val slot = header.slot(type) ?: throw MissingSlotException(type)
        val kek = deriveKek(type, secret, slot.salt, slot.params!!, header.vaultId)
        val dek = try {
            Aead.open(kek, slot.nonce, slot.wrappedDek, slotAad(header.vaultId, header.formatVersion, type))
        } catch (e: AuthenticationFailedException) {
            throw WrongSecretException()
        } finally {
            kek.fill(0)
        }
        return openBody(parsed, dek)
    }

    @Throws(AuthenticationFailedException::class, MissingSlotException::class, VaultCorruptException::class)
    fun openWithBio(parsed: ParsedVault, wrapper: BioWrapper): UnlockedVault {
        val header = parsed.header
        val slot = header.slot(SlotType.BIO) ?: throw MissingSlotException(SlotType.BIO)
        val dek = wrapper.unwrap(slot.nonce, slot.wrappedDek, slotAad(header.vaultId, header.formatVersion, SlotType.BIO))
        return openBody(parsed, dek)
    }

    private fun openBody(parsed: ParsedVault, dek: ByteArray): UnlockedVault {
        val body = try {
            Aead.open(dek, parsed.bodyNonce, parsed.bodyCiphertext, parsed.headerBytes)
        } catch (e: AuthenticationFailedException) {
            dek.fill(0)
            throw VaultCorruptException()
        }
        return UnlockedVault(parsed.header, dek, body)
    }

    /** Ordinary save: same slots, new file revision, new body nonce. */
    fun save(state: UnlockedVault, body: ByteArray, rng: RandomSource = RandomSource.SYSTEM): SealedVault =
        seal(next(state), state.dek, body, rng)

    /** Ordinary password change: new salt and pw slot, same DEK, body re-encrypted (ADR-001). */
    fun changePassword(
        state: UnlockedVault,
        newPassword: ByteArray,
        params: Argon2Params,
        rng: RandomSource = RandomSource.SYSTEM,
    ): SealedVault {
        val slot = newSecretSlot(SlotType.PW, newPassword, state.dek, state.header.vaultId, params, rng)
        return seal(next(state, state.header.slots.replacing(slot)), state.dek, state.body, rng)
    }

    /** Recovery code replacement after a lost card. [body] must already carry the new code. */
    fun replaceRecoveryCode(
        state: UnlockedVault,
        newRecoveryCode: ByteArray,
        body: ByteArray,
        params: Argon2Params,
        rng: RandomSource = RandomSource.SYSTEM,
    ): SealedVault {
        val slot = newSecretSlot(SlotType.RK, newRecoveryCode, state.dek, state.header.vaultId, params, rng)
        return seal(next(state, state.header.slots.replacing(slot)), state.dek, body, rng)
    }

    /**
     * Suspected leak: new DEK, whole body re-encrypted, every slot rebuilt. The bio slot is rebuilt
     * only when [bio] is supplied; otherwise it is dropped and the app offers to enrol again.
     */
    fun rotateDek(
        state: UnlockedVault,
        password: ByteArray,
        recoveryCode: ByteArray,
        body: ByteArray,
        pwParams: Argon2Params,
        rkParams: Argon2Params,
        bio: BioWrapper? = null,
        rng: RandomSource = RandomSource.SYSTEM,
    ): SealedVault {
        val vaultId = state.header.vaultId
        val dek = rng.bytes(Aead.KEY_LENGTH)
        val slots = ArrayList<Slot>()
        slots += newSecretSlot(SlotType.PW, password, dek, vaultId, pwParams, rng)
        slots += newSecretSlot(SlotType.RK, recoveryCode, dek, vaultId, rkParams, rng)
        if (bio != null) slots += newBioSlot(bio, dek, vaultId)
        return seal(next(state, slots), dek, body, rng)
    }

    fun setBioSlot(state: UnlockedVault, wrapper: BioWrapper, rng: RandomSource = RandomSource.SYSTEM): SealedVault {
        val slot = newBioSlot(wrapper, state.dek, state.header.vaultId)
        return seal(next(state, state.header.slots.replacing(slot)), state.dek, state.body, rng)
    }

    /** Removes an invalidated bio slot. Only possible while unlocked (ADR-002). */
    fun removeBioSlot(state: UnlockedVault, rng: RandomSource = RandomSource.SYSTEM): SealedVault =
        seal(next(state, state.header.slots.filter { it.type != SlotType.BIO }), state.dek, state.body, rng)
}
