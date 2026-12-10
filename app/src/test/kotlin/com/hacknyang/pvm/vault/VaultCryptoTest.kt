package com.hacknyang.pvm.vault

import com.hacknyang.pvm.crypto.Aead
import com.hacknyang.pvm.crypto.Argon2Params
import com.hacknyang.pvm.crypto.AuthenticationFailedException
import com.hacknyang.pvm.crypto.RandomSource
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lowest parameters the parser accepts; keeps the suite fast. Real parameters are measured in check (h). */
internal val TEST_PARAMS = Argon2Params(memoryKiB = 19 * 1024, iterations = 2, parallelism = 1)

internal val PW = "40718263".toByteArray()
internal val RK = "1234-5678-9012-3456-7890-1234-5678-9012-3456-7890-0000".toByteArray()

/** Software stand-in for the Keystore key behind BiometricPrompt. The real one is device-only. */
internal class FakeBioWrapper : BioWrapper {
    private var key: ByteArray? = ByteArray(32).also(SecureRandom()::nextBytes)

    /** Simulates invalidation by a new fingerprint enrolment or a lock screen change. */
    fun invalidate() {
        key = null
    }

    override fun wrap(dek: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
        val nonce = ByteArray(12).also(SecureRandom()::nextBytes)
        return nonce to Aead.seal(key!!, nonce, dek, aad)
    }

    override fun unwrap(nonce: ByteArray, wrappedDek: ByteArray, aad: ByteArray): ByteArray =
        Aead.open(key ?: throw AuthenticationFailedException(), nonce, wrappedDek, aad)
}

/** Recomputes the trailer so a deliberate modification gets past the accidental-damage check. */
internal fun withFixedChecksum(bytes: ByteArray): ByteArray {
    val content = bytes.copyOfRange(0, bytes.size - VaultFormat.CHECKSUM_LENGTH)
    return content + MessageDigest.getInstance("SHA-256").digest(content)
}

internal fun newVault(body: String = "body-1"): SealedVault =
    VaultCrypto.create(PW, RK, body.toByteArray(), TEST_PARAMS, TEST_PARAMS)

class VaultCryptoTest {

    private fun parse(sealed: SealedVault) = VaultFormat.parse(sealed.fileBytes)

