package com.hacknyang.pvm.vault

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Points in a save where a crash is injected by tests. Production uses [FaultHook.NONE]. */
enum class SaveStep {
    TEMP_PARTIALLY_WRITTEN,
    TEMP_SYNCED,
    PREVIOUS_PARTIALLY_WRITTEN,
    PREVIOUS_UPDATED,
    CURRENT_REPLACED,
    PREVIOUS_REFRESH_PARTIALLY_WRITTEN,
    PREVIOUS_REFRESHED,
    ARCHIVE_TEMP_PARTIALLY_WRITTEN,
    ARCHIVE_TEMP_SYNCED,
    ARCHIVE_REPLACED,
}

fun interface FaultHook {
    fun at(step: SaveStep)

    companion object {
        val NONE = FaultHook { }
    }
}

/** Neither the current file nor the previous good file can be used. Nothing is deleted. */
class NoUsableVaultException : Exception("no usable vault file")

/** A key change was written but could not be opened again. The previous state was restored. */
class KeyChangeVerificationException(cause: Throwable) : Exception("key change could not be verified", cause)

class OpenedVault(
    val vault: UnlockedVault,
    /** True when the current file was damaged and the previous good file was used instead. */
    val recoveredFromPrevious: Boolean,
)

/**
 * Owns the vault files in one directory: the current file, the previous good file, and quarantined
 * damaged files. All writes go through a temp file, fsync, and an atomic rename.
 * Callers serialize access; this class is not thread-safe.
 */
class VaultStore(private val dir: File, private val hook: FaultHook = FaultHook.NONE) {
    val current = File(dir, "vault.pvmvault")
    val previous = File(dir, "vault.prev.pvmvault")
    private val temp = File(dir, "vault.new")
    private val previousTemp = File(dir, "vault.prev.new")

    /** The vault that a restore replaced, kept as it was (its own password and card open it). At most one. */
    val archive = File(dir, "vault.archive.pvmvault")
    private val archiveTemp = File(dir, "vault.archive.new")

    fun exists(): Boolean = current.exists() || previous.exists()

    private fun parseOrNull(file: File): ParsedVault? {
        if (!file.isFile || file.length() > VaultFormat.MAX_FILE_SIZE) return null
        return try {
            VaultFormat.parse(file.readBytes())
        } catch (e: VaultFormatException) {
            null
        } catch (e: IOException) {
            null
        }
    }

    private fun writeSynced(target: File, bytes: ByteArray, partialStep: SaveStep) {
        FileOutputStream(target).use { out ->
            val half = bytes.size / 2
            out.write(bytes, 0, half)
            hook.at(partialStep)
            out.write(bytes, half, bytes.size - half)
            out.flush()
            out.fd.sync()
        }
    }

