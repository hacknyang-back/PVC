package com.hacknyang.pvm.vault

import com.hacknyang.pvm.crypto.Argon2Params
import org.junit.Test
import java.util.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** CRY/INP: vault file parser limits and hostile input. */
class VaultFormatTest {

    private val good = newVault().fileBytes
    private val parsed = VaultFormat.parse(good)

    private fun rebuild(
        slots: List<Slot> = parsed.header.slots,
        version: Int = 1,
        revision: Long = parsed.header.fileRevision,
    ): ByteArray = VaultFormat.encode(
        VaultHeader(version, parsed.header.vaultId, revision, slots),
        parsed.bodyNonce,
        parsed.bodyCiphertext,
    )

    private fun slotWith(params: Argon2Params): List<Slot> {
        val pw = parsed.header.slot(SlotType.PW)!!
        return listOf(Slot(SlotType.PW, pw.salt, params, pw.nonce, pw.wrappedDek), parsed.header.slot(SlotType.RK)!!)
    }

    @Test
    fun roundTripsExactly() {
        assertContentEquals(good, VaultFormat.encode(parsed.header, parsed.bodyNonce, parsed.bodyCiphertext))
        assertContentEquals(parsed.headerBytes, parsed.header.encode())
        assertEquals(2, parsed.header.slots.size)
    }

    @Test
    fun rejectsKdfParametersOutsideLimits() {
        val bad = listOf(
            Argon2Params(19 * 1024 - 1, 2, 1), // below the OWASP floor
            Argon2Params(256 * 1024 + 1, 2, 1), // memory bomb
            Argon2Params(Int.MAX_VALUE, 2, 1),
            Argon2Params(-1, 2, 1),
            Argon2Params(19 * 1024, 1, 1),
            Argon2Params(19 * 1024, 11, 1), // time bomb
            Argon2Params(19 * 1024, Int.MAX_VALUE, 1),
            Argon2Params(19 * 1024, 2, 0),
            Argon2Params(19 * 1024, 2, 5),
        )
        for (p in bad) assertFailsWith<VaultFormatException>("$p") { VaultFormat.parse(rebuild(slots = slotWith(p))) }
        VaultFormat.parse(rebuild(slots = slotWith(Argon2Params(256 * 1024, 10, 4))))
    }

    @Test
    fun rejectsBadSlotLists() {
        val pw = parsed.header.slot(SlotType.PW)!!
        val rk = parsed.header.slot(SlotType.RK)!!
        val bio = Slot(SlotType.BIO, ByteArray(0), null, ByteArray(12), ByteArray(48))
        assertFailsWith<VaultFormatException> { VaultFormat.parse(rebuild(slots = emptyList())) }
        assertFailsWith<VaultFormatException> { VaultFormat.parse(rebuild(slots = listOf(pw, pw))) }
        assertFailsWith<VaultFormatException> { VaultFormat.parse(rebuild(slots = listOf(pw, rk, bio, bio))) }
        // A bio slot that claims KDF parameters, and a password slot without them.
        assertFailsWith<VaultFormatException> {
            VaultFormat.parse(rebuild(slots = listOf(pw, Slot(SlotType.BIO, ByteArray(0), TEST_PARAMS, ByteArray(12), ByteArray(48)))))
        }
        assertFailsWith<VaultFormatException> {
            VaultFormat.parse(rebuild(slots = listOf(Slot(SlotType.PW, pw.salt, null, pw.nonce, pw.wrappedDek))))
        }
        assertFailsWith<VaultFormatException> {
            VaultFormat.parse(rebuild(slots = listOf(Slot(SlotType.PW, ByteArray(8), TEST_PARAMS, pw.nonce, pw.wrappedDek))))
        }
        VaultFormat.parse(rebuild(slots = listOf(pw, rk, bio)))
    }

    @Test
    fun rejectsUnknownVersionBadMagicAndNegativeRevision() {
        assertFailsWith<VaultFormatException> { VaultFormat.parse(rebuild(version = 2)) }
        assertFailsWith<VaultFormatException> { VaultFormat.parse(rebuild(revision = -1)) }
        val badMagic = withFixedChecksum(good.copyOf().also { it[0] = 'X'.code.toByte() })
        assertFailsWith<VaultFormatException> { VaultFormat.parse(badMagic) }
    }

    @Test
    fun rejectsTruncatedExtendedAndOversizedFiles() {
        for (n in listOf(0, 1, 13, 14, 45, 46, good.size / 2, good.size - 1)) {
            assertFailsWith<VaultFormatException>("length $n") { VaultFormat.parse(good.copyOf(n)) }
            // Also with a valid trailer, so the structural checks themselves are exercised.
            if (n >= VaultFormat.CHECKSUM_LENGTH) {
                assertFailsWith<VaultFormatException>("length $n, fixed checksum") {
                    VaultFormat.parse(withFixedChecksum(good.copyOf(n)))
                }
            }
        }
        assertFailsWith<VaultFormatException> { VaultFormat.parse(withFixedChecksum(good + ByteArray(40))) }
        assertFailsWith<VaultFormatException> { VaultFormat.parse(ByteArray(VaultFormat.MAX_FILE_SIZE + 1)) }
    }

    @Test
    fun rejectsLyingLengthFields() {
        // headerLength field sits at offset 10, bodyLength right after the body nonce.
        for (value in listOf(0, 13, 14, 15, good.size, Int.MAX_VALUE, -1)) {
            val bad = good.copyOf()
            java.nio.ByteBuffer.wrap(bad).putInt(10, value)
            assertFailsWith<VaultFormatException>("headerLength $value") { VaultFormat.parse(withFixedChecksum(bad)) }
        }
        val bodyLengthOffset = parsed.headerBytes.size + 12
        for (value in listOf(0, 15, parsed.bodyCiphertext.size - 1, parsed.bodyCiphertext.size + 1, Int.MAX_VALUE, -1)) {
            val bad = good.copyOf()
            java.nio.ByteBuffer.wrap(bad).putInt(bodyLengthOffset, value)
            assertFailsWith<VaultFormatException>("bodyLength $value") { VaultFormat.parse(withFixedChecksum(bad)) }
        }
    }

    /** Fuzz: mutated and random input may only ever produce VaultFormatException, never another failure. */
    @Test
    fun fuzz_parserOnlyFailsWithFormatException() {
        val random = Random(20261210)
        var parsedOk = 0
        repeat(30_000) {
            val input = when (it % 3) {
                0 -> ByteArray(random.nextInt(400)).also(random::nextBytes)
                1 -> good.copyOf().also { b -> repeat(1 + random.nextInt(4)) { b[random.nextInt(b.size)] = random.nextInt().toByte() } }
                else -> good.copyOf(random.nextInt(good.size + 1)) + ByteArray(random.nextInt(8)).also(random::nextBytes)
            }
            for (candidate in listOf(input, if (input.size >= 32) withFixedChecksum(input) else input)) {
                try {
                    VaultFormat.parse(candidate)
                    parsedOk++
                } catch (e: VaultFormatException) {
                    // expected
                }
            }
        }
        // Mutations that miss every checked field do parse; they are then stopped by the AEAD tags
        // (see VaultCryptoTest.deliberateModificationOfAnyByteIsRejected).
        assert(parsedOk >= 0)
    }
}
