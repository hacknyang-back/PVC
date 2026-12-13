package com.hacknyang.pvm.domain

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.time.Instant
import java.util.UUID

/** The categories shown on the home screen. Codes are stored; never reuse one. */
enum class ItemKind(val code: Int) {
    LOGIN(1),
    LIFE(2),
    DEVICE(3),
    NOTE(4),
    CARD(5),
    IDENTITY(6),
    WIFI(7);

    companion object {
        fun fromCode(code: Int): ItemKind =
            entries.firstOrNull { it.code == code } ?: throw VaultDataException("unknown item kind")
    }
}

data class PasswordHistoryEntry(val password: String, val replacedAt: Instant)

data class VaultItem(
    val id: UUID,
    val kind: ItemKind,
    val title: String,
    val username: String = "",
    val password: String = "",
    val url: String = "",
    val notes: String = "",
    val favorite: Boolean = false,
    val createdAt: Instant,
    val modifiedAt: Instant,
    /** Newest first, at most [VaultData.MAX_HISTORY] entries. */
    val history: List<PasswordHistoryEntry> = emptyList(),
    /** Non-null while the item is in the trash. The trash is never emptied automatically. */
    val trashedAt: Instant? = null,
    /**
     * Named extra fields in order: the card number of a card, the network name of a Wi-Fi, or any
     * custom field a KeePass app added. Names are unique within an item.
     */
    val fields: List<ItemField> = emptyList(),
    /** Two-step sign-in key as an otpauth:// URI, as KeePassXC stores it; empty when none. */
    val totp: String = "",
)

/** One extra field. [secret] values are hidden on screen and protected in a backup. */
data class ItemField(val name: String, val value: String, val secret: Boolean = false)

/** A backup the app started while unlocked (ADR-004, step 1). */
data class BackupAttempt(
    val attemptId: UUID,
    val dataRevision: Long,
    val createdAt: Instant,
    val verifiedAt: Instant,
    val sha256: String,
    /** Filled in when the copy to the chosen location was confirmed. */
    val savedAt: Instant? = null,
    val locationName: String? = null,
    val readBackOk: Boolean? = null,
)

/** Everything inside the encrypted body of the vault file. */
data class VaultData(
    /** Increases only when items, trash or history change (ADR-003). */
    val dataRevision: Long,
    /** Canonical recovery code. Kept only here, under the DEK. */
    val recoveryCode: String,
    val recoveryCodeConfirmed: Boolean,
    val items: List<VaultItem>,
    val backups: List<BackupAttempt> = emptyList(),
    /**
     * When each item was last copied or opened on this phone, for the "recently used" order. Kept
     * only in this vault: never written to a backup, and changing it does not raise [dataRevision].
     */
    val lastUsed: Map<UUID, Instant> = emptyMap(),
) {
    /** Highest data revision whose backup was confirmed as saved. */
    val lastSavedBackupRevision: Long?
        get() = backups.filter { it.savedAt != null }.maxOfOrNull { it.dataRevision }

    val changedSinceBackup: Boolean
        get() = dataRevision > (lastSavedBackupRevision ?: -1)

    /** Applies an item change and bumps the data revision. Backup bookkeeping must not use this. */
    fun withItems(newItems: List<VaultItem>): VaultData = copy(dataRevision = dataRevision + 1, items = newItems)

    companion object {
        const val MAX_HISTORY = 10

        /** Replaces the password of an item, pushing the old one onto its history. */
        fun changePassword(item: VaultItem, newPassword: String, now: Instant): VaultItem {
            if (newPassword == item.password) return item
            // An empty password was never a password: nothing to keep.
            if (item.password.isEmpty()) return item.copy(password = newPassword, modifiedAt = now)
            val history = (listOf(PasswordHistoryEntry(item.password, now)) + item.history).take(MAX_HISTORY)
            return item.copy(password = newPassword, modifiedAt = now, history = history)
        }
    }
}

class VaultDataException(message: String) : Exception(message)

/** Binary encoding of the vault body. Versioned separately from the file container. */
object VaultDataCodec {
    /**
     * Version 2 adds the "last used" table at the end; version 3 adds extra fields and the
     * two-step key to each item. Older bodies are still read.
     */
    private const val BODY_VERSION = 3
    private const val MAX_FIELDS = 200
    private const val MAX_ITEMS = 100_000
    private const val MAX_STRING_BYTES = 4 * 1024 * 1024

