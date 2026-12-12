package com.hacknyang.pvm.vault

import com.hacknyang.pvm.crypto.Aead
import com.hacknyang.pvm.crypto.Argon2Params
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** The file is structurally invalid or outside the parser limits. The file must not be deleted. */
class VaultFormatException(message: String) : Exception(message)

enum class SlotType(val code: Int, val label: String) {
    PW(1, "pw"),
    RK(2, "rk"),
    BIO(3, "bio");

    companion object {
        fun fromCode(code: Int): SlotType =
            entries.firstOrNull { it.code == code } ?: throw VaultFormatException("unknown slot type")
    }
}

class Slot(
    val type: SlotType,
    salt: ByteArray,
    val params: Argon2Params?,
    nonce: ByteArray,
    wrappedDek: ByteArray,
    /** pw slot only: the KEK also depends on a key held by this device's secure hardware (ADR-016). */
    val deviceBound: Boolean = false,
) {
    init {
        require(!deviceBound || type == SlotType.PW) { "only the pw slot can be device bound" }
    }

    val kdfId: Int
        get() = when {
            params == null -> VaultFormat.KDF_NONE
            deviceBound -> VaultFormat.KDF_ARGON2ID_DEVICE
            else -> VaultFormat.KDF_ARGON2ID
        }

    val salt: ByteArray = salt.copyOf()
    val nonce: ByteArray = nonce.copyOf()
    val wrappedDek: ByteArray = wrappedDek.copyOf()

    fun sameBytes(other: Slot): Boolean =
        type == other.type && params == other.params && deviceBound == other.deviceBound && salt.contentEquals(other.salt) &&
            nonce.contentEquals(other.nonce) && wrappedDek.contentEquals(other.wrappedDek)
}

class VaultHeader(
    val formatVersion: Int,
    vaultId: ByteArray,
    val fileRevision: Long,
    val slots: List<Slot>,
    /** Identifies every algorithm that is not chosen per slot (ADR-018). */
    val cipherSuite: Int = VaultFormat.SUITE_AES256GCM_HKDFSHA256,
) {
    val vaultId: ByteArray = vaultId.copyOf()

    fun slot(type: SlotType): Slot? = slots.firstOrNull { it.type == type }

    /** The exact bytes that are authenticated as AAD of the body. */
    fun encode(): ByteArray {
        val fields = ByteArrayOutputStream()
        DataOutputStream(fields).apply {
            writeByte(cipherSuite)
            write(vaultId)
            writeLong(fileRevision)
            writeByte(slots.size)
            for (slot in slots) {
                writeByte(slot.type.code)
                writeByte(slot.kdfId)
                writeByte(slot.salt.size)
                write(slot.salt)
                writeInt(slot.params?.memoryKiB ?: 0)
                writeInt(slot.params?.iterations ?: 0)
                writeByte(slot.params?.parallelism ?: 0)
                write(slot.nonce)
                write(slot.wrappedDek)
            }
        }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write(VaultFormat.MAGIC)
            writeShort(formatVersion)
            writeInt(VaultFormat.PREFIX_LENGTH + fields.size())
            write(fields.toByteArray())
        }
        return out.toByteArray()
    }
}

class ParsedVault(
    val header: VaultHeader,
    val headerBytes: ByteArray,
    val bodyNonce: ByteArray,
    val bodyCiphertext: ByteArray,
)

object VaultFormat {
    val MAGIC: ByteArray = "PVMVAULT".toByteArray(Charsets.US_ASCII)
    const val FORMAT_VERSION = 1
    const val PREFIX_LENGTH = 8 + 2 + 4
    const val VAULT_ID_LENGTH = 16
    const val SALT_LENGTH = 16
    const val WRAPPED_DEK_LENGTH = Aead.KEY_LENGTH + Aead.TAG_LENGTH
    const val CHECKSUM_LENGTH = 32
    const val KDF_NONE = 0
    const val KDF_ARGON2ID = 1

    /** Argon2id, then mixed with an HMAC from a non-exportable device key. pw slot only. */
    const val KDF_ARGON2ID_DEVICE = 2

    /**
     * Suite 1: AES-256-GCM for the body and for slot wrapping, HKDF-SHA256 for key separation,
     * SHA-256 trailer. Any other value is refused; there is no fallback to a weaker suite.
     */
    const val SUITE_AES256GCM_HKDFSHA256 = 1

    // Parser limits (ARCHITECTURE.md section 4).
    const val MAX_FILE_SIZE = 64 * 1024 * 1024
    const val MAX_SLOTS = 3
    const val MIN_MEMORY_KIB = 19 * 1024
    const val MAX_MEMORY_KIB = 256 * 1024
    const val MIN_ITERATIONS = 2
    const val MAX_ITERATIONS = 10
    const val MIN_PARALLELISM = 1
    const val MAX_PARALLELISM = 4

