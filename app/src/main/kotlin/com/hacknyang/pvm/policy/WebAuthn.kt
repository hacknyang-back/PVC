package com.hacknyang.pvm.policy

import com.hacknyang.pvm.domain.ItemField
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * Passkeys (WebAuthn) made and used on this phone: ES256 keys, "none" attestation, and the
 * KeePassXC field names, so a backup opened in KeePassXC keeps working passkeys. The private key
 * is kept inside the vault like a password, never in the Android Keystore, so that the backup can
 * carry it. Only calls from browsers Google lists as trusted are served (they report the web
 * origin); apps calling for their own domain would need an online check and are refused.
 */
object WebAuthn {
    const val F_CREDENTIAL_ID = "KPEX_PASSKEY_CREDENTIAL_ID"
    const val F_PRIVATE_KEY = "KPEX_PASSKEY_PRIVATE_KEY_PEM"
    const val F_RP = "KPEX_PASSKEY_RELYING_PARTY"
    const val F_USERNAME = "KPEX_PASSKEY_USERNAME"
    const val F_USER_HANDLE = "KPEX_PASSKEY_USER_HANDLE"
    val FIELD_NAMES = setOf(F_CREDENTIAL_ID, F_PRIVATE_KEY, F_RP, F_USERNAME, F_USER_HANDLE)

    private const val ES256 = -7

    // Flags: user present, user verified, backup eligible, backed up (the vault and its backup file).
    private const val FLAGS = 0x01 or 0x04 or 0x08 or 0x10
    private const val FLAG_AT = 0x40

    class Refused(message: String) : Exception(message)

    fun b64url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun fromB64url(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trim().trimEnd('='))

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    /**
     * The relying party id must be the origin's host or a parent domain of it ("login.example.com"
     * may use "example.com"), the origin must be https (http only for localhost), and the id may not
     * be a bare public suffix such as "co.kr".
     */
    fun checkOrigin(origin: String, rpId: String) {
        val o = origin.trim().trimEnd('/')
        val https = o.startsWith("https://")
        val host = SiteMatch.host(o)
        val local = host == "localhost" && o.startsWith("http://")
        if (!https && !local) throw Refused("origin is not https")
        val id = rpId.trim().lowercase()
        if (id.isEmpty() || (host != id && !host.endsWith(".$id"))) throw Refused("rp id does not fit the origin")
        if (!local && SiteMatch.isPublicSuffix(id)) throw Refused("rp id is a public suffix")
    }

    /** One stored passkey, read back from an item's fields. */
    data class Passkey(val credentialId: ByteArray, val privateKeyPem: String, val rpId: String, val userName: String, val userHandle: ByteArray) {
        fun fields(): List<ItemField> = listOf(
            ItemField(F_CREDENTIAL_ID, b64url(credentialId)),
            ItemField(F_PRIVATE_KEY, privateKeyPem, secret = true),
            ItemField(F_RP, rpId),
            ItemField(F_USERNAME, userName),
            ItemField(F_USER_HANDLE, b64url(userHandle)),
        )

        companion object {
            fun from(fields: List<ItemField>): Passkey? {
                val f = fields.associate { it.name to it.value }
                return Passkey(
                    fromB64urlOrNull(f[F_CREDENTIAL_ID]) ?: return null,
                    f[F_PRIVATE_KEY]?.takeIf { it.contains("PRIVATE KEY") } ?: return null,
                    f[F_RP]?.takeIf { it.isNotBlank() } ?: return null,
                    f[F_USERNAME].orEmpty(),
                    fromB64urlOrNull(f[F_USER_HANDLE]) ?: ByteArray(0),
                )
            }

            private fun fromB64urlOrNull(s: String?) = s?.let { runCatching { fromB64url(it) }.getOrNull() }
        }
    }

    class Created(val passkey: Passkey, val responseJson: String)