    private fun atomicMove(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Makes [previous] an exact copy of [bytes] through its own temp file. */
    private fun writePrevious(bytes: ByteArray, partialStep: SaveStep, doneStep: SaveStep) {
        writeSynced(previousTemp, bytes, partialStep)
        atomicMove(previousTemp, previous)
        hook.at(doneStep)
    }

    /** Moves a damaged file aside. Damaged files are kept for the user, never deleted here. */
    private fun quarantine(file: File) {
        if (!file.exists()) return
        var n = 0
        var target: File
        do {
            target = File(dir, "vault.corrupt-${n++}")
        } while (target.exists())
        atomicMove(file, target)
    }

    fun quarantinedFiles(): List<File> =
        dir.listFiles { f -> f.name.startsWith("vault.corrupt-") }?.sortedBy { it.name } ?: emptyList()

    /**
     * Ordinary save. The file revision in [fileBytes] must already be incremented by the caller.
     * "Saved" may be shown only after this returns.
     */
    fun commit(fileBytes: ByteArray) {
        VaultFormat.parse(fileBytes) // never write something we could not read back
        dir.mkdirs()
        writeSynced(temp, fileBytes, SaveStep.TEMP_PARTIALLY_WRITTEN)
        hook.at(SaveStep.TEMP_SYNCED)
        // Keep the last good state before replacing it. A damaged current file must not
        // overwrite a good previous file.
        if (parseOrNull(current) != null) {
            writePrevious(current.readBytes(), SaveStep.PREVIOUS_PARTIALLY_WRITTEN, SaveStep.PREVIOUS_UPDATED)
        }
        atomicMove(temp, current)
        hook.at(SaveStep.CURRENT_REPLACED)
    }

    /**
     * Save after a key change. After the new file is in place it is read back and [verify] must open
     * it with the new secret. Then the previous good file becomes a copy of the new file, so that no
     * internal copy stays openable with the old secret. If verification fails the old state returns.
     */
    @Throws(KeyChangeVerificationException::class)
    fun commitKeyChange(fileBytes: ByteArray, verify: (ParsedVault) -> Unit) {
        commit(fileBytes)
        try {
            val reread = VaultFormat.parse(current.readBytes())
            verify(reread)
        } catch (e: Exception) {
            quarantine(current)
            if (parseOrNull(previous) != null) {
                Files.copy(previous.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING)
                atomicMove(temp, current)
            }
            throw KeyChangeVerificationException(e)
        }
        writePrevious(fileBytes, SaveStep.PREVIOUS_REFRESH_PARTIALLY_WRITTEN, SaveStep.PREVIOUS_REFRESHED)
    }

    /**
     * Startup check before unlock: makes sure a structurally sound file is in place, falls back to
     * the previous good file when the current one is damaged, and removes leftover temp files.
     * Returns true when the fallback was used.
     */
    @Throws(NoUsableVaultException::class)
    fun startupCheck(): Boolean {
        var fellBack = false
        if (parseOrNull(current) == null) {
            if (parseOrNull(previous) == null) throw NoUsableVaultException()
            quarantine(current)
            Files.copy(previous.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            atomicMove(temp, current)
            fellBack = true
        }
        finishInterruptedArchiveSwap()
        // Temp files are removed only after a good file is confirmed.
        temp.delete()
        previousTemp.delete()
        return fellBack
    }

    /**
     * Unlocks through [unlock], which is given the parsed file and applies the user's secret.
     * A wrong secret is rethrown as is. A body that fails authentication with a correct key means
     * damage: the current file is quarantined and the previous good file is tried.
     */
    @Throws(NoUsableVaultException::class, WrongSecretException::class, VaultCorruptException::class)
    fun open(unlock: (ParsedVault) -> UnlockedVault): OpenedVault {
        var fellBack = startupCheck()
        val parsed = VaultFormat.parse(current.readBytes())
        val vault = try {
            unlock(parsed)
        } catch (e: VaultCorruptException) {
            val older = parseOrNull(previous) ?: throw e
            val recovered = unlock(older)
            quarantine(current)
            Files.copy(previous.toPath(), temp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            atomicMove(temp, current)
            fellBack = true
            recovered
        }
        if (!fellBack) finishInterruptedKeyChange(parsed)
        return OpenedVault(vault, fellBack)
    }

    fun hasArchive(): Boolean = parseOrNull(archive) != null

    /**
     * Puts [fileBytes] in place as the current vault and keeps the vault that was current, byte for
     * byte, as the archive. An archive that was there is replaced only at the very end, after the new
     * file was opened again by [verify] (ADR-005). If [verify] fails, the old current file returns.
     *
     * Order: the old current file goes to its own temp file first. Whether the swap happened is then
     * told at startup by comparing that temp file with the current file (see [finishInterruptedArchiveSwap]).
     */
    @Throws(KeyChangeVerificationException::class)
    fun replaceKeepingArchive(fileBytes: ByteArray, verify: (ParsedVault) -> Unit) {
        VaultFormat.parse(fileBytes)
        val old = current.readBytes()
        VaultFormat.parse(old) // only a readable vault is archived
        writeSynced(archiveTemp, old, SaveStep.ARCHIVE_TEMP_PARTIALLY_WRITTEN)
        hook.at(SaveStep.ARCHIVE_TEMP_SYNCED)
        writeSynced(temp, fileBytes, SaveStep.TEMP_PARTIALLY_WRITTEN)
        hook.at(SaveStep.TEMP_SYNCED)
        atomicMove(temp, current)
        hook.at(SaveStep.CURRENT_REPLACED)
        try {
            verify(VaultFormat.parse(current.readBytes()))
        } catch (e: Exception) {
            writeSynced(temp, old, SaveStep.TEMP_PARTIALLY_WRITTEN)
            atomicMove(temp, current)
            archiveTemp.delete()
            throw KeyChangeVerificationException(e)
        }
        // The previous good file of the old vault must not stay behind as a fallback of the new one.
        writePrevious(fileBytes, SaveStep.PREVIOUS_REFRESH_PARTIALLY_WRITTEN, SaveStep.PREVIOUS_REFRESHED)
        atomicMove(archiveTemp, archive)
        hook.at(SaveStep.ARCHIVE_REPLACED)
    }

    /** Removes the archive. Only on the owner's separate confirmation (spec 3.6). */
    fun deleteArchive() {
        archive.delete()
        archiveTemp.delete()
    }

    /**
     * A swap of [replaceKeepingArchive] stopped by a crash. A temp archive that is unreadable or equal
     * to the current file means the current file was not replaced yet: nothing happened. Otherwise
     * the current file was replaced and the swap is finished.
     */
    private fun finishInterruptedArchiveSwap() {
        if (!archiveTemp.exists()) return
        val pending = parseOrNull(archiveTemp)
        val now = current.readBytes()
        if (pending == null || archiveTemp.readBytes().contentEquals(now)) {
            archiveTemp.delete()
            return
        }
        writePrevious(now, SaveStep.PREVIOUS_REFRESH_PARTIALLY_WRITTEN, SaveStep.PREVIOUS_REFRESHED)
        atomicMove(archiveTemp, archive)
    }

    /**
     * If a key change was interrupted after the new file went in but before the previous file was
     * refreshed, the previous file still opens with the old secret. Close that window now that the
     * current file has been opened successfully.
     */
    private fun finishInterruptedKeyChange(currentParsed: ParsedVault) {
        val older = parseOrNull(previous) ?: return
        val a = currentParsed.header.slots
        val b = older.header.slots
        val sameSlots = a.size == b.size && a.indices.all { a[it].sameBytes(b[it]) }
        if (!sameSlots) {
            writePrevious(
                current.readBytes(),
                SaveStep.PREVIOUS_REFRESH_PARTIALLY_WRITTEN,
                SaveStep.PREVIOUS_REFRESHED,
            )
        }
    }
}
