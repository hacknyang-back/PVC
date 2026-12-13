package com.hacknyang.pvm.backup

import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.cryptography.format.BaseCiphers
import app.keemobile.kotpass.cryptography.format.KdfProvider
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.header.DatabaseInnerHeader
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.CustomDataValue
import app.keemobile.kotpass.models.DatabaseContent
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.FormatVersion
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.Meta
import app.keemobile.kotpass.models.TimeData
import app.keemobile.kotpass.models.XmlContext
import app.keemobile.kotpass.xml.DefaultXmlContentParser
import app.keemobile.kotpass.xml.XmlContentParser
import com.hacknyang.pvm.domain.ItemField
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.PasswordHistoryEntry
import com.hacknyang.pvm.domain.VaultItem
import okio.ByteString.Companion.toByteString
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID

/** The backup file cannot be used. [reason] is mapped to a plain-language message by the UI. */
class BackupFormatException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason { TOO_LARGE, NOT_A_BACKUP, WRONG_CODE_OR_DAMAGED, KDF_COST_OUT_OF_RANGE, UNSUPPORTED_KDF, UNSAFE_XML, EXPANDS_TOO_LARGE }
}

/** What a backup file contains, shown to the user before anything is applied. */
class BackupPreview(
    val vaultId: String?,
    val dataRevision: Long?,
    val createdAt: Instant?,
    val items: List<VaultItem>,
    /** Things in the file this app cannot keep. Shown as a list, never dropped silently. */
    val unsupported: List<String>,
) {
    val activeCount: Int get() = items.count { it.trashedAt == null }
    val trashedCount: Int get() = items.count { it.trashedAt != null }
}

/**
 * Standard KDBX 4 backup, locked only with the emergency recovery code. Field mapping is described
 * in docs/architecture/KDBX_MAPPING.md.
 */
object KdbxBackup {
    const val MAX_FILE_SIZE = 64 * 1024 * 1024
    const val MAX_XML_SIZE = 128 * 1024 * 1024

    // Argon2id for the backup file. Candidate values; confirmed on real devices in check (h).
    const val KDF_MEMORY_BYTES = 64L * 1024 * 1024
    const val KDF_ITERATIONS = 3L
    const val KDF_PARALLELISM = 1

    // Limits on what a file may ask this app to compute.
    private const val MAX_KDF_MEMORY_BYTES = 256L * 1024 * 1024
    private const val MAX_KDF_ITERATIONS = 20L
    private const val MAX_KDF_PARALLELISM = 8

    const val GENERATOR = "GeumgoNyang"
    const val TAG_FAVORITE = "즐겨찾기"
    const val KEY_VAULT_ID = "pvm.vaultId"
    const val KEY_DATA_REVISION = "pvm.dataRevision"
    const val KEY_CREATED_AT = "pvm.createdAt"
    const val KEY_KIND = "pvm.kind"
    const val KEY_TRASHED_AT = "pvm.trashedAt"

    /** KeePassXC keeps a two-step key as an otpauth:// URI in a custom field of this name. */
    const val KEY_OTP = "otp"

    val GROUP_NAMES: Map<ItemKind, String> = mapOf(
        ItemKind.LOGIN to "로그인 정보",
        ItemKind.LIFE to "생활 비밀번호",
        ItemKind.DEVICE to "기기",
        ItemKind.NOTE to "비밀 메모",
        ItemKind.CARD to "카드",
        ItemKind.IDENTITY to "신분증",
        ItemKind.WIFI to "와이파이",
    )
    const val RECYCLE_BIN_NAME = "휴지통"

    private val basicKeys = BasicField.entries.map { it.key }.toSet()

    /** Argon2 through Bouncy Castle, with cost limits checked before any work is done. */
    /** Remembers the transformed key of one decode so the block chain can be verified afterwards. */
    private class CapturingKdf : KdfProvider {
        var transformedKey: ByteArray? = null
        override fun transformKey(kdfParameters: KdfParameters, compositeKey: ByteArray): ByteArray =
            BcKdfProvider.transformKey(kdfParameters, compositeKey).also { transformedKey = it.copyOf() }
    }