    fun encode(data: VaultData): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply {
            writeShort(BODY_VERSION)
            writeLong(data.dataRevision)
            str(data.recoveryCode)
            writeBoolean(data.recoveryCodeConfirmed)
            writeInt(data.items.size)
            for (item in data.items) {
                uuid(item.id)
                writeByte(item.kind.code)
                str(item.title); str(item.username); str(item.password); str(item.url); str(item.notes)
                writeBoolean(item.favorite)
                instant(item.createdAt); instant(item.modifiedAt)
                writeInt(item.history.size)
                for (h in item.history) { str(h.password); instant(h.replacedAt) }
                optInstant(item.trashedAt)
                writeInt(item.fields.size)
                for (f in item.fields) { str(f.name); str(f.value); writeBoolean(f.secret) }
                str(item.totp)
            }
            writeInt(data.backups.size)
            for (b in data.backups) {
                uuid(b.attemptId)
                writeLong(b.dataRevision)
                instant(b.createdAt); instant(b.verifiedAt)
                str(b.sha256)
                optInstant(b.savedAt)
                writeBoolean(b.locationName != null); if (b.locationName != null) str(b.locationName)
                writeByte(when (b.readBackOk) { null -> 0; true -> 1; false -> 2 })
            }
            // Only entries for items that still exist.
            val ids = data.items.mapTo(HashSet()) { it.id }
            val used = data.lastUsed.filterKeys { it in ids }
            writeInt(used.size)
            for ((id, at) in used) { uuid(id); instant(at) }
        }
        return bytes.toByteArray()
    }

    @Throws(VaultDataException::class)
    fun decode(bytes: ByteArray): VaultData {
        try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            val version = input.readUnsignedShort()
            if (version !in 1..BODY_VERSION) throw VaultDataException("unsupported body version")
            val revision = input.readLong()
            val code = input.str()
            val confirmed = input.readBoolean()
            val items = List(input.count()) {
                VaultItem(
                    id = input.uuid(),
                    kind = ItemKind.fromCode(input.readUnsignedByte()),
                    title = input.str(), username = input.str(), password = input.str(),
                    url = input.str(), notes = input.str(),
                    favorite = input.readBoolean(),
                    createdAt = input.instant(), modifiedAt = input.instant(),
                    history = List(input.count()) { PasswordHistoryEntry(input.str(), input.instant()) },
                    trashedAt = input.optInstant(),
                ).let { item ->
                    if (version < 3) {
                        item
                    } else {
                        val n = input.readInt().also { if (it !in 0..MAX_FIELDS) throw VaultDataException("field count out of range") }
                        item.copy(fields = List(n) { ItemField(input.str(), input.str(), input.readBoolean()) }, totp = input.str())
                    }
                }
            }
            val backups = List(input.count()) {
                BackupAttempt(
                    attemptId = input.uuid(),
                    dataRevision = input.readLong(),
                    createdAt = input.instant(), verifiedAt = input.instant(),
                    sha256 = input.str(),
                    savedAt = input.optInstant(),
                    locationName = if (input.readBoolean()) input.str() else null,
                    readBackOk = when (input.readUnsignedByte()) { 0 -> null; 1 -> true; 2 -> false; else -> throw VaultDataException("bad flag") },
                )
            }
            val lastUsed = if (version >= 2) List(input.count()) { input.uuid() to input.instant() }.toMap() else emptyMap()
            if (input.available() != 0) throw VaultDataException("trailing bytes")
            return VaultData(revision, code, confirmed, items, backups, lastUsed)
        } catch (e: EOFException) {
            throw VaultDataException("truncated body")
        }
    }

    private fun DataOutputStream.str(s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        writeInt(b.size); write(b)
    }
    private fun DataOutputStream.uuid(u: UUID) { writeLong(u.mostSignificantBits); writeLong(u.leastSignificantBits) }
    private fun DataOutputStream.instant(i: Instant) { writeLong(i.epochSecond); writeInt(i.nano) }
    private fun DataOutputStream.optInstant(i: Instant?) { writeBoolean(i != null); if (i != null) instant(i) }

    private fun DataInputStream.count(): Int =
        readInt().also { if (it !in 0..MAX_ITEMS) throw VaultDataException("count out of range") }
    private fun DataInputStream.str(): String {
        val n = readInt()
        if (n < 0 || n > MAX_STRING_BYTES || n > available()) throw VaultDataException("string length out of range")
        return String(ByteArray(n).also(::readFully), Charsets.UTF_8)
    }
    private fun DataInputStream.uuid(): UUID = UUID(readLong(), readLong())
    private fun DataInputStream.instant(): Instant = Instant.ofEpochSecond(readLong(), readInt().toLong())
    private fun DataInputStream.optInstant(): Instant? = if (readBoolean()) instant() else null
}
