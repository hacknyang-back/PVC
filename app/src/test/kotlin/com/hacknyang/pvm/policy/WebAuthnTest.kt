package com.hacknyang.pvm.policy

import org.junit.Test
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WebAuthnTest {
    private fun field(json: String, name: String) = Regex("\"$name\":\"([^\"]*)\"").find(json)!!.groupValues[1]

    @Test
    fun originAndRpIdRules() {
        WebAuthn.checkOrigin("https://webauthn.io", "webauthn.io")
        WebAuthn.checkOrigin("https://login.example.co.kr/", "example.co.kr")
        WebAuthn.checkOrigin("http://localhost:8080", "localhost")
        for ((origin, rp) in listOf(
            "http://example.com" to "example.com",
            "https://evil.example" to "example.com",
            "https://example.com.evil.example" to "example.com",
            "https://example.co.kr" to "co.kr",
            "https://example.com" to "com",
            "https://notexample.com" to "example.com",
        )) {
            assertFailsWith<WebAuthn.Refused>("$origin $rp") { WebAuthn.checkOrigin(origin, rp) }
        }
    }

    @Test
    fun createdPasskeySignsInAndTheSignatureVerifies() {
        val challenge = ByteArray(32) { it.toByte() }
        val made = WebAuthn.create("webauthn.io", "test-user", byteArrayOf(1, 2, 3), challenge, "https://webauthn.io")
        val reg = made.responseJson
        assertEquals(WebAuthn.b64url(made.passkey.credentialId), field(reg, "id"))
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(WebAuthn.fromB64url(field(reg, "publicKey"))))
        // authData: rpIdHash, flags with AT, counter 0, zero AAGUID, then the credential id.
        val authData = WebAuthn.fromB64url(field(reg, "authenticatorData"))
        assertContentEquals(WebAuthn.sha256("webauthn.io".toByteArray()), authData.copyOfRange(0, 32))
        assertEquals(0x5D, authData[32].toInt() and 0xff)
        assertContentEquals(made.passkey.credentialId, authData.copyOfRange(55, 71))
        // attestationObject starts with a 3-entry map and "fmt": "none".
        val att = WebAuthn.fromB64url(field(reg, "attestationObject"))
        assertEquals(0xA3, att[0].toInt() and 0xff)
        assertTrue(String(att, Charsets.ISO_8859_1).contains("none"))

        // Stored as fields and read back, as after a backup.
        val stored = WebAuthn.Passkey.from(made.passkey.fields())!!
        val hash = WebAuthn.sha256("client-data".toByteArray())
        val sign = WebAuthn.assert(stored, challenge, "https://webauthn.io", hash)
        val ad = WebAuthn.fromB64url(field(sign, "authenticatorData"))
        assertEquals(37, ad.size)
        val ok = Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey); update(ad); update(hash); verify(WebAuthn.fromB64url(field(sign, "signature")))
        }
        assertTrue(ok)
        assertEquals(WebAuthn.b64url(byteArrayOf(1, 2, 3)), field(sign, "userHandle"))
        // Without a hash from the browser, the client data made here is signed.
        val own = WebAuthn.assert(stored, challenge, "https://webauthn.io", null)
        val cd = WebAuthn.fromB64url(field(own, "clientDataJSON"))
        assertTrue(String(cd).contains("\"type\":\"webauthn.get\"") && String(cd).contains(Base64.getUrlEncoder().withoutPadding().encodeToString(challenge)))
    }

    @Test
    fun cborEncodesNegativeAndLongValues() {
        assertContentEquals(byteArrayOf(0x26), WebAuthn.Cbor.int(-7))
        assertContentEquals(byteArrayOf(0x18, 0x64), WebAuthn.Cbor.int(100))
        assertContentEquals(byteArrayOf(0x58, 0x20) + ByteArray(32), WebAuthn.Cbor.bytes(ByteArray(32)))
    }
}