    /**
     * Walks the KDBX 4 block chain and checks every block HMAC, including the empty terminating
     * block, and refuses bytes after it. Kotpass 0.13.0 does not check the terminating block, which
     * would let a file cut at a block boundary go unnoticed (found by the tamper scan in check b).
     */
    private fun verifyBlockChain(file: ByteArray, transformedKey: ByteArray) {
        val damaged = BackupFormatException(BackupFormatException.Reason.WRONG_CODE_OR_DAMAGED)
        try {
            val buf = java.nio.ByteBuffer.wrap(file).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buf.position(12)
            var masterSeed: ByteArray? = null
            while (true) {
                val id = buf.get().toInt()
                val size = buf.int
                if (size < 0 || size > buf.remaining()) throw damaged
                val data = ByteArray(size).also(buf::get)
                if (id == 4) masterSeed = data
                if (id == 0) break
            }
            buf.position(buf.position() + 64) // header SHA-256 and header HMAC, checked by the library
            val sha512 = java.security.MessageDigest.getInstance("SHA-512")
            val base = sha512.digest((masterSeed ?: throw damaged) + transformedKey + byteArrayOf(1))
            var index = 0L
            while (true) {
                val mac = ByteArray(32).also(buf::get)
                val size = buf.int
                if (size < 0 || size > buf.remaining()) throw damaged
                val data = ByteArray(size).also(buf::get)
                val indexBytes = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(index).array()
                val sizeBytes = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(size).array()
                val hmac = javax.crypto.Mac.getInstance("HmacSHA256")
                hmac.init(javax.crypto.spec.SecretKeySpec(sha512.digest(indexBytes + base), "HmacSHA256"))
                hmac.update(indexBytes); hmac.update(sizeBytes); hmac.update(data)
                if (!java.security.MessageDigest.isEqual(hmac.doFinal(), mac)) {
                    throw BackupFormatException(BackupFormatException.Reason.WRONG_CODE_OR_DAMAGED, IllegalStateException("block HMAC mismatch at index $index, size $size"))
                }
                if (size == 0) break
                index++
            }
            if (buf.hasRemaining()) throw damaged
        } catch (e: java.nio.BufferUnderflowException) {
            throw damaged
        } catch (e: IllegalArgumentException) {
            throw damaged
        }
    }

    internal object BcKdfProvider : KdfProvider {
        override fun transformKey(kdfParameters: KdfParameters, compositeKey: ByteArray): ByteArray {
            val p = kdfParameters as? KdfParameters.Argon2
                ?: throw BackupFormatException(BackupFormatException.Reason.UNSUPPORTED_KDF)
            val memory = p.memory.toLong()
            val iterations = p.iterations.toLong()
            val parallelism = p.parallelism.toInt()
            if (memory !in 8L * 1024 * 1024..MAX_KDF_MEMORY_BYTES || iterations !in 1..MAX_KDF_ITERATIONS ||
                parallelism !in 1..MAX_KDF_PARALLELISM || p.salt.size !in 8..64
            ) {
                throw BackupFormatException(BackupFormatException.Reason.KDF_COST_OUT_OF_RANGE)
            }
            val type = when (p.variant) {
                KdfParameters.Argon2.Variant.Argon2d -> Argon2Parameters.ARGON2_d
                KdfParameters.Argon2.Variant.Argon2id -> Argon2Parameters.ARGON2_id
            }
            val version = when (p.version.toInt()) {
                0x13 -> Argon2Parameters.ARGON2_VERSION_13
                0x10 -> Argon2Parameters.ARGON2_VERSION_10
                else -> throw BackupFormatException(BackupFormatException.Reason.UNSUPPORTED_KDF)
            }
            val generator = Argon2BytesGenerator()
            generator.init(
                Argon2Parameters.Builder(type)
                    .withVersion(version)
                    .withSalt(p.salt.toByteArray())
                    .withMemoryAsKB((memory / 1024).toInt())
                    .withIterations(iterations.toInt())
                    .withParallelism(parallelism)
                    .build(),
            )
            return ByteArray(32).also { generator.generateBytes(compositeKey, it) }
        }
    }