    /**
     * Registration. [clientDataHash] is the browser's hash when it gave one; the clientDataJSON
     * sent back is then only informative, the browser uses its own.
     */
    fun create(rpId: String, userName: String, userHandle: ByteArray, challenge: ByteArray, origin: String, random: SecureRandom = SecureRandom()): Created {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        val pair = generator.generateKeyPair()
        val credentialId = ByteArray(16).also(random::nextBytes)
        val pub = pair.public as ECPublicKey
        val cose = Cbor.map(
            1 to Cbor.int(2), 3 to Cbor.int(ES256), -1 to Cbor.int(1),
            -2 to Cbor.bytes(unsigned32(pub.w.affineX)), -3 to Cbor.bytes(unsigned32(pub.w.affineY)),
        )
        val authData = ByteArrayOutputStream().apply {
            write(sha256(rpId.toByteArray()))
            write(FLAGS or FLAG_AT)
            write(ByteArray(4))
            write(ByteArray(16)) // AAGUID: none
            write(credentialId.size shr 8); write(credentialId.size and 0xff)
            write(credentialId)
            write(cose)
        }.toByteArray()
        val attestation = Cbor.textMap("fmt" to Cbor.text("none"), "attStmt" to Cbor.textMap(), "authData" to Cbor.bytes(authData))
        val clientData = clientDataJson("webauthn.create", challenge, origin)
        val pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(pair.private.encoded) + "\n-----END PRIVATE KEY-----"
        val id = b64url(credentialId)
        val json = """{"id":"$id","rawId":"$id","type":"public-key","authenticatorAttachment":"platform",""" +
            """"response":{"clientDataJSON":"${b64url(clientData.toByteArray())}","attestationObject":"${b64url(attestation)}",""" +
            """"transports":["internal","hybrid"],"publicKeyAlgorithm":$ES256,"publicKey":"${b64url(pub.encoded)}","authenticatorData":"${b64url(authData)}"},""" +
            """"clientExtensionResults":{"credProps":{"rk":true}}}"""
        return Created(Passkey(credentialId, pem, rpId, userName, userHandle), json)
    }

    /** Sign-in. Signs authenticatorData followed by the client data hash. */
    fun assert(passkey: Passkey, challenge: ByteArray, origin: String, clientDataHash: ByteArray?): String {
        val authData = ByteArrayOutputStream().apply {
            write(sha256(passkey.rpId.toByteArray()))
            write(FLAGS)
            write(ByteArray(4))
        }.toByteArray()
        val clientData = clientDataJson("webauthn.get", challenge, origin)
        val hash = clientDataHash ?: sha256(clientData.toByteArray())
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey(passkey.privateKeyPem))
            update(authData)
            update(hash)
            sign()
        }
        val id = b64url(passkey.credentialId)
        return """{"id":"$id","rawId":"$id","type":"public-key","authenticatorAttachment":"platform",""" +
            """"response":{"clientDataJSON":"${b64url(clientData.toByteArray())}","authenticatorData":"${b64url(authData)}",""" +
            """"signature":"${b64url(signature)}","userHandle":"${b64url(passkey.userHandle)}"},"clientExtensionResults":{}}"""
    }

    fun privateKey(pem: String): PrivateKey {
        val body = pem.lines().filter { !it.startsWith("-----") }.joinToString("").trim()
        return KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(body)))
    }

    private fun clientDataJson(type: String, challenge: ByteArray, origin: String): String =
        """{"type":"$type","challenge":"${b64url(challenge)}","origin":"${jsonEscape(origin.trimEnd('/'))}","crossOrigin":false}"""

    private fun jsonEscape(s: String) = buildString {
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }

    private fun unsigned32(n: BigInteger): ByteArray {
        val b = n.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    /** Just enough CBOR (RFC 8949) for an attestation object and a COSE key. */
    object Cbor {
        private fun head(major: Int, n: Long): ByteArray = when {
            n < 24 -> byteArrayOf(((major shl 5) or n.toInt()).toByte())
            n < 0x100 -> byteArrayOf(((major shl 5) or 24).toByte(), n.toByte())
            n < 0x10000 -> byteArrayOf(((major shl 5) or 25).toByte(), (n shr 8).toByte(), n.toByte())
            else -> byteArrayOf(((major shl 5) or 26).toByte(), (n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
        }

        fun int(v: Int): ByteArray = if (v >= 0) head(0, v.toLong()) else head(1, (-1L - v))
        fun bytes(b: ByteArray): ByteArray = head(2, b.size.toLong()) + b
        fun text(s: String): ByteArray = s.toByteArray().let { head(3, it.size.toLong()) + it }
        fun map(vararg entries: Pair<Int, ByteArray>): ByteArray =
            entries.fold(head(5, entries.size.toLong())) { acc, (k, v) -> acc + int(k) + v }
        fun textMap(vararg entries: Pair<String, ByteArray>): ByteArray =
            entries.fold(head(5, entries.size.toLong())) { acc, (k, v) -> acc + text(k) + v }
    }
}
