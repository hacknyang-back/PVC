package com.hacknyang.pvm.vault

import com.hacknyang.pvm.crypto.Aead
import com.hacknyang.pvm.crypto.AuthenticationFailedException
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Software stand-in for the Keystore HMAC key. It shows that the vault logic needs the key; it says
 * nothing about how well a real phone protects that key. That part is device-only (check d2).
 */
internal class FakeDeviceBinder : DeviceBinder {
    private var key: ByteArray? = ByteArray(32).also(SecureRandom()::nextBytes)
    val inputs = ArrayList<ByteArray>()

    /** Simulates a deleted key, cleared app keys, or a phone the key never existed on. */
    fun destroy() {
        key = null
    }

    override fun mac(input: ByteArray): ByteArray {
        inputs += input.copyOf()
        val k = key ?: throw DeviceKeyUnavailableException()
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(k, "HmacSHA256")) }.doFinal(input)
    }
}

/** KEY: pw slot bound to a device key (ADR-016), and algorithm identifiers (ADR-018). */
class DeviceBindingTest {

    private fun parse(sealed: SealedVault) = VaultFormat.parse(sealed.fileBytes)

    /** The app's order: create unbound, then switch binding on by rotating the DEK. */
    private fun boundVault(binder: DeviceBinder, body: String = "body-1"): SealedVault {
        val first = VaultCrypto.create(PW, RK, body.toByteArray(), TEST_PARAMS, TEST_PARAMS)
        return VaultCrypto.rotateDek(first.state, PW, RK, body.toByteArray(), TEST_PARAMS, TEST_PARAMS, binder = binder)
    }

    // Byte offsets inside a file with a pw slot followed by an rk slot.
    private val suiteOffset = VaultFormat.PREFIX_LENGTH
    private val pwKdfOffset = VaultFormat.PREFIX_LENGTH + 1 + 16 + 8 + 1 + 1
    private val slotLength = 1 + 1 + 1 + 16 + 4 + 4 + 1 + 12 + 48
    private val rkKdfOffset = pwKdfOffset + slotLength

    private fun withByte(bytes: ByteArray, offset: Int, value: Int): ByteArray =
        withFixedChecksum(bytes.copyOf().also { it[offset] = value.toByte() })

    @Test
    fun offsetsUsedByTheseTestsPointAtTheRightBytes() {
        val unbound = newVault().fileBytes
        assertEquals(VaultFormat.SUITE_AES256GCM_HKDFSHA256, unbound[suiteOffset].toInt())
        assertEquals(VaultFormat.KDF_ARGON2ID, unbound[pwKdfOffset].toInt())
        assertEquals(VaultFormat.KDF_ARGON2ID, unbound[rkKdfOffset].toInt())
        assertEquals(SlotType.RK.code, unbound[rkKdfOffset - 1].toInt())
        val bound = boundVault(FakeDeviceBinder()).fileBytes
        assertEquals(VaultFormat.KDF_ARGON2ID_DEVICE, bound[pwKdfOffset].toInt())
        assertEquals(VaultFormat.KDF_ARGON2ID, bound[rkKdfOffset].toInt())
    }