    /**
     * KDBX content never needs a DTD. Refusing any DOCTYPE or ENTITY declaration removes XML external
     * entity and entity expansion attacks whatever XML parser the platform supplies. The size cap
     * bounds what a compressed file can expand to.
     */
    private object GuardedXmlParser : XmlContentParser {
        private fun guard(xml: ByteArray): ByteArray {
            val text = String(xml, Charsets.ISO_8859_1)
            if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) {
                throw BackupFormatException(BackupFormatException.Reason.UNSAFE_XML)
            }
            return xml
        }

        private fun readCapped(source: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_XML_SIZE) throw BackupFormatException(BackupFormatException.Reason.EXPANDS_TOO_LARGE)
            }
            return out.toByteArray()
        }

        override fun unmarshalContent(xmlData: ByteArray, contextBlock: (Meta) -> XmlContext.Decode): DatabaseContent {
            if (xmlData.size > MAX_XML_SIZE) throw BackupFormatException(BackupFormatException.Reason.EXPANDS_TOO_LARGE)
            return DefaultXmlContentParser.unmarshalContent(guard(xmlData), contextBlock)
        }

        override fun unmarshalContent(source: InputStream, contextBlock: (Meta) -> XmlContext.Decode): DatabaseContent =
            DefaultXmlContentParser.unmarshalContent(guard(readCapped(source)), contextBlock)

        override fun marshalContent(context: XmlContext.Encode, content: DatabaseContent, pretty: Boolean): String =
            DefaultXmlContentParser.marshalContent(context, content, pretty)
    }

    private fun credentials(recoveryCode: String) = Credentials.from(EncryptedValue.fromString(recoveryCode))

    private fun protectedValue(s: String) = EntryValue.Encrypted(EncryptedValue.fromString(s))

    private fun times(created: Instant, modified: Instant) = TimeData(
        creationTime = created,
        lastAccessTime = modified,
        lastModificationTime = modified,
        locationChanged = modified,
        expiryTime = null,
        expires = false,
        usageCount = 0,
    )

    private fun fields(item: VaultItem, password: String) = EntryFields(
        mapOf(
            BasicField.Title.key to EntryValue.Plain(item.title),
            BasicField.UserName.key to EntryValue.Plain(item.username),
            BasicField.Password.key to protectedValue(password),
            BasicField.Url.key to EntryValue.Plain(item.url),
            BasicField.Notes.key to if (item.kind == ItemKind.NOTE) protectedValue(item.notes) else EntryValue.Plain(item.notes),
        ) + item.fields.filter { it.name !in basicKeys && it.name != KEY_OTP }.associate { f ->
            f.name to if (f.secret) protectedValue(f.value) else EntryValue.Plain(f.value)
        } + (if (item.totp.isNotEmpty()) mapOf(KEY_OTP to protectedValue(item.totp)) else emptyMap()),
    )

    private fun toEntry(item: VaultItem): Entry {
        val custom = buildMap {
            put(KEY_KIND, CustomDataValue(item.kind.name))
            item.trashedAt?.let { put(KEY_TRASHED_AT, CustomDataValue(it.toString())) }
        }
        return Entry(
            uuid = item.id,
            times = times(item.createdAt, item.modifiedAt),
            fields = fields(item, item.password),
            tags = if (item.favorite) listOf(TAG_FAVORITE) else emptyList(),
            // KDBX keeps history oldest first.
            history = item.history.reversed().map { h ->
                Entry(uuid = item.id, times = times(item.createdAt, h.replacedAt), fields = fields(item, h.password))
            },
            customData = custom,
        )
    }

    /**
     * KeePass history holds earlier full versions of an entry, so a version saved for a title or
     * attachment change repeats the same password. This app keeps previous passwords only: walk from
     * newest to oldest and keep a version only when its password differs from the one after it.
     */
    private fun previousPasswords(entry: Entry, modified: Instant): List<PasswordHistoryEntry> {
        val result = ArrayList<PasswordHistoryEntry>()
        var newer = entry.fields.password?.content.orEmpty()
        for (h in entry.history.reversed()) {
            val password = h.fields.password?.content.orEmpty()
            if (password != newer) {
                result += PasswordHistoryEntry(password, h.times?.lastModificationTime ?: modified)
                newer = password
            }
        }
        return result
    }

    /** Builds the encrypted backup file for the given committed state. */
    fun create(
        recoveryCode: String,
        vaultId: ByteArray,
        dataRevision: Long,
        items: List<VaultItem>,
        now: Instant,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        val recycleBinId = UUID.randomUUID()
        val kindGroups = ItemKind.entries.map { kind ->
            Group(
                uuid = UUID.randomUUID(),
                name = GROUP_NAMES.getValue(kind),
                entries = items.filter { it.kind == kind && it.trashedAt == null }.map(::toEntry),
            )
        }
        val recycleBin = Group(
            uuid = recycleBinId,
            name = RECYCLE_BIN_NAME,
            entries = items.filter { it.trashedAt != null }.map(::toEntry),
        )
        val meta = Meta(
            generator = GENERATOR,
            name = "금고냥 백업",
            recycleBinEnabled = true,
            recycleBinUuid = recycleBinId,
            historyMaxItems = com.hacknyang.pvm.domain.VaultData.MAX_HISTORY,
            customData = mapOf(
                KEY_VAULT_ID to CustomDataValue(vaultId.joinToString("") { "%02x".format(it) }),
                KEY_DATA_REVISION to CustomDataValue(dataRevision.toString()),
                KEY_CREATED_AT to CustomDataValue(now.toString()),
            ),
        )
        val root = Group(uuid = UUID.randomUUID(), name = "금고냥", groups = kindGroups + recycleBin)
        val header = DatabaseHeader.Ver4x.create(random).copy(
            version = FormatVersion(4, 0),
            cipherId = BaseCiphers.Aes.uuid,
            encryptionIV = ByteArray(16).also(random::nextBytes).toByteString(),
            kdfParameters = KdfParameters.Argon2(
                variant = KdfParameters.Argon2.Variant.Argon2id,
                salt = ByteArray(32).also(random::nextBytes).toByteString(),
                parallelism = KDF_PARALLELISM.toUInt(),
                memory = KDF_MEMORY_BYTES.toULong(),
                iterations = KDF_ITERATIONS.toULong(),
                version = 0x13U,
                secretKey = null,
                associatedData = null,
            ),
        )
        val database = KeePassDatabase.Ver4x(
            credentials = credentials(recoveryCode),
            header = header,
            content = DatabaseContent(meta, root, emptyList()),
            innerHeader = DatabaseInnerHeader.create(random),
        )
        return ByteArrayOutputStream().also {
            database.encode(it, contentParser = GuardedXmlParser, kdfProvider = BcKdfProvider, random = random)
        }.toByteArray()
    }

    /** Opens a backup in memory and reports what it holds. Nothing is written anywhere. */
    @Throws(BackupFormatException::class)
    fun read(file: ByteArray, recoveryCode: String): BackupPreview {
        if (file.size > MAX_FILE_SIZE) throw BackupFormatException(BackupFormatException.Reason.TOO_LARGE)
        val kdf = CapturingKdf()
        val database = try {
            KeePassDatabase.decode(
                inputStream = ByteArrayInputStream(file),
                credentials = credentials(recoveryCode),
                contentParser = GuardedXmlParser,
                kdfProvider = kdf,
            ).also { verifyBlockChain(file, kdf.transformedKey ?: throw BackupFormatException(BackupFormatException.Reason.WRONG_CODE_OR_DAMAGED)) }
        } catch (e: BackupFormatException) {
            throw e
        } catch (e: app.keemobile.kotpass.errors.FormatError) {
            throw BackupFormatException(BackupFormatException.Reason.NOT_A_BACKUP, e)
        } catch (e: Exception) {
            // Wrong code and a damaged file are not distinguishable: the header HMAC fails for both.
            throw BackupFormatException(BackupFormatException.Reason.WRONG_CODE_OR_DAMAGED, e)
        } catch (e: OutOfMemoryError) {
            throw BackupFormatException(BackupFormatException.Reason.EXPANDS_TOO_LARGE)
        }

        val meta = database.content.meta
        val unsupported = ArrayList<String>()
        val items = ArrayList<VaultItem>()
        val seen = HashSet<UUID>()
        val recycleBinId = meta.recycleBinUuid
        val knownGroups = GROUP_NAMES.entries.associate { it.value to it.key }

        fun collect(group: Group, kind: ItemKind?, inTrash: Boolean, depth: Int, path: String) {
            for (entry in group.entries) {
                val title = entry.fields.title?.content.orEmpty()
                if (!seen.add(entry.uuid)) {
                    unsupported += "같은 ID가 두 번 나오는 항목: $title"
                    continue
                }
                if (entry.binaries.isNotEmpty()) unsupported += "첨부 파일 ${entry.binaries.size}개: $title"
                // Custom fields are kept as extra fields; KeePassXC's "otp" field is the two-step key.
                val extra = entry.fields.entries.filter { it.key !in basicKeys && it.key != KEY_OTP }.map { (name, value) ->
                    ItemField(name, value.content, secret = value is EntryValue.Encrypted)
                }
                val otp = entry.fields[KEY_OTP]?.content.orEmpty()
                if (entry.times?.expires == true) unsupported += "만료일: $title"
                val storedKind = entry.customData[KEY_KIND]?.value?.let { name -> ItemKind.entries.firstOrNull { it.name == name } }
                val resolvedKind = storedKind ?: kind ?: ItemKind.LOGIN
                if (storedKind == null && kind == null) unsupported += "분류를 알 수 없어 로그인 정보로 가져오는 항목: $title"
                val created = entry.times?.creationTime ?: Instant.EPOCH
                val modified = entry.times?.lastModificationTime ?: created
                val trashedAt = if (inTrash) {
                    entry.customData[KEY_TRASHED_AT]?.value?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: modified
                } else {
                    null
                }
                items += VaultItem(
                    id = entry.uuid,
                    kind = resolvedKind,
                    title = title,
                    username = entry.fields.userName?.content.orEmpty(),
                    password = entry.fields.password?.content.orEmpty(),
                    url = entry.fields.url?.content.orEmpty(),
                    notes = entry.fields.notes?.content.orEmpty(),
                    favorite = TAG_FAVORITE in entry.tags,
                    createdAt = created,
                    modifiedAt = modified,
                    history = previousPasswords(entry, modified).take(com.hacknyang.pvm.domain.VaultData.MAX_HISTORY),
                    trashedAt = trashedAt,
                    fields = extra,
                    totp = otp,
                )
                if (previousPasswords(entry, modified).size > com.hacknyang.pvm.domain.VaultData.MAX_HISTORY) {
                    unsupported += "이전 비밀번호가 ${com.hacknyang.pvm.domain.VaultData.MAX_HISTORY}개를 넘어 오래된 것은 제외: $title"
                }
            }
            for (child in group.groups) {
                val childInTrash = inTrash || child.uuid == recycleBinId
                val childKind = if (depth == 0) knownGroups[child.name] else kind
                val childPath = if (path.isEmpty()) child.name else "$path/${child.name}"
                if (!childInTrash && (depth > 0 || childKind == null)) unsupported += "알 수 없는 그룹 (안의 항목은 가져옴): $childPath"
                collect(child, childKind, childInTrash, depth + 1, childPath)
            }
        }
        if (database.content.group.entries.isNotEmpty()) unsupported += "그룹 밖에 있는 항목 (로그인 정보로 가져옴)"
        collect(database.content.group, null, false, 0, "")
        if (meta.customIcons.isNotEmpty()) unsupported += "사용자 아이콘 ${meta.customIcons.size}개"

        return BackupPreview(
            vaultId = meta.customData[KEY_VAULT_ID]?.value,
            dataRevision = meta.customData[KEY_DATA_REVISION]?.value?.toLongOrNull(),
            createdAt = meta.customData[KEY_CREATED_AT]?.value?.let { runCatching { Instant.parse(it) }.getOrNull() },
            items = items,
            unsupported = unsupported,
        )
    }
}
