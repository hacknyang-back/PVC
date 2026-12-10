package com.hacknyang.pvm.backup

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.cryptography.format.KdfProvider
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.DatabaseHeader
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.DatabaseContent
import app.keemobile.kotpass.models.Meta
import app.keemobile.kotpass.models.XmlContext
import app.keemobile.kotpass.xml.DefaultXmlContentParser
import app.keemobile.kotpass.xml.XmlContentParser
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.PasswordHistoryEntry
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.policy.RecoveryCode
import okio.ByteString.Companion.toByteString
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.Random
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Synthetic items only. No real credentials appear anywhere in the tests. */
internal object Synthetic {
    private val t0: Instant = Instant.parse("2026-01-05T09:00:00Z")

    val items: List<VaultItem> = listOf(
        VaultItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000001"), kind = ItemKind.LOGIN,
            title = "가짜은행 인터넷뱅킹", username = "test-user-01", password = "Synthetic!Pass-0001",
            url = "https://bank.example", notes = "합성 데이터입니다", favorite = true,
            createdAt = t0, modifiedAt = t0.plusSeconds(7200),
            history = listOf(
                PasswordHistoryEntry("Synthetic!Old-B", t0.plusSeconds(7200)),
                PasswordHistoryEntry("Synthetic!Old-A", t0.plusSeconds(3600)),
            ),
        ),
        VaultItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000002"), kind = ItemKind.LIFE,
            title = "현관문 (시험용)", password = "2580#1379", createdAt = t0, modifiedAt = t0,
        ),
        VaultItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000003"), kind = ItemKind.DEVICE,
            title = "거실 Wi-Fi <시험> & \"따옴표\"", username = "TestNet_5G", password = "wifi 암호 ✓ 😀",
            createdAt = t0, modifiedAt = t0,
        ),
        VaultItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000004"), kind = ItemKind.NOTE,
            title = "비밀 메모 예시", notes = "첫 줄\n둘째 줄\n\t탭과 <태그> & 기호", createdAt = t0, modifiedAt = t0,
        ),
        VaultItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000005"), kind = ItemKind.LOGIN,
            title = "지운 항목", username = "gone", password = "Synthetic!Trash", createdAt = t0, modifiedAt = t0,
            trashedAt = t0.plusSeconds(86400),
        ),
    )
    val vaultId = ByteArray(16) { (it * 7).toByte() }
    val now: Instant = Instant.parse("2026-12-10T15:00:00Z")
}

class KdbxBackupTest {
    private val code = RecoveryCode.generate()
    private val file = KdbxBackup.create(code, Synthetic.vaultId, 42, Synthetic.items, Synthetic.now)

    @Test
    fun roundTripKeepsEveryItemFieldTrashHistoryAndMetadata() {
        val preview = KdbxBackup.read(file, code)
        assertEquals(Synthetic.items.sortedBy { it.id }, preview.items.sortedBy { it.id })
        assertEquals(42, preview.dataRevision)
        assertEquals(Synthetic.now, preview.createdAt)
        assertEquals(Synthetic.vaultId.joinToString("") { "%02x".format(it) }, preview.vaultId)
        assertEquals(4, preview.activeCount)
        assertEquals(1, preview.trashedCount)
        assertEquals(emptyList(), preview.unsupported)
    }

    @Test
    fun fileIsKdbx4AndHoldsNoPlaintext() {
        // KDBX signature 0x9AA2D903 0xB54BFB67, then minor 0 and major 4, little endian.
        val expected = byteArrayOf(0x03, 0xD9.toByte(), 0xA2.toByte(), 0x9A.toByte(), 0x67, 0xFB.toByte(), 0x4B, 0xB5.toByte(), 0, 0, 4, 0)
        assertTrue(file.copyOf(12).contentEquals(expected))
        val haystack = String(file, Charsets.ISO_8859_1)
        for (needle in listOf("Synthetic", "test-user-01", "bank.example", "TestNet_5G", code, code.replace("-", ""))) {
            assertTrue(!haystack.contains(needle), "plaintext found: $needle")
        }
        // UTF-8 Korean titles must not appear either.
        assertTrue(!haystack.contains(String("가짜은행".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)))
    }