    @Test
    fun boundVaultNeedsBothThePasswordAndTheDeviceKey() {
        val binder = FakeDeviceBinder()
        val parsed = parse(boundVault(binder))
        assertTrue(parsed.header.slot(SlotType.PW)!!.deviceBound)
        assertFalse(parsed.header.slot(SlotType.RK)!!.deviceBound)

        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.PW, PW, binder).body)
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, "40718264".toByteArray(), binder) }
        // Right password, no device key at all.
        assertFailsWith<DeviceKeyUnavailableException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, PW) }
        // Right password, some other device's key.
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, PW, FakeDeviceBinder()) }
    }

    @Test
    fun passwordAndFileAloneDoNotYieldTheKey() {
        // What someone holds who copied the file and knows the password, but not the device key.
        val parsed = parse(boundVault(FakeDeviceBinder()))
        val slot = parsed.header.slot(SlotType.PW)!!
        val aad = VaultCrypto.slotAad(parsed.header.vaultId, parsed.header.formatVersion, SlotType.PW)
        val kekWithoutDevice = VaultCrypto.deriveKek(SlotType.PW, PW, slot.salt, slot.params!!, parsed.header.vaultId)
        assertFailsWith<AuthenticationFailedException> { Aead.open(kekWithoutDevice, slot.nonce, slot.wrappedDek, aad) }
    }

    @Test
    fun recoveryCodeOpensWhenTheDeviceKeyIsGone() {
        val binder = FakeDeviceBinder()
        val parsed = parse(boundVault(binder))
        binder.destroy()
        assertFailsWith<DeviceKeyUnavailableException> { VaultCrypto.openWithSecret(parsed, SlotType.PW, PW, binder) }
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.RK, RK).body)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(parsed, SlotType.RK, RK, binder).body)
    }

    @Test
    fun afterLosingTheDeviceKeyANewPasswordSlotIsBoundToANewKey() {
        val lost = FakeDeviceBinder()
        val parsed = parse(boundVault(lost))
        lost.destroy()
        val viaCard = VaultCrypto.openWithSecret(parsed, SlotType.RK, RK)
        val fresh = FakeDeviceBinder()
        val newPw = "58203917".toByteArray()
        val rebound = parse(VaultCrypto.changePassword(viaCard, newPw, TEST_PARAMS, binder = fresh))
        assertTrue(rebound.header.slot(SlotType.PW)!!.deviceBound)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(rebound, SlotType.PW, newPw, fresh).body)
        assertContentEquals("body-1".toByteArray(), VaultCrypto.openWithSecret(rebound, SlotType.RK, RK).body)
    }

    @Test
    fun switchingBindingOnChangesTheDataKey() {
        val first = VaultCrypto.create(PW, RK, "body-1".toByteArray(), TEST_PARAMS, TEST_PARAMS)
        val binder = FakeDeviceBinder()
        val bound = VaultCrypto.rotateDek(first.state, PW, RK, "body-2".toByteArray(), TEST_PARAMS, TEST_PARAMS, binder = binder)
        assertFalse(first.state.dek.contentEquals(bound.state.dek))

        // Put the old, unbound pw slot into the new file: it unwraps the old key, which opens nothing new.
        val old = parse(first)
        val new = parse(bound)
        val spliced = VaultHeader(1, new.header.vaultId, new.header.fileRevision, listOf(old.header.slot(SlotType.PW)!!, new.header.slot(SlotType.RK)!!))
        val forged = VaultFormat.parse(VaultFormat.encode(spliced, new.bodyNonce, new.bodyCiphertext))
        assertFailsWith<VaultCorruptException> { VaultCrypto.openWithSecret(forged, SlotType.PW, PW) }
    }

    @Test
    fun relabellingTheSlotInTheFileDoesNotRemoveTheBinding() {
        val binder = FakeDeviceBinder()
        val bound = boundVault(binder).fileBytes
        // Bound slot relabelled as plain Argon2id: the password alone still does not open it.
        val downgraded = VaultFormat.parse(withByte(bound, pwKdfOffset, VaultFormat.KDF_ARGON2ID))
        assertFalse(downgraded.header.slot(SlotType.PW)!!.deviceBound)
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(downgraded, SlotType.PW, PW) }
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(downgraded, SlotType.PW, PW, binder) }
        // Even the recovery code refuses the edited file: the header is authenticated with the body.
        assertFailsWith<VaultCorruptException> { VaultCrypto.openWithSecret(downgraded, SlotType.RK, RK) }

        // The reverse edit on an unbound vault.
        val upgraded = VaultFormat.parse(withByte(newVault().fileBytes, pwKdfOffset, VaultFormat.KDF_ARGON2ID_DEVICE))
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithSecret(upgraded, SlotType.PW, PW, binder) }
        assertFailsWith<VaultCorruptException> { VaultCrypto.openWithSecret(upgraded, SlotType.RK, RK) }
    }

    @Test
    fun rebuildingThePasswordSlotKeepsTheBindingUnlessAskedOtherwise() {
        val binder = FakeDeviceBinder()
        val state = boundVault(binder).state
        val newPw = "58203917".toByteArray()
        assertFailsWith<IllegalArgumentException> { VaultCrypto.changePassword(state, newPw, TEST_PARAMS) }
        assertFailsWith<IllegalArgumentException> { VaultCrypto.rotateDek(state, newPw, RK, state.body, TEST_PARAMS, TEST_PARAMS) }

        val kept = parse(VaultCrypto.changePassword(state, newPw, TEST_PARAMS, binder = binder))
        assertTrue(kept.header.slot(SlotType.PW)!!.deviceBound)
        assertContentEquals(state.body, VaultCrypto.openWithSecret(kept, SlotType.PW, newPw, binder).body)

        val rotated = parse(VaultCrypto.rotateDek(state, newPw, RK, state.body, TEST_PARAMS, TEST_PARAMS, binder = binder))
        assertTrue(rotated.header.slot(SlotType.PW)!!.deviceBound)

        val unbound = parse(VaultCrypto.changePassword(state, newPw, TEST_PARAMS, allowUnbind = true))
        assertFalse(unbound.header.slot(SlotType.PW)!!.deviceBound)
        assertContentEquals(state.body, VaultCrypto.openWithSecret(unbound, SlotType.PW, newPw).body)
    }

    @Test
    fun ordinarySaveKeepsTheBinding() {
        val binder = FakeDeviceBinder()
        val saved = parse(VaultCrypto.save(boundVault(binder).state, "body-2".toByteArray()))
        assertTrue(saved.header.slot(SlotType.PW)!!.deviceBound)
        assertContentEquals("body-2".toByteArray(), VaultCrypto.openWithSecret(saved, SlotType.PW, PW, binder).body)
    }

    @Test
    fun theDeviceKeyNeverSeesThePassword() {
        val binder = FakeDeviceBinder()
        val parsed = parse(boundVault(binder))
        VaultCrypto.openWithSecret(parsed, SlotType.PW, PW, binder)
        assertTrue(binder.inputs.isNotEmpty())
        for (input in binder.inputs) {
            assertFalse(String(input, Charsets.ISO_8859_1).contains(String(PW, Charsets.ISO_8859_1)))
        }
        // The recovery slot does not touch the device key.
        val before = binder.inputs.size
        VaultCrypto.openWithSecret(parsed, SlotType.RK, RK, binder)
        assertEquals(before, binder.inputs.size)
    }

    @Test
    fun aBrokenDeviceKeyAnswerIsNotUsed() {
        val state = newVault().state
        assertFailsWith<DeviceKeyUnavailableException> {
            VaultCrypto.rotateDek(state, PW, RK, state.body, TEST_PARAMS, TEST_PARAMS, binder = { ByteArray(8) })
        }
    }

    @Test
    fun onlyThePasswordSlotMayBeDeviceBound() {
        val good = boundVault(FakeDeviceBinder()).fileBytes
        assertFailsWith<VaultFormatException> { VaultFormat.parse(withByte(good, rkKdfOffset, VaultFormat.KDF_ARGON2ID_DEVICE)) }
        assertFailsWith<IllegalArgumentException> { Slot(SlotType.RK, ByteArray(16), TEST_PARAMS, ByteArray(12), ByteArray(48), deviceBound = true) }
        assertFailsWith<IllegalArgumentException> {
            VaultCrypto.deriveKek(SlotType.RK, RK, ByteArray(16), TEST_PARAMS, ByteArray(16), FakeDeviceBinder())
        }
    }

    @Test
    fun unknownAlgorithmIdentifiersAreRefusedNotGuessed() {
        val good = newVault().fileBytes
        for (suite in listOf(0, 2, 255)) {
            assertFailsWith<VaultFormatException>("suite $suite") { VaultFormat.parse(withByte(good, suiteOffset, suite)) }
        }
        for (kdf in listOf(0, 3, 255)) {
            assertFailsWith<VaultFormatException>("pw kdf $kdf") { VaultFormat.parse(withByte(good, pwKdfOffset, kdf)) }
            assertFailsWith<VaultFormatException>("rk kdf $kdf") { VaultFormat.parse(withByte(good, rkKdfOffset, kdf)) }
        }
        // Format version sits right after the 8-byte magic.
        for (version in listOf(0, 2)) {
            assertFailsWith<VaultFormatException>("version $version") { VaultFormat.parse(withByte(good, 9, version)) }
        }
    }

    @Test
    fun opensWhenAnInterruptedKeyChangeLeftTwoDeviceKeys() {
        val current = FakeDeviceBinder()
        val leftover = FakeDeviceBinder()
        val gone = FakeDeviceBinder().also { it.destroy() }
        val parsed = parse(boundVault(current))

        val opened = VaultCrypto.openWithPassword(parsed, PW, listOf(gone, leftover, current))
        assertContentEquals("body-1".toByteArray(), opened.vault.body)
        assertTrue(opened.binder === current)

        assertFailsWith<WrongSecretException> { VaultCrypto.openWithPassword(parsed, "40718264".toByteArray(), listOf(leftover, current)) }
        assertFailsWith<WrongSecretException> { VaultCrypto.openWithPassword(parsed, PW, listOf(gone, leftover)) }
        assertFailsWith<DeviceKeyUnavailableException> { VaultCrypto.openWithPassword(parsed, PW, listOf(gone)) }
        assertFailsWith<DeviceKeyUnavailableException> { VaultCrypto.openWithPassword(parsed, PW, emptyList()) }

        // An unbound vault ignores device keys altogether.
        val unbound = VaultCrypto.openWithPassword(parse(newVault()), PW, listOf(current))
        assertEquals(null, unbound.binder)
        assertContentEquals("body-1".toByteArray(), unbound.vault.body)
    }

    @Test
    fun boundHeaderRoundTripsExactly() {
        val bytes = boundVault(FakeDeviceBinder()).fileBytes
        val parsed = VaultFormat.parse(bytes)
        assertContentEquals(bytes, VaultFormat.encode(parsed.header, parsed.bodyNonce, parsed.bodyCiphertext))
        assertEquals(VaultFormat.SUITE_AES256GCM_HKDFSHA256, parsed.header.cipherSuite)
    }
}
