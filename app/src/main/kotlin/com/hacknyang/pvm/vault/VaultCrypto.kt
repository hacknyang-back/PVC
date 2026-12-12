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

/**
 * The pw slot is bound to a device key and that key cannot be used: it was deleted, the app data
 * came from another phone, or the secure hardware refused. The password alone cannot open the vault;
 * the recovery card can (the rk slot is never device bound). Not a wrong password, so it must not
 * count as a failed attempt.
 */
class DeviceKeyUnavailableException(cause: Throwable? = null) : Exception("device key unavailable", cause)

/**
 * A keyed MAC computed inside secure hardware with a key that cannot be exported (ADR-016).
 * Implementations return HMAC-SHA256 (32 bytes) of [input] and must be deterministic for one key.
 */
fun interface DeviceBinder {
    @Throws(DeviceKeyUnavailableException::class)
    fun mac(input: ByteArray): ByteArray
}

/** A vault held open in memory. Callers drop every reference on lock. */
class UnlockedVault internal constructor(
    val header: VaultHeader,
    internal val dek: ByteArray,
    val body: ByteArray,
) {
    /** Overwrites the data key and the decrypted body. Best effort: the JVM may hold other copies. */
    fun wipe() {
        dek.fill(0)
        body.fill(0)
    }
}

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

    private const val DEVICE_MAC_LABEL = "pvm/v1/device"

    /**
     * Without [binder]: KEK = HKDF(Argon2id(secret)).
     * With [binder] (pw slot only): KEK = HKDF(Argon2id(secret) || HMAC_device(label || Argon2id(secret))),
     * under a different HKDF label, so a bound and an unbound slot can never share a KEK.
     */
    fun deriveKek(
        type: SlotType,
        secret: ByteArray,
        salt: ByteArray,
        params: Argon2Params,
        vaultId: ByteArray,
        binder: DeviceBinder? = null,
    ): ByteArray {
        require(type != SlotType.BIO) { "bio slots have no password KEK" }
        require(binder == null || type == SlotType.PW) { "only the pw slot can be device bound" }
        val stretched = Kdf.argon2id(secret, salt, params)
        try {
            return kekFromStretched(type, stretched, vaultId, binder)
        } finally {
            stretched.fill(0)
        }
    }

    private fun kekFromStretched(type: SlotType, stretched: ByteArray, vaultId: ByteArray, binder: DeviceBinder?): ByteArray {
        if (binder == null) {
            return Kdf.hkdfSha256(stretched, vaultId, "pvm/v1/kek/${type.label}".toByteArray(Charsets.US_ASCII))
        }
        val tag = binder.mac(DEVICE_MAC_LABEL.toByteArray(Charsets.US_ASCII) + stretched)
        if (tag.size != 32) throw DeviceKeyUnavailableException()
        val ikm = stretched + tag
        try {
            return Kdf.hkdfSha256(ikm, vaultId, "pvm/v1/kek/pw+device".toByteArray(Charsets.US_ASCII))
        } finally {
            ikm.fill(0)
            tag.fill(0)
        }
    }

    /** Result of [openWithPassword]. [binder] is the device key that worked, or null for an unbound slot. */
    class PasswordOpen(val vault: UnlockedVault, val binder: DeviceBinder?)

    /**
     * Opens the pw slot when more than one device key may exist for this vault. A new device key is
     * always created under a new name and the old one is deleted only after the new file is
     * verified, so after an interrupted change two keys can be present. Argon2id runs once.
     *
     * All candidates unavailable: [DeviceKeyUnavailableException]. At least one answered but none
     * unwrapped: [WrongSecretException].
     */
    @Throws(
        WrongSecretException::class,
        MissingSlotException::class,
        VaultCorruptException::class,
        DeviceKeyUnavailableException::class,
    )
    fun openWithPassword(parsed: ParsedVault, password: ByteArray, binders: List<DeviceBinder>): PasswordOpen {
        val header = parsed.header
        val slot = header.slot(SlotType.PW) ?: throw MissingSlotException(SlotType.PW)
        if (!slot.deviceBound) return PasswordOpen(openWithSecret(parsed, SlotType.PW, password), null)
        if (binders.isEmpty()) throw DeviceKeyUnavailableException()
        val aad = slotAad(header.vaultId, header.formatVersion, SlotType.PW)
        val stretched = Kdf.argon2id(password, slot.salt, slot.params!!)
        try {
            var answered = false
            var unavailable: DeviceKeyUnavailableException? = null
            for (binder in binders) {
                val kek = try {
                    kekFromStretched(SlotType.PW, stretched, header.vaultId, binder)
                } catch (e: DeviceKeyUnavailableException) {
                    unavailable = e
                    continue
                }
                answered = true
                val dek = try {
                    Aead.open(kek, slot.nonce, slot.wrappedDek, aad)
                } catch (e: AuthenticationFailedException) {
                    continue
                } finally {
                    kek.fill(0)
                }
                return PasswordOpen(openBody(parsed, dek), binder)
            }
            if (answered) throw WrongSecretException()
            throw unavailable ?: DeviceKeyUnavailableException()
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
        binder: DeviceBinder? = null,
    ): Slot {
        VaultFormat.checkParams(params)
        val salt = rng.bytes(VaultFormat.SALT_LENGTH)
        val nonce = rng.bytes(Aead.NONCE_LENGTH)
        val kek = deriveKek(type, secret, salt, params, vaultId, binder)
        try {
            val wrapped = Aead.seal(kek, nonce, dek, slotAad(vaultId, VaultFormat.FORMAT_VERSION, type))
            return Slot(type, salt, params, nonce, wrapped, deviceBound = binder != null)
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
        return SealedVault(VaultFormat.encode(header, nonce, ciphertext), UnlockedVault(header, dek.copyOf(), body.copyOf()))
    }

    private fun next(state: UnlockedVault, slots: List<Slot> = state.header.slots): VaultHeader =
        VaultHeader(state.header.formatVersion, state.header.vaultId, state.header.fileRevision + 1, slots, state.header.cipherSuite)

    /** Rebuilding the pw slot must not silently drop the device binding. */
    private fun requireBindingKept(state: UnlockedVault, binder: DeviceBinder?, allowUnbind: Boolean) {
        val bound = state.header.slot(SlotType.PW)?.deviceBound == true
        require(binder != null || allowUnbind || !bound) {
            "this vault's pw slot is device bound: pass a binder, or allowUnbind = true on purpose"
        }
    }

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
        binder: DeviceBinder? = null,
    ): SealedVault {
        val dek = rng.bytes(Aead.KEY_LENGTH)
        val slots = listOf(
            newSecretSlot(SlotType.PW, password, dek, vaultId, pwParams, rng, binder),
            newSecretSlot(SlotType.RK, recoveryCode, dek, vaultId, rkParams, rng),
        )
        return seal(VaultHeader(VaultFormat.FORMAT_VERSION, vaultId, 1, slots), dek, body, rng)
    }

    /**
     * [binder] is needed only when the pw slot is device bound. Whether it is used is decided by the
     * authenticated file header, never by the caller.
     */
    @Throws(
        WrongSecretException::class,
        MissingSlotException::class,
        VaultCorruptException::class,
        DeviceKeyUnavailableException::class,
    )
    fun openWithSecret(parsed: ParsedVault, type: SlotType, secret: ByteArray, binder: DeviceBinder? = null): UnlockedVault {
        val header = parsed.header
        val slot = header.slot(type) ?: throw MissingSlotException(type)
        if (slot.deviceBound && binder == null) throw DeviceKeyUnavailableException()
        val kek = deriveKek(type, secret, slot.salt, slot.params!!, header.vaultId, binder.takeIf { slot.deviceBound })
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

    /**
     * Ordinary password change: new salt and pw slot, same DEK, body re-encrypted (ADR-001).
     * Also the way back after a lost device key: open with the recovery card, then set a password
     * with a binder for a fresh device key.
     */
    fun changePassword(
        state: UnlockedVault,
        newPassword: ByteArray,
        params: Argon2Params,
        rng: RandomSource = RandomSource.SYSTEM,
        binder: DeviceBinder? = null,
        allowUnbind: Boolean = false,
    ): SealedVault {
        requireBindingKept(state, binder, allowUnbind)
        val slot = newSecretSlot(SlotType.PW, newPassword, state.dek, state.header.vaultId, params, rng, binder)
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
     *
     * This is also how device binding is switched on ([binder] given for an unbound vault): with a
     * new DEK, the earlier unbound pw slot opens nothing that is written from now on (ADR-016).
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
        binder: DeviceBinder? = null,
        allowUnbind: Boolean = false,
    ): SealedVault {
        requireBindingKept(state, binder, allowUnbind)
        val vaultId = state.header.vaultId
        val dek = rng.bytes(Aead.KEY_LENGTH)
        val slots = ArrayList<Slot>()
        slots += newSecretSlot(SlotType.PW, password, dek, vaultId, pwParams, rng, binder)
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
