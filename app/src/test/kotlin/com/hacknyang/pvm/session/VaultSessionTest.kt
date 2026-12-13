package com.hacknyang.pvm.session

import com.hacknyang.pvm.backup.BackupFormatException
import com.hacknyang.pvm.backup.KdbxBackup
import com.hacknyang.pvm.crypto.Argon2Params
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.lock.AttemptThrottle
import com.hacknyang.pvm.policy.RecoveryCode
import com.hacknyang.pvm.vault.BioWrapper
import com.hacknyang.pvm.vault.DeviceBinder
import com.hacknyang.pvm.vault.DeviceKeyUnavailableException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Software stand-in for the phone's key store. It proves the session's order of steps, not the hardware. */
private class FakeKeyring : DeviceKeyring {
    val keys = LinkedHashMap<String, ByteArray>()
    private val owners = HashMap<String, String>()
    private fun hex(id: ByteArray) = id.joinToString("") { "%02x".format(it) }
    var failNextCreate = false
    private var counter = 0

    private fun binder(alias: String) = DeviceBinder { input ->
        val key = keys[alias] ?: throw DeviceKeyUnavailableException()
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(input)
    }

    override fun create(vaultId: ByteArray): DeviceKeyring.NewKey {
        if (failNextCreate) {
            failNextCreate = false
            throw IllegalStateException("key store refused")
        }
        val alias = "key-${counter++}"
        keys[alias] = ByteArray(32).also(SecureRandom()::nextBytes)
        owners[alias] = hex(vaultId)
        return DeviceKeyring.NewKey(alias, binder(alias))
    }

    override fun binders(vaultId: ByteArray): List<DeviceBinder> = aliases(vaultId).map(::binder)
    override fun delete(alias: String) { keys.remove(alias) }
    override fun aliases(vaultId: ByteArray): List<String> = keys.keys.filter { owners[it] == hex(vaultId) }
}

/** Stand-in for the fingerprint-unlocked Keystore cipher. */
private class FakeBio : BioWrapper {
    private val key = ByteArray(32).also(SecureRandom()::nextBytes)
    override fun wrap(dek: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
        val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return nonce to c.doFinal(dek)
    }

    override fun unwrap(nonce: ByteArray, wrappedDek: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(wrappedDek)
    }
}

class VaultSessionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val small = Argon2Params(19 * 1024, 2, 1)
    private val password = "40718263"
    private var clock = 1_000_000L
    private val keyring = FakeKeyring()

    private fun session(dir: File = folder.root) = VaultSession(dir, keyring, small, small) { clock }

    /** First run up to a confirmed card. Returns the session and the card's code. */
    private fun onboarded(): Pair<VaultSession, String> {
        val s = session()
        s.createVault(password)
        val code = s.newCard()
        assertEquals(CardResult.Confirmed(bioDropped = false), s.confirmCard(code, password))
        return s to code
    }

    @Test
    fun `no vault at first, locked after creation`() {
        val s = session()
        assertEquals(Startup.NoVault, s.startup())
        s.createVault(password)
        assertTrue(s.isUnlocked)
        assertFalse(s.deviceBound)
        assertFalse(s.data().recoveryCodeConfirmed)
        val again = session()
        val locked = assertIs<Startup.Locked>(again.startup())
        assertFalse(locked.deviceBound)
        assertNull(locked.bioNonce)
        assertFalse(again.isUnlocked)
    }

    @Test
    fun `weak password is refused before anything is written`() {
        val s = session()
        assertFailsWith<IllegalStateException> { s.createVault("12345678") }
        assertEquals(Startup.NoVault, s.startup())
    }

    @Test
    fun `confirming the card ties the password to the phone and makes the card work`() {
        val (s, code) = onboarded()
        assertTrue(s.deviceBound)
        assertTrue(s.data().recoveryCodeConfirmed)
        assertEquals(code, s.data().recoveryCode)
        assertEquals(1, keyring.keys.size)
        s.lock()

        val later = session()
        assertTrue(assertIs<Startup.Locked>(later.startup()).deviceBound)
        assertIs<UnlockResult.Opened>(later.unlockWithPassword(password))
        later.lock()
        assertIs<UnlockResult.Opened>(later.unlockWithRecoveryCode(code))
    }

    @Test
    fun `the code made at creation is never the card code`() {
        val s = session()
        s.createVault(password)
        val hidden = s.data().recoveryCode
        val code = s.newCard()
        assertNotEquals(hidden, code)
        s.confirmCard(code, password)
        s.lock()
        assertEquals(UnlockResult.Wrong(0, 0), s.unlockWithRecoveryCode(hidden))
    }

    @Test
    fun `mistyped card changes nothing`() {
        val s = session()
        s.createVault(password)
        val code = s.newCard()
        val digits = code.replace("-", "")
        val slip = (if (digits[0] == '1') "2" else "1") + digits.substring(1)
        assertEquals(CardResult.Mismatch(checkDigitsOk = false), s.confirmCard(slip, password))
        assertEquals(CardResult.Mismatch(checkDigitsOk = false), s.confirmCard(digits.dropLast(4), password))
        assertEquals(CardResult.Mismatch(checkDigitsOk = true), s.confirmCard(RecoveryCode.generate(), password))
        assertFalse(s.deviceBound)
        assertFalse(s.data().recoveryCodeConfirmed)
        assertTrue(keyring.keys.isEmpty())
        // The same card can still be confirmed, typed without hyphens.
        assertIs<CardResult.Confirmed>(s.confirmCard(digits, password))
    }

    @Test
    fun `wrong password at card confirmation does not become the new password`() {
        val s = session()
        s.createVault(password)
        val code = s.newCard()
        assertEquals(CardResult.WrongPassword, s.confirmCard(code, "50829374"))
        assertFalse(s.deviceBound)
        assertTrue(keyring.keys.isEmpty())
        s.lock()
        assertIs<UnlockResult.Opened>(s.unlockWithPassword(password))
    }

    @Test
    fun `leaving in the middle of the card step keeps the vault usable and the next card is new`() {
        val s = session()
        s.createVault(password)
        val first = s.newCard()
        s.lock()
        assertIs<UnlockResult.Opened>(s.unlockWithPassword(password))
        assertFailsWith<IllegalStateException> { s.confirmCard(first, password) }
        val second = s.newCard()
        assertNotEquals(first, second)
        assertIs<CardResult.Confirmed>(s.confirmCard(second, password))
        s.lock()
        assertEquals(UnlockResult.Wrong(0, 0), s.unlockWithRecoveryCode(first))
        assertIs<UnlockResult.Opened>(s.unlockWithRecoveryCode(second))
    }

    @Test
    fun `key store failure while binding leaves the old vault and no stray key`() {
        val s = session()
        s.createVault(password)
        val code = s.newCard()
        keyring.failNextCreate = true
        assertFailsWith<IllegalStateException> { s.confirmCard(code, password) }
        assertTrue(keyring.keys.isEmpty())
        s.lock()
        assertIs<UnlockResult.Opened>(s.unlockWithPassword(password))
        assertFalse(s.deviceBound)
    }

    @Test
    fun `wrong passwords wait from the fifth, survive a restart and never delete`() {
        val (s, _) = onboarded()
        s.lock()
        repeat(4) { assertEquals(UnlockResult.Wrong(it + 1, 0), s.unlockWithPassword("50829374")) }
        assertEquals(UnlockResult.Wrong(5, 30_000), s.unlockWithPassword("50829374"))
        val restarted = session()
        assertIs<Startup.Locked>(restarted.startup())
        assertEquals(UnlockResult.MustWait(30_000), restarted.unlockWithPassword(password))
        clock += 29_999
        assertEquals(UnlockResult.MustWait(1), restarted.unlockWithPassword(password))
        clock += 1
        assertIs<UnlockResult.Opened>(restarted.unlockWithPassword(password))
        assertEquals(5, restarted.failureReport()?.count)
        restarted.acknowledgeFailures()
        assertNull(restarted.failureReport())
        assertEquals(0, restarted.waitRemainingMs())
    }

    @Test
    fun `recovery card works during a wait and clears it`() {
        val (s, code) = onboarded()
        s.lock()
        repeat(5) { s.unlockWithPassword("50829374") }
        assertTrue(s.waitRemainingMs() > 0)
        assertIs<UnlockResult.Opened>(s.unlockWithRecoveryCode(code))
        assertEquals(0, s.waitRemainingMs())
        assertEquals(5, s.failureReport()?.count)
    }

    @Test
    fun `lost device key is not a wrong password and the card leads to a new password`() {
        val (s, code) = onboarded()
        s.lock()
        keyring.keys.clear()
        repeat(6) { assertEquals(UnlockResult.DeviceKeyUnavailable, s.unlockWithPassword(password)) }
        assertEquals(0, s.waitRemainingMs())
        assertNull(s.failureReport())

        assertIs<UnlockResult.Opened>(s.unlockWithRecoveryCode(code))
        assertTrue(s.mustSetPassword)
        s.setPasswordAfterRecovery("60931847")
        assertFalse(s.mustSetPassword)
        assertTrue(s.deviceBound)
        assertEquals(1, keyring.keys.size)
        s.lock()
        assertEquals(UnlockResult.Wrong(1, 0), s.unlockWithPassword(password))
        assertIs<UnlockResult.Opened>(s.unlockWithPassword("60931847"))
        s.lock()
        assertIs<UnlockResult.Opened>(s.unlockWithRecoveryCode(code))
    }

    @Test
    fun `forgotten password with the device key present leaves one key afterwards`() {
        val (s, code) = onboarded()
        s.lock()
        s.unlockWithRecoveryCode(code)
        s.setPasswordAfterRecovery("60931847")
        assertEquals(1, keyring.keys.size)
        s.lock()
        assertIs<UnlockResult.Opened>(s.unlockWithPassword("60931847"))
    }

    @Test
    fun `locking forgets the recovery-card state`() {
        val (s, code) = onboarded()
        s.lock()
        s.unlockWithRecoveryCode(code)
        s.lock()
        assertFalse(s.mustSetPassword)
        assertFailsWith<IllegalStateException> { s.data() }
        assertIs<UnlockResult.Opened>(s.unlockWithPassword(password))
    }

    @Test
    fun `fingerprint slot opens the vault, is dropped by binding and can be removed`() {
        val s = session()
        s.createVault(password)
        val bio = FakeBio()
        s.setBio(bio)
        s.lock()
        assertIs<Startup.Locked>(s.startup()).bioNonce!!
        assertIs<UnlockResult.Opened>(s.unlockWithBio(bio))
        assertNull(session().unlockWithBio(FakeBio()))

        val code = s.newCard()
        assertEquals(CardResult.Confirmed(bioDropped = true), s.confirmCard(code, password))
        assertFalse(s.hasBioSlot)
        s.setBio(bio)
        s.lock()
        assertIs<UnlockResult.Opened>(s.unlockWithBio(bio))
        s.removeBio()
        s.lock()
        assertNull(assertIs<Startup.Locked>(s.startup()).bioNonce)
    }

    @Test
    fun `a second card on a bound vault replaces the first without the password`() {
        val (s, first) = onboarded()
        val second = s.newCard()
        assertEquals(CardResult.Confirmed(bioDropped = false), s.confirmCard(second, null))
        s.lock()
        assertEquals(UnlockResult.Wrong(0, 0), s.unlockWithRecoveryCode(first))
        assertIs<UnlockResult.Opened>(s.unlockWithRecoveryCode(second))
        s.lock()
        assertIs<UnlockResult.Opened>(s.unlockWithPassword(password))
    }

    private fun login(title: String, secret: String) = VaultItem(
        id = UUID.randomUUID(), kind = ItemKind.LOGIN, title = title, username = "user", password = secret,
        createdAt = Instant.EPOCH, modifiedAt = Instant.EPOCH,
    )

    @Test
    fun `items are saved, survive a lock and bump the data revision`() {
        val (s, _) = onboarded()
        val before = s.data().dataRevision
        val item = login("가짜은행", "Synthetic-1")
        s.saveItem(item)
        s.setFavorite(item.id, true)
        assertEquals(before + 2, s.data().dataRevision)
        s.lock()
        s.unlockWithPassword(password)
        val stored = s.data().items.single()
        assertEquals("가짜은행", stored.title)
        assertTrue(stored.favorite)
        assertEquals(Instant.ofEpochMilli(clock), stored.createdAt)
    }

    @Test
    fun `changing a password keeps the old one in the history`() {
        val (s, _) = onboarded()
        val item = login("가짜은행", "Synthetic-1")
        s.saveItem(item)
        clock += 5_000
        s.saveItem(item.copy(title = "가짜은행 2", password = "Synthetic-2"))
        val stored = s.data().items.single()
        assertEquals("가짜은행 2", stored.title)
        assertEquals("Synthetic-2", stored.password)
        assertEquals(listOf("Synthetic-1"), stored.history.map { it.password })
        assertEquals(Instant.ofEpochMilli(clock - 5_000), stored.createdAt)
        assertEquals(Instant.ofEpochMilli(clock), stored.modifiedAt)
        s.saveItem(stored.copy(notes = "메모"))
        assertEquals(1, s.data().items.single().history.size)
        val blank = login("가짜메모", "")
        s.saveItem(blank)
        s.saveItem(blank.copy(password = "Synthetic-3"))
        assertTrue(s.data().items.first { it.id == blank.id }.history.isEmpty())
    }

    @Test
    fun `trash keeps the item until it is restored`() {
        val (s, _) = onboarded()
        val item = login("가짜은행", "Synthetic-1")
        s.saveItem(item)
        s.moveToTrash(item.id)
        assertEquals(Instant.ofEpochMilli(clock), s.data().items.single().trashedAt)
        s.lock()
        s.unlockWithPassword(password)
        s.restoreFromTrash(item.id)
        assertNull(s.data().items.single().trashedAt)
        assertFailsWith<IllegalStateException> { s.moveToTrash(UUID.randomUUID()) }
        assertFailsWith<IllegalArgumentException> { s.saveItem(item.copy(title = "  ")) }
    }

    @Test
    fun `items survive card confirmation and a password reset by card`() {
        val s = session()
        s.createVault(password)
        s.saveItem(login("가짜은행", "Synthetic-1"))
        val code = s.newCard()
        s.confirmCard(code, password)
        assertEquals(1, s.data().items.size)
        s.lock()
        s.unlockWithRecoveryCode(code)
        s.setPasswordAfterRecovery("60931847")
        s.lock()
        s.unlockWithPassword("60931847")
        assertEquals("Synthetic-1", s.data().items.single().password)
    }

    @Test
    fun `a backup needs a confirmed card`() {
        val s = session()
        s.createVault(password)
        assertFailsWith<IllegalStateException> { s.prepareBackup() }
    }

    @Test
    fun `a prepared backup opens with the card and is noted without counting as a change`() {
        val (s, code) = onboarded()
        val kept = login("가짜은행", "Synthetic-1")
        val trashed = login("가짜상점", "Synthetic-2")
        s.saveItem(kept)
        s.saveItem(kept.copy(password = "Synthetic-1b", favorite = true))
        s.saveItem(trashed)
        s.moveToTrash(trashed.id)
        val revision = s.data().dataRevision
        val prepared = s.prepareBackup()
        val preview = KdbxBackup.read(prepared.file, code)
        assertEquals(revision, preview.dataRevision)
        assertEquals(1, preview.activeCount)
        assertEquals(1, preview.trashedCount)
        assertEquals(listOf("Synthetic-1"), preview.items.first { it.id == kept.id }.history.map { it.password })
        val data = s.data()
        assertEquals(revision, data.dataRevision)
        val attempt = data.backups.single()
        assertEquals(prepared.attemptId, attempt.attemptId)
        assertEquals(prepared.sha256, attempt.sha256)
        assertNull(attempt.savedAt)
        assertTrue(data.changedSinceBackup)
    }

    @Test
    fun `a backup saved while unlocked is recorded at once`() {
        val (s, _) = onboarded()
        s.saveItem(login("가짜은행", "Synthetic-1"))
        val prepared = s.prepareBackup()
        clock += 7_000
        s.recordBackupSaved(prepared.attemptId, "금고냥-백업.kdbx", readBackOk = true)
        val attempt = s.data().backups.single()
        assertEquals(Instant.ofEpochMilli(clock), attempt.savedAt)
        assertEquals("금고냥-백업.kdbx", attempt.locationName)
        assertEquals(true, attempt.readBackOk)
        assertFalse(s.data().changedSinceBackup)
        assertFalse(File(folder.root, "backup.pending").exists())
        s.saveItem(login("가짜상점", "Synthetic-2"))
        assertTrue(s.data().changedSinceBackup)
    }

    @Test
    fun `a backup that finishes after a lock is recorded at the next unlock`() {
        val (s, _) = onboarded()
        s.saveItem(login("가짜은행", "Synthetic-1"))
        val prepared = s.prepareBackup()
        s.lock()
        s.recordBackupSaved(prepared.attemptId, "a|b.kdbx", readBackOk = null)
        s.recordBackupSaved(UUID.randomUUID(), "남의 것.kdbx", readBackOk = true)
        assertTrue(File(folder.root, "backup.pending").exists())
        val again = session()
        again.unlockWithPassword(password)
        val attempt = again.data().backups.single()
        assertEquals("a|b.kdbx", attempt.locationName)
        assertNull(attempt.readBackOk)
        assertFalse(again.data().changedSinceBackup)
        assertFalse(File(folder.root, "backup.pending").exists())
    }

    @Test
    fun `a damaged pending record is ignored and does not block the unlock`() {
        val (s, _) = onboarded()
        s.prepareBackup()
        s.lock()
        File(folder.root, "backup.pending").writeText("not a record\nx|y|z|!!\n")
        assertIs<UnlockResult.Opened>(s.unlockWithPassword(password))
        assertNull(s.data().backups.single().savedAt)
        assertTrue(s.data().changedSinceBackup)
    }

    @Test
    fun `a backup restores onto a new phone with a new password and the same card`() {
        val (s, code) = onboarded()
        val kept = login("가짜은행", "Synthetic-1")
        val trashed = login("가짜상점", "Synthetic-2")
        s.saveItem(kept)
        s.saveItem(kept.copy(password = "Synthetic-1b"))
        s.saveItem(trashed)
        s.moveToTrash(trashed.id)
        val revision = s.data().dataRevision
        val oldId = s.vaultId.toList()
        val file = s.prepareBackup().file

        val newPhone = folder.newFolder("new-phone")
        val otherKeys = FakeKeyring()
        val fresh = VaultSession(newPhone, otherKeys, small, small) { clock }
        assertEquals(Startup.NoVault, fresh.startup())
        assertEquals(2, fresh.previewBackup(file, code).items.size)
        val wrong = RecoveryCode.generate()
        assertEquals(
            BackupFormatException.Reason.WRONG_CODE_OR_DAMAGED,
            assertFailsWith<BackupFormatException> { fresh.restoreFromBackup(file, wrong, "60931847") }.reason,
        )
        assertEquals(Startup.NoVault, fresh.startup())
        assertTrue(otherKeys.keys.isEmpty())

        fresh.restoreFromBackup(file, code, "60931847")
        assertTrue(fresh.deviceBound)
        assertEquals(oldId, fresh.vaultId.toList())
        assertEquals(1, otherKeys.keys.size)
        fresh.lock()
        val reopened = VaultSession(newPhone, otherKeys, small, small) { clock }
        assertTrue(assertIs<Startup.Locked>(reopened.startup()).deviceBound)
        assertIs<UnlockResult.Wrong>(reopened.unlockWithPassword(password))
        assertIs<UnlockResult.Opened>(reopened.unlockWithPassword("60931847"))
        val data = reopened.data()
        assertEquals(revision, data.dataRevision)
        assertTrue(data.recoveryCodeConfirmed)
        assertEquals("Synthetic-1b", data.items.first { it.id == kept.id }.password)
        assertEquals(listOf("Synthetic-1"), data.items.first { it.id == kept.id }.history.map { it.password })
        assertTrue(data.items.first { it.id == trashed.id }.trashedAt != null)
        reopened.lock()
        assertIs<UnlockResult.Opened>(reopened.unlockWithRecoveryCode(code))
        // With a vault already here, a restore keeps it as the archive (see the archive tests below).
        assertFalse(reopened.hasArchive)
    }

    @Test
    fun `a failed key store leaves no vault behind when restoring`() {
        val (s, code) = onboarded()
        val file = s.prepareBackup().file
        val newPhone = folder.newFolder("new-phone")
        val otherKeys = FakeKeyring().apply { failNextCreate = true }
        val fresh = VaultSession(newPhone, otherKeys, small, small) { clock }
        assertFailsWith<IllegalStateException> { fresh.restoreFromBackup(file, code, "60931847") }
        assertEquals(Startup.NoVault, fresh.startup())
    }

    @Test
    fun `unreadable files report damage and are left in place`() {
        val (s, _) = onboarded()
        s.lock()
        val files = folder.root.listFiles()!!.filter { it.name.endsWith(".pvmvault") }
        assertTrue(files.isNotEmpty())
        files.forEach { it.writeBytes(ByteArray(64)) }
        assertEquals(Startup.Damaged, session().startup())
        assertEquals(UnlockResult.Damaged, session().unlockWithPassword(password))
        assertEquals(0, AttemptThrottle.waitAfter(0))
        assertNull(session().failureReport())
        assertTrue(folder.root.listFiles()!!.isNotEmpty())
    }

    @Test
    fun `changing the password keeps items, the card and the fingerprint slot, and drops the old password`() {
        val (s, code) = onboarded()
        s.saveItem(login("Naver", "pw-1"))
        s.setBio(FakeBio())
        assertEquals(PasswordChange.Changed, s.changePassword(password, "58203917"))
        assertTrue(s.deviceBound)
        assertTrue(s.hasBioSlot)
        assertEquals(1, keyring.keys.size)
        s.lock()
        val later = session()
        later.startup()
        assertIs<UnlockResult.Wrong>(later.unlockWithPassword(password))
        clock += 60_000
        assertIs<UnlockResult.Opened>(later.unlockWithPassword("58203917"))
        assertEquals("pw-1", later.data().items.single().password)
        later.lock()
        assertIs<UnlockResult.Opened>(later.unlockWithRecoveryCode(code))
    }

    @Test
    fun `a wrong current password changes nothing and counts as a wrong entry`() {
        val (s, _) = onboarded()
        val before = File(folder.root, "vault.pvm").takeIf { it.exists() }?.readBytes()
        val result = assertIs<PasswordChange.Wrong>(s.changePassword("11223344", "58203917"))
        assertEquals(1, result.failuresInARow)
        if (before != null) assertTrue(before.contentEquals(File(folder.root, "vault.pvm").readBytes()))
        s.lock()
        val later = session()
        later.startup()
        assertIs<UnlockResult.Opened>(later.unlockWithPassword(password))
    }

    @Test
    fun `an unbound vault can change its password too`() {
        val s = session()
        s.createVault(password)
        assertEquals(PasswordChange.Changed, s.changePassword(password, "58203917"))
        assertFalse(s.deviceBound)
        assertTrue(keyring.keys.isEmpty())
        s.lock()
        val later = session()
        later.startup()
        assertIs<UnlockResult.Opened>(later.unlockWithPassword("58203917"))
    }