    @Test
    fun wrongCodeIsRejected() {
        var other = RecoveryCode.generate()
        while (other == code) other = RecoveryCode.generate()
        val e = assertFailsWith<BackupFormatException> { KdbxBackup.read(file, other) }
        assertEquals(BackupFormatException.Reason.WRONG_CODE_OR_DAMAGED, e.reason)
        // The card text without hyphens is a different password: KeePassXC needs it exactly as written.
        assertFailsWith<BackupFormatException> { KdbxBackup.read(file, code.replace("-", "")) }
    }

    @Test
    fun eachBackupUsesFreshSaltsAndSeeds() {
        val again = KdbxBackup.create(code, Synthetic.vaultId, 42, Synthetic.items, Synthetic.now)
        assertTrue(!file.contentEquals(again))
        // Header region after the signature differs (master seed, IV, KDF salt).
        assertTrue(!file.copyOfRange(12, 200).contentEquals(again.copyOfRange(12, 200)))
    }

    @Test
    fun damagedOrModifiedFilesAreRejectedWithoutOtherFailures() {
        val random = Random(42)
        repeat(120) {
            val bad = file.copyOf()
            val i = random.nextInt(bad.size)
            bad[i] = (bad[i].toInt() xor (1 + random.nextInt(255))).toByte()
            // KDBX 4 authenticates header and every block with HMAC, so any change must be refused.
            assertFailsWith<BackupFormatException> { KdbxBackup.read(bad, code) }
        }
        for (n in listOf(0, 4, 12, 100, file.size / 2, file.size - 1)) {
            assertFailsWith<BackupFormatException>("length $n") { KdbxBackup.read(file.copyOf(n), code) }
        }
        assertFailsWith<BackupFormatException> { KdbxBackup.read(ByteArray(5000).also(random::nextBytes), code) }
        assertFailsWith<BackupFormatException> { KdbxBackup.read("PK\u0003\u0004 not a backup".toByteArray(), code) }
    }

    @Test
    fun terminatingBlockIsAuthenticatedAndTrailingBytesAreRefused() {
        // The last 36 bytes are the empty terminating block: 32-byte HMAC and a zero length.
        // Kotpass 0.13.0 alone accepts changes to that HMAC; this app's own chain check must not.
        for (i in file.size - 36 until file.size) {
            val bad = file.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertFailsWith<BackupFormatException>("offset $i") { KdbxBackup.read(bad, code) }
        }
        assertFailsWith<BackupFormatException> { KdbxBackup.read(file + ByteArray(1), code) }
        assertFailsWith<BackupFormatException> { KdbxBackup.read(file + file.copyOfRange(file.size - 36, file.size), code) }
        // Untouched file still opens.
        assertEquals(5, KdbxBackup.read(file, code).items.size)
    }

    @Test
    fun oversizedFileIsRefusedBeforeParsing() {
        val e = assertFailsWith<BackupFormatException> { KdbxBackup.read(ByteArray(KdbxBackup.MAX_FILE_SIZE + 1), code) }
        assertEquals(BackupFormatException.Reason.TOO_LARGE, e.reason)
    }

    // --- hostile files built directly with the library ---

    /** Stand-in KDF so a hostile header can be produced without doing the work it asks for. */
    private val fakeKdf = object : KdfProvider {
        override fun transformKey(kdfParameters: KdfParameters, compositeKey: ByteArray): ByteArray = compositeKey.copyOf(32)
    }