    fun checkParams(params: Argon2Params) {
        if (params.memoryKiB !in MIN_MEMORY_KIB..MAX_MEMORY_KIB) throw VaultFormatException("KDF memory out of range")
        if (params.iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw VaultFormatException("KDF iterations out of range")
        if (params.parallelism !in MIN_PARALLELISM..MAX_PARALLELISM) throw VaultFormatException("KDF parallelism out of range")
    }

    fun encode(header: VaultHeader, bodyNonce: ByteArray, bodyCiphertext: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write(header.encode())
            write(bodyNonce)
            writeInt(bodyCiphertext.size)
            write(bodyCiphertext)
        }
        // Trailer: detects accidental damage before unlock. It is not a security control;
        // tampering is caught by the AEAD tags.
        out.write(MessageDigest.getInstance("SHA-256").digest(out.toByteArray()))
        return out.toByteArray()
    }

    @Throws(VaultFormatException::class)
    fun parse(bytes: ByteArray): ParsedVault {
        if (bytes.size > MAX_FILE_SIZE) throw VaultFormatException("file too large")
        if (bytes.size < PREFIX_LENGTH + CHECKSUM_LENGTH) throw VaultFormatException("truncated file")
        val contentLength = bytes.size - CHECKSUM_LENGTH
        val digest = MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, contentLength) }.digest()
        if (!digest.contentEquals(bytes.copyOfRange(contentLength, bytes.size))) throw VaultFormatException("checksum mismatch")
        try {
            val buf = ByteBuffer.wrap(bytes, 0, contentLength)
            val magic = ByteArray(MAGIC.size).also(buf::get)
            if (!magic.contentEquals(MAGIC)) throw VaultFormatException("bad magic")
            val version = buf.short.toInt() and 0xFFFF
            if (version != FORMAT_VERSION) throw VaultFormatException("unsupported format version")
            val headerLength = buf.int
            if (headerLength < PREFIX_LENGTH || headerLength > contentLength) throw VaultFormatException("bad header length")

            val cipherSuite = buf.get().toInt() and 0xFF
            if (cipherSuite != SUITE_AES256GCM_HKDFSHA256) throw VaultFormatException("unsupported cipher suite")
            val vaultId = ByteArray(VAULT_ID_LENGTH).also(buf::get)
            val fileRevision = buf.long
            if (fileRevision < 0) throw VaultFormatException("bad revision")
            val slotCount = buf.get().toInt() and 0xFF
            if (slotCount !in 1..MAX_SLOTS) throw VaultFormatException("bad slot count")

            val slots = ArrayList<Slot>(slotCount)
            repeat(slotCount) {
                val type = SlotType.fromCode(buf.get().toInt() and 0xFF)
                if (slots.any { it.type == type }) throw VaultFormatException("duplicate slot type")
                val kdf = buf.get().toInt() and 0xFF
                val saltLength = buf.get().toInt() and 0xFF
                val expectsKdf = type != SlotType.BIO
                val kdfAllowed = when (type) {
                    SlotType.PW -> kdf == KDF_ARGON2ID || kdf == KDF_ARGON2ID_DEVICE
                    SlotType.RK -> kdf == KDF_ARGON2ID
                    SlotType.BIO -> kdf == KDF_NONE
                }
                if (expectsKdf && (!kdfAllowed || saltLength != SALT_LENGTH)) throw VaultFormatException("bad KDF slot")
                if (!expectsKdf && (kdf != KDF_NONE || saltLength != 0)) throw VaultFormatException("bad bio slot")
                val salt = ByteArray(saltLength).also(buf::get)
                val memory = buf.int
                val iterations = buf.int
                val parallelism = buf.get().toInt() and 0xFF
                val params = if (expectsKdf) {
                    Argon2Params(memory, iterations, parallelism).also(::checkParams)
                } else {
                    if (memory != 0 || iterations != 0 || parallelism != 0) throw VaultFormatException("bad bio slot")
                    null
                }
                val nonce = ByteArray(Aead.NONCE_LENGTH).also(buf::get)
                val wrapped = ByteArray(WRAPPED_DEK_LENGTH).also(buf::get)
                slots += Slot(type, salt, params, nonce, wrapped, deviceBound = kdf == KDF_ARGON2ID_DEVICE)
            }
            if (buf.position() != headerLength) throw VaultFormatException("header length mismatch")

            val bodyNonce = ByteArray(Aead.NONCE_LENGTH).also(buf::get)
            val bodyLength = buf.int
            if (bodyLength < Aead.TAG_LENGTH || bodyLength != buf.remaining()) throw VaultFormatException("body length mismatch")
            val body = ByteArray(bodyLength).also(buf::get)

            return ParsedVault(
                header = VaultHeader(version, vaultId, fileRevision, slots, cipherSuite),
                headerBytes = bytes.copyOfRange(0, headerLength),
                bodyNonce = bodyNonce,
                bodyCiphertext = body,
            )
        } catch (e: BufferUnderflowException) {
            throw VaultFormatException("truncated file")
        }
    }
}
