package com.hacknyang.pvm.session

import com.hacknyang.pvm.crypto.Argon2Params
import com.hacknyang.pvm.crypto.AuthenticationFailedException
import com.hacknyang.pvm.domain.VaultData
import com.hacknyang.pvm.domain.VaultDataCodec
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.lock.AttemptThrottle
import com.hacknyang.pvm.lock.LockState
import com.hacknyang.pvm.lock.LockStateStore
import com.hacknyang.pvm.policy.RecoveryCode
import com.hacknyang.pvm.policy.VaultPasswordPolicy
import com.hacknyang.pvm.vault.BioWrapper
import com.hacknyang.pvm.vault.DeviceBinder
import com.hacknyang.pvm.vault.DeviceKeyUnavailableException
import com.hacknyang.pvm.vault.NoUsableVaultException
import com.hacknyang.pvm.vault.OpenedVault
import com.hacknyang.pvm.vault.SealedVault
import com.hacknyang.pvm.vault.SlotType
import com.hacknyang.pvm.vault.UnlockedVault
import com.hacknyang.pvm.vault.VaultCorruptException
import com.hacknyang.pvm.vault.VaultCrypto
import com.hacknyang.pvm.vault.VaultFormat
import com.hacknyang.pvm.vault.VaultFormatException
import com.hacknyang.pvm.vault.VaultStore
import com.hacknyang.pvm.vault.WrongSecretException
import java.io.File
import java.time.Instant
import java.util.UUID

/** The device keys of this phone, as the session needs them. The real one is the Android Keystore. */
interface DeviceKeyring {
    class NewKey(val alias: String, val binder: DeviceBinder)

    /** Always a new key under a new name; an existing key is never replaced in place (ADR-016). */
    fun create(vaultId: ByteArray): NewKey

    fun binders(vaultId: ByteArray): List<DeviceBinder>

    fun delete(alias: String)

    /** Only after the new file was written and opened again. */
    fun deleteOthers(vaultId: ByteArray, keep: String)
}

/** Wrong vault-password entries since the vault was last opened. Shown once after unlocking. */
data class FailureReport(val count: Int, val timesMs: List<Long>)

sealed interface Startup {
    data object NoVault : Startup

    /** Files are there but none can be read. Nothing is deleted; restoring from a backup is the way out. */
    data object Damaged : Startup

    class Locked(val vaultId: ByteArray, val bioNonce: ByteArray?, val deviceBound: Boolean) : Startup
}

sealed interface UnlockResult {
    /** [usedPreviousFile]: the last save may be missing because the current file was damaged. */
    data class Opened(val usedPreviousFile: Boolean) : UnlockResult

    /** [waitMs] is how long the next attempt has to wait (0 while attempts are still free). */
    data class Wrong(val failuresInARow: Int, val waitMs: Long) : UnlockResult

    data class MustWait(val remainingMs: Long) : UnlockResult

    /** Right or wrong password cannot be told: this phone's key for the vault is not usable. */
    data object DeviceKeyUnavailable : UnlockResult

    data object Damaged : UnlockResult
}

sealed interface CardResult {
    /** [bioDropped]: the fingerprint slot went away with the old data key and can be enrolled again. */
    data class Confirmed(val bioDropped: Boolean) : CardResult

    /** What was typed is not the code that was shown. [checkDigitsOk] false means a typing slip for sure. */
    data class Mismatch(val checkDigitsOk: Boolean) : CardResult

    data object WrongPassword : CardResult
}

/**
 * The one vault of this phone and whether it is open. No Android types: screens and the Keystore
 * stay outside so this can be tested on the PC.
 *
 * Not thread-safe. The app calls it from a single worker thread.
 */