    @Test
    fun opensWithPasswordAndWithRecoveryCode() {
        val sealed = newVault()
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parse(sealed), SlotType.PW, PW).body)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parse(sealed), SlotType.RK, RK).body)
    }

    @Test
    fun rejectsWrongSecrets() {
        val parsed = parse(newVault())
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, "40718264".toByteArray()) }
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.RK, PW) }
        // The password must not open the recovery slot and the reverse.
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, RK) }
    }

    @Test
    fun accidentalDamageAnywhereIsCaughtBeforeUnlock() {
        val bytes = newVault().fileBytes
        for (i in bytes.indices step 7) {
            val bad = bytes.copyOf().also { it[i] = (it[i].toInt() xor 0x20).toByte() }
            assertFailsWith<VaultFormatException>("offset $i") { VaultFormat.parse(bad) }
        }
    }

    @Test
    fun deliberateModificationOfAnyByteIsRejected() {
        val bytes = newVault().fileBytes
        val contentLength = bytes.size - VaultFormat.CHECKSUM_LENGTH
        var rejected = 0
        for (i in 0 until contentLength) {
            val bad = withFixedChecksum(bytes.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })
            val parsed = try {
                VaultFormat.parse(bad)
            } catch (e: VaultFormatException) {
                rejected++
                continue
            }
            // Whatever still parses must fail to open with the right password or the right card:
            // either the slot no longer unwraps, or the body no longer authenticates.
            for ((type, secret) in listOf(SlotType.PW to PW, SlotType.RK to RK)) {
                try {
                    VaultCrypto.openWithSecret(parsed, type, secret)
                    // A flip confined to the other slot still fails body authentication, so reaching
                    // this line means a modified file opened.
                    throw AssertionError("modified byte $i still opened with ${type.label}")
                } catch (e: WrongSecretException) {
                    rejected++
                } catch (e: VaultCorruptException) {
                    rejected++
                }
            }
        }
        assertTrue(rejected >= contentLength)
    }

    @Test
    fun revisionForgeryIsRejected() {
        val state = VaultCrypto.openWithSecret(parse(newVault()), SlotType.PW, PW)
        val parsed = parse(VaultCrypto.save(state, "body-2".toByteArray()))
        val forgedHeader = VaultHeader(1, parsed.header.vaultId, parsed.header.fileRevision + 5, parsed.header.slots)
        val forged = VaultFormat.parse(VaultFormat.encode(forgedHeader, parsed.bodyNonce, parsed.bodyCiphertext))
        assertFailsWith<VaultCorruptException> { VaultCrypto.openWithSecret(forged, SlotType.PW, PW) }
    }

    @Test
    fun slotSwapIsRejected() {
        val parsed = parse(newVault())
        val pw = parsed.header.slot(SlotType.PW)!!
        val rk = parsed.header.slot(SlotType.RK)!!
        // Relabel each slot as the other type, keeping salt, nonce and wrapped key.
        val swapped = listOf(
            Slot(SlotType.PW, rk.salt, rk.params, rk.nonce, rk.wrappedDek),
            Slot(SlotType.RK, pw.salt, pw.params, pw.nonce, pw.wrappedDek),
        )
        val header = VaultHeader(1, parsed.header.vaultId, parsed.header.fileRevision, swapped)
        val forged = VaultFormat.parse(VaultFormat.encode(header, parsed.bodyNonce, parsed.bodyCiphertext))
        // The recovery code now sits behind the "pw" label and the reverse; neither may unwrap.
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(forged, SlotType.PW, RK) }
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(forged, SlotType.RK, PW) }
    }

    @Test
    fun slotAadAloneBindsTypeVersionAndVault() {
        // Same KEK, different AAD: isolates the AAD binding from the HKDF label.
        val vaultId = ByteArray(16) { 7 }
        val kek = ByteArray(32) { 9 }
        val nonce = ByteArray(12) { 1 }
        val wrapped = Aead.seal(kek, nonce, ByteArray(32) { 5 }, VaultCrypto.slotAad(vaultId, 1, SlotType.PW))
        Aead.open(kek, nonce, wrapped, VaultCrypto.slotAad(vaultId, 1, SlotType.PW))
        assertFailsWith<AuthenticationFailedException> { Aead.open(kek, nonce, wrapped, VaultCrypto.slotAad(vaultId, 1, SlotType.RK)) }
        assertFailsWith<AuthenticationFailedException> { Aead.open(kek, nonce, wrapped, VaultCrypto.slotAad(vaultId, 2, SlotType.PW)) }
        assertFailsWith<AuthenticationFailedException> {
            Aead.open(kek, nonce, wrapped, VaultCrypto.slotAad(ByteArray(16) { 8 }, 1, SlotType.PW))
        }
    }

    @Test
    fun slotFromAnotherVaultIsRejected() {
        val a = parse(newVault())
        val b = parse(newVault())
        val header = VaultHeader(1, b.header.vaultId, b.header.fileRevision, a.header.slots)
        val forged = VaultFormat.parse(VaultFormat.encode(header, b.bodyNonce, b.bodyCiphertext))
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(forged, SlotType.PW, PW) }
    }

    @Test
    fun keyPurposesAreSeparated() {
        val salt = ByteArray(16) { 3 }
        val vaultId = ByteArray(16) { 4 }
        val pwKek = VaultCrypto.deriveKek(SlotType.PW, PW, salt, TEST_PARAMS, vaultId)
        val rkKek = VaultCrypto.deriveKek(SlotType.RK, PW, salt, TEST_PARAMS, vaultId)
        val otherVault = VaultCrypto.deriveKek(SlotType.PW, PW, salt, TEST_PARAMS, ByteArray(16) { 5 })
        assertFalse(pwKek.contentEquals(rkKek))
        assertFalse(pwKek.contentEquals(otherVault))
        // The DEK is neither KEK.
        val dek = VaultCrypto.openWithSecret(parse(newVault()), SlotType.PW, PW).dek
        assertFalse(dek.contentEquals(pwKek))
    }

    @Test
    fun everyNonceAndSaltIsFreshAcrossOperations() {
        val seen = HashSet<String>()
        var draws = 0
        val recording = RandomSource { n ->
            RandomSource.SYSTEM.bytes(n).also {
                draws++
                assertTrue(seen.add("$n:" + it.joinToString("") { b -> "%02x".format(b) }), "random value repeated")
            }
        }
        var sealed = VaultCrypto.create(PW, RK, "b".toByteArray(), TEST_PARAMS, TEST_PARAMS, recording)
        repeat(200) { sealed = VaultCrypto.save(sealed.state, "b$it".toByteArray(), recording) }
        sealed = VaultCrypto.changePassword(sealed.state, "59302817".toByteArray(), TEST_PARAMS, recording)
        sealed = VaultCrypto.rotateDek(sealed.state, PW, RK, sealed.state.body, TEST_PARAMS, TEST_PARAMS, rng = recording)
        assertTrue(draws > 200)

        // Body nonces in the files themselves are distinct too.
        val nonces = HashSet<String>()
        var s = newVault()
        repeat(100) {
            assertTrue(nonces.add(parse(s).bodyNonce.joinToString(",")))
            s = VaultCrypto.save(s.state, s.state.body)
        }
    }

    @Test
    fun saveIncrementsFileRevision() {
        val first = newVault()
        val second = VaultCrypto.save(first.state, "body-2".toByteArray())
        assertEquals(1, parse(first).header.fileRevision)
        assertEquals(2, parse(second).header.fileRevision)
        assertContentEquals("body-2".toByteArray(), VaultCrypto.openWithSecret(parse(second), SlotType.PW, PW).body)
    }

    // --- 2.5 key change table ---

    @Test
    fun ordinaryPasswordChange_keepsDek_oldPasswordStopsWorking() {
        val before = newVault()
        val newPw = "59302817".toByteArray()
        val after = VaultCrypto.changePassword(before.state, newPw, TEST_PARAMS)
        val parsed = parse(after)
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, PW) }
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.PW, newPw).body)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.RK, RK).body)
        assertContentEquals(before.state.dek, after.state.dek)
        assertFalse(parse(before).header.slot(SlotType.PW)!!.salt.contentEquals(parsed.header.slot(SlotType.PW)!!.salt))
        // ADR-001: the body was re-encrypted under the new header.
        assertFalse(parse(before).bodyNonce.contentEquals(parsed.bodyNonce))
    }

    @Test
    fun suspectedLeak_rotatesDek_oldKeyCannotReadNewBody() {
        val before = newVault()
        val newPw = "59302817".toByteArray()
        val after = VaultCrypto.rotateDek(before.state, newPw, RK, before.state.body, TEST_PARAMS, TEST_PARAMS)
        val parsed = parse(after)
        assertFalse(before.state.dek.contentEquals(after.state.dek))
        assertFailsWith<AuthenticationFailedException> {
            Aead.open(before.state.dek, parsed.bodyNonce, parsed.bodyCiphertext, parsed.headerBytes)
        }
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, PW) }
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.PW, newPw).body)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.RK, RK).body)
    }

    @Test
    fun recoveryCodeReplacement_oldCardStopsWorking() {
        val before = newVault()
        val newRk = "1111-2222-3333-4444-5555-6666-7777-8888-9999-0000-1234".toByteArray()
        val after = VaultCrypto.replaceRecoveryCode(before.state, newRk, "body-with-new-code".toByteArray(), TEST_PARAMS)
        val parsed = parse(after)
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.RK, RK) }
        assertContentEquals("body-with-new-code".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.RK, newRk).body)
        assertContentEquals("body-with-new-code".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.PW, PW).body)
    }

    @Test
    fun cardLeak_replacesCodeAndRotatesDek() {
        val before = newVault()
        val newRk = "1111-2222-3333-4444-5555-6666-7777-8888-9999-0000-1234".toByteArray()
        val after = VaultCrypto.rotateDek(before.state, PW, newRk, "new".toByteArray(), TEST_PARAMS, TEST_PARAMS)
        val parsed = parse(after)
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.RK, RK) }
        assertContentEquals("new".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.RK, newRk).body)
        assertFalse(before.state.dek.contentEquals(after.state.dek))
    }

    @Test
    fun openedWithCard_thenNewPasswordIsSet() {
        val opened = VaultCrypto.openWithSecret(parse(newVault()), SlotType.RK, RK)
        val newPw = "59302817".toByteArray()
        val after = parse(VaultCrypto.changePassword(opened, newPw, TEST_PARAMS))
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(after, SlotType.PW, newPw).body)
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(after, SlotType.PW, PW) }
    }

    // --- three slots, with a software stand-in for the Keystore ---

    @Test
    fun bioSlot_open_invalidate_fallBack_remove_reenrol() {
        val bio = FakeBioWrapper()
        val withBio = VaultCrypto.setBioSlot(newVault().state, bio)
        val parsed = parse(withBio)
        assertEquals(3, parsed.header.slots.size)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithBio(parsed, bio).body)

        bio.invalidate()
        assertFailsWith<AuthenticationFailedException> { VaultCrypto.openWithBio(parsed, bio) }
        // The file is untouched; password and card still open it.
        val viaPw = VaultCrypto.openWithSecret(parsed, SlotType.PW, PW)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.RK, RK).body)

        // ADR-002: the dead slot goes away on the first save after unlock.
        val removed = VaultCrypto.removeBioSlot(viaPw)
        assertNull(parse(removed).header.slot(SlotType.BIO))
        assertFailsWith<MissingSlotException> { VaultCrypto.openWithBio(parse(removed), bio) }

        val bio2 = FakeBioWrapper()
        val reenrolled = parse(VaultCrypto.setBioSlot(removed.state, bio2))
        assertNotNull(reenrolled.header.slot(SlotType.BIO))
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithBio(reenrolled, bio2).body)
    }

    @Test
    fun dekRotationWithoutBioDropsTheBioSlot() {
        val withBio = VaultCrypto.setBioSlot(newVault().state, FakeBioWrapper())
        val rotated = parse(VaultCrypto.rotateDek(withBio.state, PW, RK, withBio.state.body, TEST_PARAMS, TEST_PARAMS))
        assertNull(rotated.header.slot(SlotType.BIO))
    }
}
