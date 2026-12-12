package com.hacknyang.pvm.vault

import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** DAT: atomic save, crash injection at every save step, previous good file, temp file cleanup. */
class VaultStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Crash : RuntimeException("injected crash")

    private fun crashAt(step: SaveStep) = FaultHook { if (it == step) throw Crash() }

    private fun pwOpen(password: ByteArray = PW): (ParsedVault) -> UnlockedVault =
        { VaultCrypto.openWithSecret(it, SlotType.PW, password) }

    private fun leftovers(dir: File): List<String> =
        dir.list()!!.filter { it.endsWith(".new") }

    private val ordinarySteps = listOf(
        SaveStep.TEMP_PARTIALLY_WRITTEN,
        SaveStep.TEMP_SYNCED,
        SaveStep.PREVIOUS_PARTIALLY_WRITTEN,
        SaveStep.PREVIOUS_UPDATED,
        SaveStep.CURRENT_REPLACED,
    )

    @Test
    fun savesAndReopens() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        assertFalse(store.exists())
        val v1 = newVault("one")
        store.commit(v1.fileBytes)
        store.commit(VaultCrypto.save(v1.state, "two".toByteArray()).fileBytes)

        val opened = VaultStore(dir).open(pwOpen())
        assertContentEquals("two".toByteArray(), opened.vault.body)
        assertFalse(opened.recoveredFromPrevious)
        // The previous good file holds the state before the last save.
        assertContentEquals("one".toByteArray(), pwOpen()(VaultFormat.parse(store.previous.readBytes())).body)
    }

    @Test
    fun crashAtEveryStepOfAnOrdinarySave_leavesAVaultThatOpens() {
        for (step in ordinarySteps) {
            val dir = tmp.newFolder()
            val v1 = newVault("one")
            val v2 = VaultCrypto.save(v1.state, "two".toByteArray())
            val v3 = VaultCrypto.save(v2.state, "three".toByteArray())
            VaultStore(dir).apply { commit(v1.fileBytes); commit(v2.fileBytes) }

            assertFailsWith<Crash>("$step") { VaultStore(dir, crashAt(step)).commit(v3.fileBytes) }

            // "Process restart": a new store on the same directory.
            val opened = VaultStore(dir).open(pwOpen())
            val body = String(opened.vault.body)
            val expected = if (step == SaveStep.CURRENT_REPLACED) "three" else "two"
            assertEquals(expected, body, "after crash at $step")
            assertFalse(opened.recoveredFromPrevious, "$step")
            assertEquals(emptyList(), leftovers(dir), "temp files after crash at $step")

            // And the vault keeps working: the next save succeeds and is read back.
            val store = VaultStore(dir)
            store.commit(VaultCrypto.save(opened.vault, "four".toByteArray()).fileBytes)
            assertEquals("four", String(VaultStore(dir).open(pwOpen()).vault.body))
        }
    }

    @Test
    fun crashDuringTheVeryFirstSave_neverLeavesAHalfWrittenVault() {
        for (step in listOf(SaveStep.TEMP_PARTIALLY_WRITTEN, SaveStep.TEMP_SYNCED)) {
            val dir = tmp.newFolder()
            assertFailsWith<Crash> { VaultStore(dir, crashAt(step)).commit(newVault().fileBytes) }
            val store = VaultStore(dir)
            assertFalse(store.current.exists())
            assertFailsWith<NoUsableVaultException> { store.startupCheck() }
        }
    }

    @Test
    fun damagedCurrentFile_fallsBackToPrevious_andKeepsTheDamagedFile() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        store.commit(v1.fileBytes)
        store.commit(VaultCrypto.save(v1.state, "two".toByteArray()).fileBytes)

        // Accidental damage: bit rot in the middle, and separately a truncated file.
        for (damage in listOf<(ByteArray) -> ByteArray>(
            { b -> b.copyOf().also { it[b.size / 2] = (it[b.size / 2].toInt() xor 0x10).toByte() } },
            { b -> b.copyOf(b.size / 3) },
            { ByteArray(0) },
        )) {
            val good = store.current.readBytes()
            store.current.writeBytes(damage(good))
            val before = store.quarantinedFiles().size

            val opened = VaultStore(dir).open(pwOpen())
            assertTrue(opened.recoveredFromPrevious)
            assertEquals("one", String(opened.vault.body))
            assertEquals(before + 1, store.quarantinedFiles().size, "damaged file must be kept, not deleted")

            // Put the two-revision state back for the next round.
            store.commit(VaultCrypto.save(opened.vault, "two".toByteArray()).fileBytes)
        }
    }

    @Test
    fun bodyDamageThatPassesTheChecksum_isCaughtByAuthentication_andFallsBack() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        store.commit(v1.fileBytes)
        store.commit(VaultCrypto.save(v1.state, "two".toByteArray()).fileBytes)
        val bytes = store.current.readBytes()
        val i = bytes.size - VaultFormat.CHECKSUM_LENGTH - 20
        store.current.writeBytes(withFixedChecksum(bytes.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }))

        val opened = VaultStore(dir).open(pwOpen())
        assertTrue(opened.recoveredFromPrevious)
        assertEquals("one", String(opened.vault.body))
        assertEquals(1, store.quarantinedFiles().size)
    }

    @Test
    fun bothFilesDamaged_reportsNoUsableVault_andDeletesNothing() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        store.commit(v1.fileBytes)
        store.commit(VaultCrypto.save(v1.state, "two".toByteArray()).fileBytes)
        store.current.writeBytes(ByteArray(10))
        store.previous.writeBytes(ByteArray(10))
        assertFailsWith<NoUsableVaultException> { VaultStore(dir).open(pwOpen()) }
        assertTrue(store.current.exists() && store.previous.exists())
    }

    @Test
    fun wrongPasswordIsNotTreatedAsDamage() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        store.commit(v1.fileBytes)
        store.commit(VaultCrypto.save(v1.state, "two".toByteArray()).fileBytes)
        assertFailsWith<WrongSecretException> { VaultStore(dir).open(pwOpen("00000001".toByteArray())) }
        assertEquals(0, store.quarantinedFiles().size)
        assertEquals("two", String(VaultStore(dir).open(pwOpen()).vault.body))
    }

    @Test
    fun aDamagedCurrentFileNeverOverwritesAGoodPreviousFile() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        val v2 = VaultCrypto.save(v1.state, "two".toByteArray())
        store.commit(v1.fileBytes)
        store.commit(v2.fileBytes)
        store.current.writeBytes(ByteArray(50))
        // A save arrives while the current file is damaged (no startup check ran in between).
        store.commit(VaultCrypto.save(v2.state, "three".toByteArray()).fileBytes)
        assertEquals("one", String(pwOpen()(VaultFormat.parse(store.previous.readBytes())).body))
        assertEquals("three", String(VaultStore(dir).open(pwOpen()).vault.body))
    }

    // --- key changes (2.5) and the previous good file ---

    private val newPw = "59302817".toByteArray()

    @Test
    fun keyChange_replacesPreviousFile_soTheOldPasswordOpensNothing() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        val v2 = VaultCrypto.save(v1.state, "two".toByteArray())
        store.commit(v1.fileBytes)
        store.commit(v2.fileBytes)

        val changed = VaultCrypto.changePassword(v2.state, newPw, TEST_PARAMS)
        store.commitKeyChange(changed.fileBytes) { VaultCrypto.openWithSecret(it, SlotType.PW, newPw) }

        assertContentEquals(store.current.readBytes(), store.previous.readBytes())
        for (file in listOf(store.current, store.previous)) {
            val parsed = VaultFormat.parse(file.readBytes())
            assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, PW) }
            assertEquals("two", String(VaultCrypto.openWithSecret(parsed, SlotType.PW, newPw).body))
        }
        assertEquals(emptyList(), leftovers(dir))
    }

    @Test
    fun dekRotationAndCardReplacement_alsoReplaceThePreviousFile() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        store.commit(v1.fileBytes)
        val newRk = "1111-2222-3333-4444-5555-6666-7777-8888-9999-0000-1234".toByteArray()

        val replaced = VaultCrypto.replaceRecoveryCode(v1.state, newRk, "one".toByteArray(), TEST_PARAMS)
        store.commitKeyChange(replaced.fileBytes) { VaultCrypto.openWithSecret(it, SlotType.RK, newRk) }
        assertFailsWith<WrongSecretException> {
            VaultCrypto.openWithSecret(VaultFormat.parse(store.previous.readBytes()), SlotType.RK, RK)
        }

        val rotated = VaultCrypto.rotateDek(replaced.state, newPw, newRk, "one".toByteArray(), TEST_PARAMS, TEST_PARAMS)
        store.commitKeyChange(rotated.fileBytes) { VaultCrypto.openWithSecret(it, SlotType.PW, newPw) }
        assertContentEquals(store.current.readBytes(), store.previous.readBytes())
        val prev = VaultFormat.parse(store.previous.readBytes())
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(prev, SlotType.PW, PW) }
        assertEquals("one", String(VaultCrypto.openWithSecret(prev, SlotType.PW, newPw).body))
    }

    @Test
    fun crashAtEveryStepOfAKeyChange_leavesAVaultThatOpensWithOldOrNewPassword() {
        for (step in SaveStep.entries.filter { !it.name.startsWith("ARCHIVE_") }) {
            val dir = tmp.newFolder()
            val v1 = newVault("one")
            val v2 = VaultCrypto.save(v1.state, "two".toByteArray())
            VaultStore(dir).apply { commit(v1.fileBytes); commit(v2.fileBytes) }
            val changed = VaultCrypto.changePassword(v2.state, newPw, TEST_PARAMS)

            assertFailsWith<Crash>("$step") {
                VaultStore(dir, crashAt(step)).commitKeyChange(changed.fileBytes) {
                    VaultCrypto.openWithSecret(it, SlotType.PW, newPw)
                }
            }

            val changeLanded = step >= SaveStep.CURRENT_REPLACED
            val store = VaultStore(dir)
            val opened = store.open(pwOpen(if (changeLanded) newPw else PW))
            assertEquals("two", String(opened.vault.body), "after crash at $step")
            assertEquals(emptyList(), leftovers(dir), "temp files after crash at $step")
            if (changeLanded) {
                // The interrupted change is completed on this first successful open: no file is
                // left that the old password opens.
                assertContentEquals(store.current.readBytes(), store.previous.readBytes(), "$step")
                assertFailsWith<WrongSecretException> { VaultStore(dir).open(pwOpen(PW)) }
            } else {
                assertFailsWith<WrongSecretException> { VaultStore(dir).open(pwOpen(newPw)) }
            }
        }
    }

    @Test
    fun keyChangeThatCannotBeVerified_isRolledBack() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        val v1 = newVault("one")
        val v2 = VaultCrypto.save(v1.state, "two".toByteArray())
        store.commit(v1.fileBytes)
        store.commit(v2.fileBytes)
        val changed = VaultCrypto.changePassword(v2.state, newPw, TEST_PARAMS)

        assertFailsWith<KeyChangeVerificationException> {
            store.commitKeyChange(changed.fileBytes) { throw WrongSecretException() }
        }
        // Latest data, old password, and the unverifiable file is kept aside.
        assertEquals("two", String(VaultStore(dir).open(pwOpen()).vault.body))
        assertEquals(1, store.quarantinedFiles().size)
    }

    @Test
    fun startupCheckRemovesLeftoverTempFilesOnlyWhenAGoodFileExists() {
        val dir = tmp.newFolder()
        val store = VaultStore(dir)
        store.commit(newVault().fileBytes)
        File(dir, "vault.new").writeBytes(ByteArray(100))
        File(dir, "vault.prev.new").writeBytes(ByteArray(100))
        assertFalse(store.startupCheck())
        assertEquals(emptyList(), leftovers(dir))

        // With no good file the leftovers are left alone for inspection.
        val empty = tmp.newFolder()
        File(empty, "vault.new").writeBytes(ByteArray(100))
        assertFailsWith<NoUsableVaultException> { VaultStore(empty).startupCheck() }
        assertTrue(File(empty, "vault.new").exists())
    }
    // --- archive (restore over an existing vault, spec 3.6) ---

    private val archiveSteps = listOf(
        SaveStep.ARCHIVE_TEMP_PARTIALLY_WRITTEN,
        SaveStep.ARCHIVE_TEMP_SYNCED,
        SaveStep.TEMP_PARTIALLY_WRITTEN,
        SaveStep.TEMP_SYNCED,
        SaveStep.CURRENT_REPLACED,
        SaveStep.PREVIOUS_REFRESH_PARTIALLY_WRITTEN,
        SaveStep.PREVIOUS_REFRESHED,
        SaveStep.ARCHIVE_REPLACED,
    )

    @Test
    fun replaceKeepingArchive_keepsTheOldVaultByteForByte() {
        val dir = tmp.newFolder()
        val old = newVault("old")
        VaultStore(dir).commit(old.fileBytes)
        val store = VaultStore(dir)
        val fresh = newVault("fresh")
        store.replaceKeepingArchive(fresh.fileBytes) { pwOpen()(it) }
        assertTrue(store.hasArchive())
        assertContentEquals(old.fileBytes, store.archive.readBytes())
        assertEquals("fresh", String(VaultStore(dir).open(pwOpen()).vault.body))
        // The old vault is not left behind as the fallback of the new one.
        assertContentEquals(fresh.fileBytes, store.previous.readBytes())
        assertEquals(emptyList(), leftovers(dir))
    }

    @Test
    fun crashAtEveryStepOfAnArchiveSwap_endsEitherBeforeOrAfterAndLosesNothing() {
        for (step in archiveSteps) {
            val dir = tmp.newFolder()
            val earlier = newVault("earlier")
            val old = newVault("old")
            val fresh = newVault("fresh")
            VaultStore(dir).apply {
                commit(earlier.fileBytes)
                replaceKeepingArchive(old.fileBytes) { }
            }
            assertFailsWith<Crash>("$step") { VaultStore(dir, crashAt(step)).replaceKeepingArchive(fresh.fileBytes) { } }

            val store = VaultStore(dir)
            store.startupCheck()
            val body = String(store.open(pwOpen()).vault.body)
            val replaced = step in listOf(SaveStep.CURRENT_REPLACED, SaveStep.PREVIOUS_REFRESH_PARTIALLY_WRITTEN, SaveStep.PREVIOUS_REFRESHED, SaveStep.ARCHIVE_REPLACED)
            if (replaced) {
                assertEquals("fresh", body, "$step")
                assertContentEquals(old.fileBytes, store.archive.readBytes(), "$step")
                assertContentEquals(fresh.fileBytes, store.previous.readBytes(), "$step")
            } else {
                assertEquals("old", body, "$step")
                assertContentEquals(earlier.fileBytes, store.archive.readBytes(), "$step")
            }
            assertEquals(emptyList(), leftovers(dir), "temp files after crash at $step")
        }
    }

    @Test
    fun failedVerification_putsTheOldVaultBackAndKeepsTheOldArchive() {
        val dir = tmp.newFolder()
        val earlier = newVault("earlier")
        val old = newVault("old")
        VaultStore(dir).apply {
            commit(earlier.fileBytes)
            replaceKeepingArchive(old.fileBytes) { }
        }
        val store = VaultStore(dir)
        assertFailsWith<KeyChangeVerificationException> { store.replaceKeepingArchive(newVault("fresh").fileBytes) { throw IllegalStateException() } }
        assertEquals("old", String(VaultStore(dir).open(pwOpen()).vault.body))
        assertContentEquals(earlier.fileBytes, store.archive.readBytes())
        assertEquals(emptyList(), leftovers(dir))
    }
}