class VaultSession(
    dir: File,
    private val keyring: DeviceKeyring,
    private val pwParams: Argon2Params = Argon2Params.DEFAULT,
    private val rkParams: Argon2Params = Argon2Params.DEFAULT,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val store = VaultStore(dir)
    private val lockStore = LockStateStore(dir)
    private var unlocked: UnlockedVault? = null
    private var pendingCard: String? = null

    /** True after opening with the recovery card: a new vault password must be set before anything else. */
    var mustSetPassword: Boolean = false
        private set

    val isUnlocked: Boolean get() = unlocked != null

    fun startup(): Startup {
        if (!store.exists()) return Startup.NoVault
        return try {
            store.startupCheck()
            val header = VaultFormat.parse(store.current.readBytes()).header
            Startup.Locked(header.vaultId, header.slot(SlotType.BIO)?.nonce, header.slot(SlotType.PW)?.deviceBound == true)
        } catch (e: NoUsableVaultException) {
            Startup.Damaged
        } catch (e: VaultFormatException) {
            Startup.Damaged
        }
    }

    // --- opening ---

    /** Milliseconds a password attempt still has to wait, 0 when it may start. */
    fun waitRemainingMs(): Long = when (val gate = AttemptThrottle.gate(lockStore.load(), now())) {
        AttemptThrottle.Gate.Open -> 0
        is AttemptThrottle.Gate.Wait -> {
            lockStore.save(gate.state)
            gate.remainingMs
        }
    }

    fun unlockWithPassword(password: String): UnlockResult {
        val remaining = waitRemainingMs()
        if (remaining > 0) return UnlockResult.MustWait(remaining)
        // Booked as wrong before the slow part starts, so killing the app mid-attempt is not free.
        val booked = AttemptThrottle.begin(lockStore.load(), now())
        lockStore.save(booked)
        val secret = VaultPasswordPolicy.toKdfInput(password)
        try {
            val opened = store.open { parsed ->
                VaultCrypto.openWithPassword(parsed, secret, keyring.binders(parsed.header.vaultId)).vault
            }
            lockStore.save(AttemptThrottle.succeeded(booked))
            return opened(opened)
        } catch (e: WrongSecretException) {
            return UnlockResult.Wrong(booked.consecutiveFailures, AttemptThrottle.waitAfter(booked.consecutiveFailures))
        } catch (e: DeviceKeyUnavailableException) {
            lockStore.save(AttemptThrottle.refund(booked))
            return UnlockResult.DeviceKeyUnavailable
        } catch (e: Exception) {
            // Damage and anything unexpected is not the owner's typing: it does not count.
            lockStore.save(AttemptThrottle.refund(booked))
            if (e is NoUsableVaultException || e is VaultCorruptException || e is VaultFormatException) return UnlockResult.Damaged
            throw e
        } finally {
            secret.fill(0)
        }
    }

    /** The recovery card is never slowed down by the attempt counter (ADR-017). */
    fun unlockWithRecoveryCode(canonical: String): UnlockResult {
        val secret = RecoveryCode.toKdfInput(canonical)
        return try {
            val opened = store.open { VaultCrypto.openWithSecret(it, SlotType.RK, secret) }
            lockStore.save(AttemptThrottle.unlockedOtherwise(lockStore.load()))
            mustSetPassword = true
            opened(opened)
        } catch (e: WrongSecretException) {
            UnlockResult.Wrong(0, 0)
        } catch (e: NoUsableVaultException) {
            UnlockResult.Damaged
        } catch (e: VaultCorruptException) {
            UnlockResult.Damaged
        } catch (e: VaultFormatException) {
            UnlockResult.Damaged
        }
    }

    /** [wrapper] holds a cipher that the fingerprint prompt has just unlocked. Returns null when it did not fit. */
    fun unlockWithBio(wrapper: BioWrapper): UnlockResult? = try {
        val opened = store.open { VaultCrypto.openWithBio(it, wrapper) }
        lockStore.save(AttemptThrottle.unlockedOtherwise(lockStore.load()))
        opened(opened)
    } catch (e: AuthenticationFailedException) {
        null
    } catch (e: java.security.GeneralSecurityException) {
        // The Keystore cipher did not fit this slot (for example a key from an earlier enrolment).
        null
    } catch (e: NoUsableVaultException) {
        UnlockResult.Damaged
    } catch (e: VaultCorruptException) {
        UnlockResult.Damaged
    } catch (e: VaultFormatException) {
        UnlockResult.Damaged
    }

    private fun opened(opened: OpenedVault): UnlockResult {
        unlocked?.wipe()
        unlocked = opened.vault
        return UnlockResult.Opened(opened.recoveredFromPrevious)
    }

    fun lock() {
        unlocked?.wipe()
        unlocked = null
        pendingCard = null
        mustSetPassword = false
    }

    /** Wrong entries the owner has not seen yet, or null. Call [acknowledgeFailures] once shown. */
    fun failureReport(): FailureReport? {
        val state = lockStore.load()
        if (state.unreportedFailures <= 0) return null
        return FailureReport(state.unreportedFailures, state.recentFailuresMs.takeLast(state.unreportedFailures))
    }

    fun acknowledgeFailures() = lockStore.save(AttemptThrottle.acknowledge(lockStore.load()))

    // --- contents ---

    private fun state(): UnlockedVault = unlocked ?: throw IllegalStateException("vault is locked")

    fun data(): VaultData = VaultDataCodec.decode(state().body)

    val hasBioSlot: Boolean get() = state().header.slot(SlotType.BIO) != null

    val deviceBound: Boolean get() = state().header.slot(SlotType.PW)?.deviceBound == true

    val vaultId: ByteArray get() = state().header.vaultId

    /**
     * Adds the item, or replaces the one with the same id. A changed password moves the old one into
     * the item's history. "Saved" may be shown once this returns.
     */
    fun saveItem(item: VaultItem, now: Instant = Instant.ofEpochMilli(this.now())) {
        require(item.title.isNotBlank()) { "an item needs a title" }
        val data = data()
        val old = data.items.firstOrNull { it.id == item.id }
        val next = if (old == null) {
            item.copy(createdAt = now, modifiedAt = now, history = emptyList(), trashedAt = null)
        } else {
            VaultData.changePassword(old, item.password, now).copy(
                kind = item.kind, title = item.title, username = item.username, url = item.url,
                notes = item.notes, favorite = item.favorite, modifiedAt = now,
            )
        }
        commit(data.withItems(data.items.filter { it.id != item.id } + next))
    }

    fun setFavorite(id: UUID, favorite: Boolean) = change(id) { it.copy(favorite = favorite) }

    /** The trash is never emptied automatically. */
    fun moveToTrash(id: UUID, now: Instant = Instant.ofEpochMilli(this.now())) = change(id) { it.copy(trashedAt = now) }

    fun restoreFromTrash(id: UUID) = change(id) { it.copy(trashedAt = null) }

    private fun change(id: UUID, edit: (VaultItem) -> VaultItem) {
        val data = data()
        check(data.items.any { it.id == id }) { "no such item" }
        commit(data.withItems(data.items.map { if (it.id == id) edit(it) else it }))
    }

    /** Ordinary save of new contents under the same keys. */
    private fun commit(data: VaultData) {
        val sealed = VaultCrypto.save(state(), VaultDataCodec.encode(data))
        store.commit(sealed.fileBytes)
        adopt(sealed)
    }

    // --- first run ---

    /**
     * Makes the vault, not yet tied to this phone and with a recovery code nobody has seen. The
     * code the owner writes down comes from [newCard] and takes effect in [confirmCard].
     */
    fun createVault(password: String) {
        check(!store.exists()) { "a vault already exists" }
        check(VaultPasswordPolicy.check(password, digitsOnly = false) == null) { "password not allowed" }
        val code = RecoveryCode.generate()
        val data = VaultData(dataRevision = 1, recoveryCode = code, recoveryCodeConfirmed = false, items = emptyList())
        val secret = VaultPasswordPolicy.toKdfInput(password)
        try {
            val sealed = VaultCrypto.create(secret, RecoveryCode.toKdfInput(code), VaultDataCodec.encode(data), pwParams, rkParams)
            store.commit(sealed.fileBytes)
            lockStore.save(LockState.EMPTY)
            unlocked = sealed.state
        } finally {
            secret.fill(0)
        }
    }

    /**
     * A fresh recovery code to write on the card. It lives only in memory until [confirmCard]
     * succeeds; leaving before that changes nothing, and the next card gets a new code. A code is
     * never shown a second time.
     */
    fun newCard(): String {
        state()
        return RecoveryCode.generate().also { pendingCard = it }
    }

    /**
     * The owner typed the whole card back. On success the card's code becomes the recovery code and,
     * for a vault that is not tied to this phone yet, the vault password is tied to a new device key
     * with a new data key (ADR-016). [password] is needed only for that second part.
     */
    fun confirmCard(typed: String, password: String?): CardResult {
        val code = pendingCard ?: throw IllegalStateException("no card is waiting")
        when (val parsed = RecoveryCode.parse(typed)) {
            is RecoveryCode.ParseResult.Valid -> if (parsed.canonical != code) return CardResult.Mismatch(checkDigitsOk = true)
            else -> return CardResult.Mismatch(checkDigitsOk = false)
        }
        val state = state()
        val vaultId = state.header.vaultId
        val hadBio = state.header.slot(SlotType.BIO) != null
        val body = VaultDataCodec.encode(data().copy(recoveryCode = code, recoveryCodeConfirmed = true))
        val rk = RecoveryCode.toKdfInput(code)

        if (deviceBound) {
            val sealed = VaultCrypto.replaceRecoveryCode(state, rk, body, rkParams)
            store.commitKeyChange(sealed.fileBytes) { VaultCrypto.openWithSecret(it, SlotType.RK, rk).wipe() }
            adopt(sealed)
            return CardResult.Confirmed(bioDropped = false)
        }

        val secret = VaultPasswordPolicy.toKdfInput(password ?: return CardResult.WrongPassword)
        try {
            // The password given here must be the one the vault already has, or tying it to the
            // phone would silently change it.
            try {
                VaultCrypto.openWithSecret(VaultFormat.parse(store.current.readBytes()), SlotType.PW, secret).wipe()
            } catch (e: WrongSecretException) {
                return CardResult.WrongPassword
            }
            val key = keyring.create(vaultId)
            val sealed = try {
                VaultCrypto.rotateDek(state, secret, rk, body, pwParams, rkParams, binder = key.binder).also { sealed ->
                    store.commitKeyChange(sealed.fileBytes) { VaultCrypto.openWithSecret(it, SlotType.PW, secret, key.binder).wipe() }
                }
            } catch (e: Exception) {
                // The old file is back in place and never needed this key.
                keyring.delete(key.alias)
                throw e
            }
            keyring.deleteOthers(vaultId, keep = key.alias)
            adopt(sealed)
            return CardResult.Confirmed(bioDropped = hadBio)
        } finally {
            secret.fill(0)
        }
    }

    /**
     * After opening with the recovery card: sets a new vault password on a new device key. The card
     * was just typed in full, so an unconfirmed card counts as confirmed from here on.
     */
    fun setPasswordAfterRecovery(newPassword: String) {
        check(mustSetPassword) { "not opened with the recovery card" }
        check(VaultPasswordPolicy.check(newPassword, digitsOnly = false) == null) { "password not allowed" }
        val state = state()
        val vaultId = state.header.vaultId
        val secret = VaultPasswordPolicy.toKdfInput(newPassword)
        try {
            val key = keyring.create(vaultId)
            val sealed = try {
                val next = if (deviceBound) {
                    VaultCrypto.changePassword(state, secret, pwParams, binder = key.binder)
                } else {
                    val data = data().copy(recoveryCodeConfirmed = true)
                    VaultCrypto.rotateDek(
                        state, secret, RecoveryCode.toKdfInput(data.recoveryCode), VaultDataCodec.encode(data),
                        pwParams, rkParams, binder = key.binder,
                    )
                }
                store.commitKeyChange(next.fileBytes) { VaultCrypto.openWithSecret(it, SlotType.PW, secret, key.binder).wipe() }
                next
            } catch (e: Exception) {
                keyring.delete(key.alias)
                throw e
            }
            keyring.deleteOthers(vaultId, keep = key.alias)
            adopt(sealed)
            mustSetPassword = false
        } finally {
            secret.fill(0)
        }
    }

    // --- fingerprint slot ---

    fun setBio(wrapper: BioWrapper) {
        val sealed = VaultCrypto.setBioSlot(state(), wrapper)
        store.commit(sealed.fileBytes)
        adopt(sealed)
    }

    /** Removes a fingerprint slot whose Keystore key is gone or invalidated (ADR-002). */
    fun removeBio() {
        if (!hasBioSlot) return
        val sealed = VaultCrypto.removeBioSlot(state())
        store.commit(sealed.fileBytes)
        adopt(sealed)
    }

    private fun adopt(sealed: SealedVault) {
        val old = unlocked
        unlocked = sealed.state
        if (old !== sealed.state) old?.wipe()
        pendingCard = null
    }
}