@Test
    fun `using an item is remembered without counting as a change`() {
        val (s, _) = onboarded()
        val item = login("Naver", "pw-1")
        s.saveItem(item)
        val revision = s.data().dataRevision
        clock += 5_000
        s.markUsed(item.id)
        assertEquals(revision, s.data().dataRevision)
        assertEquals(Instant.ofEpochMilli(clock), s.data().lastUsed[item.id])
        s.lock()
        val later = session()
        later.startup()
        assertIs<UnlockResult.Opened>(later.unlockWithPassword(password))
        assertEquals(Instant.ofEpochMilli(clock), later.data().lastUsed[item.id])
    }

    @Test
    fun `a version 1 body is still read`() {
        val data = com.hacknyang.pvm.domain.VaultData(3, RecoveryCode.generate(), true, listOf(login("Naver", "pw-1")))
        val v3 = com.hacknyang.pvm.domain.VaultDataCodec.encode(data)
        // The last 16 bytes of this body: the item's field count and empty two-step key (version 3),
        // the backup count, and the "last used" count (version 2). Each zero.
        val head = v3.copyOfRange(0, v3.size - 16)
        val v2 = (head + ByteArray(8)).also { it[0] = 0; it[1] = 2 }
        val v1 = (head + ByteArray(4)).also { it[0] = 0; it[1] = 1 }
        for (old in listOf(v1, v2)) {
            val read = com.hacknyang.pvm.domain.VaultDataCodec.decode(old)
            assertEquals(data.items, read.items)
            assertTrue(read.lastUsed.isEmpty())
        }
    }
    @Test
    fun `editing an item keeps changes to extra fields and the two-step key`() {
        val (s, _) = onboarded()
        val x = login("가짜은행", "Synthetic-1").copy(fields = listOf(com.hacknyang.pvm.domain.ItemField("유효기간", "12/30")))
        s.saveItem(x)
        val key = "otpauth://totp/Example:u?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
        s.saveItem(x.copy(fields = listOf(com.hacknyang.pvm.domain.ItemField("유효기간", "01/31")), totp = key))
        val stored = s.data().items.single { it.id == x.id }
        assertEquals("01/31", stored.fields.single().value)
        assertEquals(key, stored.totp)
    }

    // --- restore on a phone that already has a vault (spec 3.6, ADR-005) ---
    private val password2 = "51839264"
    private val password3 = "62947315"

    @Test
    fun `restoring over a vault keeps it, and reverting brings it back with its own password`() {
        val (s, code) = onboarded()
        val x = login("가짜은행", "Synthetic-1")
        s.saveItem(x)
        val backup = s.prepareBackup().file
        val y = login("가짜상점", "Synthetic-2")
        s.saveItem(y)
        s.lock()

        val r = session()
        assertIs<Startup.Locked>(r.startup())
        assertFalse(r.hasArchive)
        r.restoreFromBackup(backup, code, password2)
        assertTrue(r.hasArchive)
        assertEquals(listOf(x.id), r.data().items.map { it.id })
        r.lock()

        // The restored vault opens with the new password only.
        val a = session()
        a.startup()
        assertIs<UnlockResult.Wrong>(a.unlockWithPassword(password))
        assertIs<UnlockResult.Opened>(a.unlockWithPassword(password2))
        a.revertToArchive()
        assertFalse(a.isUnlocked)

        // The vault that came back opens with its old password and still holds both items.
        val b = session()
        b.startup()
        assertIs<UnlockResult.Opened>(b.unlockWithPassword(password))
        assertEquals(setOf(x.id, y.id), b.data().items.map { it.id }.toSet())
        assertTrue(b.hasArchive)
        // A key change here must not delete the key the archived (restored) vault needs.
        assertEquals(PasswordChange.Changed, b.changePassword(password, password3))
        b.revertToArchive()

        val c = session()
        c.startup()
        assertIs<UnlockResult.Opened>(c.unlockWithPassword(password2))
        assertEquals(listOf(x.id), c.data().items.map { it.id })
    }

    @Test
    fun `a second restore does not delete the kept vault without a separate yes`() {
        val (s, code) = onboarded()
        s.saveItem(login("가짜은행", "Synthetic-1"))
        val backup = s.prepareBackup().file
        s.lock()
        val r = session()
        r.startup()
        r.restoreFromBackup(backup, code, password2)
        val archived = folder.root.resolve("vault.archive.pvmvault").readBytes()
        r.lock()

        val again = session()
        again.startup()
        assertFailsWith<ArchiveWouldBeLostException> { again.restoreFromBackup(backup, code, password3) }
        assertContentEquals(archived, folder.root.resolve("vault.archive.pvmvault").readBytes())
        assertFalse(again.isUnlocked)
        again.restoreFromBackup(backup, code, password3, replaceArchive = true)
        assertTrue(again.isUnlocked)
        again.lock()
        // The archive is now the vault that was replaced by the second restore.
        again.startup()
        assertIs<UnlockResult.Opened>(again.unlockWithPassword(password3))
        again.revertToArchive()
        val back = session()
        back.startup()
        assertIs<UnlockResult.Opened>(back.unlockWithPassword(password2))
    }

    @Test
    fun `deleting the kept vault removes it and its keys`() {
        val (s, code) = onboarded()
        s.lock()
        // A backup of a different vault: made in another folder.
        val other = VaultSession(folder.newFolder(), keyring, small, small) { clock }
        other.createVault(password3)
        val card = other.newCard()
        other.confirmCard(card, password3)
        other.saveItem(login("다른금고", "Synthetic-9"))
        val backup = other.prepareBackup().file
        val otherId = other.vaultId
        other.lock()

        val r = session()
        r.startup()
        val keptId = assertIs<Startup.Locked>(r.startup()).vaultId
        r.restoreFromBackup(backup, card, password2)
        assertTrue(keyring.aliases(keptId).isNotEmpty())
        val gone = r.deleteArchive()
        assertContentEquals(keptId, gone)
        assertFalse(r.hasArchive)
        assertTrue(keyring.aliases(keptId).isEmpty())
        assertTrue(keyring.aliases(otherId).isNotEmpty())
        assertIs<UnlockResult.Opened>(session().also { it.startup() }.unlockWithPassword(password2))
        assertTrue(code.isNotEmpty())
    }
}