    private fun hostile(
        kdf: KdfParameters.Argon2 = argon(64UL * 1024UL * 1024UL, 3UL, 1U),
        kdfProvider: KdfProvider = KdbxBackup.BcKdfProvider,
        parser: XmlContentParser = DefaultXmlContentParser,
    ): ByteArray {
        val base = KeePassDatabase.Ver4x.create("x", Meta(), Credentials.from(EncryptedValue.fromString(code)))
        val header: DatabaseHeader.Ver4x = base.header.copy(kdfParameters = kdf)
        return ByteArrayOutputStream().also {
            base.copy(header = header).encode(it, contentParser = parser, kdfProvider = kdfProvider)
        }.toByteArray()
    }

    private fun argon(memory: ULong, iterations: ULong, parallelism: UInt) = KdfParameters.Argon2(
        variant = KdfParameters.Argon2.Variant.Argon2id,
        salt = ByteArray(32).toByteString(),
        parallelism = parallelism, memory = memory, iterations = iterations, version = 0x13U,
        secretKey = null, associatedData = null,
    )

    @Test
    fun kdfCostBombIsRefusedBeforeAnyWorkIsDone() {
        val bombs = listOf(
            argon(4UL * 1024UL * 1024UL * 1024UL, 3UL, 1U), // 4 GiB
            argon(64UL * 1024UL * 1024UL, 1_000_000UL, 1U), // a million passes
            argon(64UL * 1024UL * 1024UL, 3UL, 4096U),
            argon(ULong.MAX_VALUE, ULong.MAX_VALUE, UInt.MAX_VALUE),
        )
        for (bomb in bombs) {
            val started = System.nanoTime()
            val e = assertFailsWith<BackupFormatException> { KdbxBackup.read(hostile(kdf = bomb, kdfProvider = fakeKdf), code) }
            assertEquals(BackupFormatException.Reason.KDF_COST_OUT_OF_RANGE, e.reason)
            assertTrue((System.nanoTime() - started) < 5_000_000_000L, "refusal must be immediate")
        }
    }

    @Test
    fun xmlExternalEntityAndEntityExpansionAreRefused() {
        val secret = File.createTempFile("pvm-xxe", ".txt").apply { writeText("XXE-CANARY-SHOULD-NEVER-BE-READ"); deleteOnExit() }
        val payloads = listOf(
            "<!DOCTYPE KeePassFile [<!ENTITY xxe SYSTEM \"${secret.toURI()}\">]>",
            "<!DOCTYPE KeePassFile [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;\">]>",
            "<!doctype KeePassFile SYSTEM \"http://127.0.0.1:9/x.dtd\">",
        )
        for (doctype in payloads) {
            val injecting = object : XmlContentParser by DefaultXmlContentParser {
                override fun marshalContent(context: XmlContext.Encode, content: DatabaseContent, pretty: Boolean): String {
                    val xml = DefaultXmlContentParser.marshalContent(context, content, pretty)
                    val at = xml.indexOf("<KeePassFile")
                    return xml.substring(0, at) + doctype + xml.substring(at)
                }
            }
            val e = assertFailsWith<BackupFormatException>(doctype) { KdbxBackup.read(hostile(parser = injecting), code) }
            assertEquals(BackupFormatException.Reason.UNSAFE_XML, e.reason)
        }
    }

    @Test
    fun wellFormedForeignKdbxIsReadAndHostileHelperIsSound() {
        // Control for the hostile-file tests: the same helper with sane settings must open.
        val preview = KdbxBackup.read(hostile(), code)
        assertEquals(0, preview.items.size)
        assertEquals(null, preview.dataRevision)
    }

    /** Writes a backup for the KeePassXC interoperability check. Run by the evidence script. */
    @Test
    fun exportForKeePassXcInterop() {
        val dir = File(System.getProperty("pvm.interopDir") ?: return).apply { mkdirs() }
        val target = File(dir, "geumgonyang-interop.kdbx")
        // Written once: the KeePassXC script edits a copy, and that copy is tied to this code.
        if (target.exists()) return
        target.writeBytes(file)
        File(dir, "geumgonyang-interop-code.txt").writeText(code)
    }
}
