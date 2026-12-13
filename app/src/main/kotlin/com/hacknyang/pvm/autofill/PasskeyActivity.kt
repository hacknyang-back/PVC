package com.hacknyang.pvm.autofill

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.CredentialEntry
import androidx.credentials.provider.PendingIntentHandler
import androidx.credentials.provider.PublicKeyCredentialEntry
import androidx.fragment.app.FragmentActivity
import com.hacknyang.pvm.R
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.keys.KeystoreBioKey
import com.hacknyang.pvm.keys.KeystoreKeyring
import com.hacknyang.pvm.policy.SiteMatch
import com.hacknyang.pvm.policy.WebAuthn
import com.hacknyang.pvm.session.Startup
import com.hacknyang.pvm.session.UnlockResult
import com.hacknyang.pvm.session.VaultSession
import com.hacknyang.pvm.ui.BigButton
import com.hacknyang.pvm.ui.Body
import com.hacknyang.pvm.ui.Mascot
import com.hacknyang.pvm.ui.Page
import com.hacknyang.pvm.ui.PinPad
import com.hacknyang.pvm.ui.PvmTheme
import com.hacknyang.pvm.ui.QuietButton
import com.hacknyang.pvm.ui.Warning
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher

/**
 * Passkey screens opened by Android's passkey sheet: saving a new passkey, opening the vault to
 * list the passkeys for a site, and signing in with the one picked. The vault is opened with the
 * fingerprint or the vault password and locked again as soon as this screen closes.
 *
 * Only browsers on [PRIVILEGED] are served: they tell which web address is asking, so a passkey for
 * one site can never be used on another. Apps asking for themselves are refused for now, because
 * checking that an app belongs to a site needs that site's published app list.
 */
class PasskeyActivity : FragmentActivity() {
    companion object {
        const val ACTION_CREATE = "com.hacknyang.pvm.passkey.CREATE"
        const val ACTION_UNLOCK = "com.hacknyang.pvm.passkey.UNLOCK"
        const val ACTION_GET = "com.hacknyang.pvm.passkey.GET"
        private const val EXTRA_ITEM = "pvm.item"
        private const val EXTRA_RESPONSE = "pvm.response"
        private const val EXTRA_ORIGIN = "pvm.origin"
        private const val EXTRA_CHALLENGE = "pvm.challenge"
        private const val EXTRA_HASH = "pvm.hash"

        /** Release signing certificates of the browsers trusted to report the web address (Google's list). */
        private val BROWSERS = listOf(
            "com.android.chrome" to "F0:FD:6C:5B:41:0F:25:CB:25:C3:B5:33:46:C8:97:2F:AE:30:F8:EE:74:11:DF:91:04:80:AD:6B:2D:60:DB:83",
            "com.chrome.beta" to "DA:63:3D:34:B6:9E:63:AE:21:03:B4:9D:53:CE:05:2F:C5:F7:F3:C5:3A:AB:94:FD:C2:A2:08:BD:FD:14:24:9C",
            "com.chrome.beta" to "3D:7A:12:23:01:9A:A3:9D:9E:A0:E3:43:6A:B7:C0:89:6B:FB:4F:B6:79:F4:DE:5F:E7:C2:3F:32:6C:8F:99:4A",
            "com.sec.android.app.sbrowser" to "34:DF:0E:7A:9F:1C:F1:89:2E:45:C0:56:B4:97:3C:D8:1C:CF:14:8A:40:50:D1:1A:EA:4A:C5:A6:5F:90:0A:42",
            "org.mozilla.firefox" to "A7:8B:62:A5:16:5B:44:94:B2:FE:AD:9E:76:A2:80:D2:2D:93:7F:EE:62:51:AE:CE:59:94:46:B2:EA:31:9B:04",
            "com.microsoft.emmx" to "01:E1:99:97:10:A8:2C:27:49:B4:D5:0C:44:5D:C8:5D:67:0B:61:36:08:9D:0A:76:6A:73:82:7C:82:A1:EA:C9",
            "com.brave.browser" to "9C:2D:B7:05:13:51:5F:DB:FB:BC:58:5B:3E:DF:3D:71:23:D4:DC:67:C9:4F:FD:30:63:61:C1:D7:9B:BF:18:AC",
            "com.naver.whale" to "0B:8B:85:23:BB:4A:EF:FA:34:6E:4B:DD:4F:BF:7D:19:34:50:56:9A:A1:4A:AA:D4:AD:FD:94:A3:F7:B2:27:BB",
            "com.opera.browser" to "5D:6A:FB:F8:7F:65:2A:F0:46:47:AD:A0:DF:63:4C:F2:23:70:90:0B:16:4B:09:D5:0B:D2:3A:A2:CB:52:85:B8",
        )

        val PRIVILEGED: String = BROWSERS.groupBy({ it.first }, { it.second }).entries.joinToString(",", """{"apps":[""", "]}") { (pkg, prints) ->
            val sigs = prints.joinToString(",") { """{"build":"release","cert_fingerprint_sha256":"$it"}""" }
            """{"type":"android","info":{"package_name":"$pkg","signatures":[$sigs]}}"""
        }

        /** The web address a trusted browser reports, or null for an app or an untrusted browser. */
        fun originOf(info: CallingAppInfo?): String? = try {
            info?.getOrigin(PRIVILEGED)?.trimEnd('/')
        } catch (e: Exception) {
            null
        }
    }

    /** A checked registration request, waiting for the vault to open and the person to agree. */
    private class NewPasskey(
        val origin: String, val rpId: String, val rpName: String, val userName: String,
        val userHandle: ByteArray, val challenge: ByteArray, val exclude: Set<String>,
    )

    private sealed interface State {
        data object Checking : State
        class Locked(val bioCipher: Cipher?) : State
        class Refused(val message: Int) : State
        class Confirm(val request: NewPasskey) : State
    }

    private val session by lazy { VaultSession(File(noBackupFilesDir, "vault"), KeystoreKeyring) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var state by mutableStateOf<State>(State.Checking)
    private var busy by mutableStateOf(false)
    private var wrong by mutableStateOf(0)
    private var bioAsked = false
    private var newPasskey: NewPasskey? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setResult(Activity.RESULT_CANCELED)
        if (Build.VERSION.SDK_INT < 34) return finish()
        // A sign-in signed when the list was made needs no second unlock.
        if (intent.action == ACTION_GET && intent.getStringExtra(EXTRA_RESPONSE) != null) return answerSigned()
        setContent { PvmTheme { Screen() } }
        if (intent.action == ACTION_CREATE) {
            newPasskey = readCreateRequest()
            if (newPasskey == null) {
                state = State.Refused(R.string.passkey_refused)
                return
            }
        }
        run({
            when (val s = session.startup()) {
                is Startup.Locked -> {
                    val bio = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
                    val cipher = s.bioNonce?.takeIf { bio }?.let {
                        (KeystoreBioKey.decryptCipher(KeystoreBioKey.aliasFor(s.vaultId), it) as? KeystoreBioKey.CipherResult.Ready)?.cipher
                    }
                    State.Locked(cipher)
                }
                else -> State.Refused(R.string.autofill_open_app)
            }
        }) { state = it }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            worker.execute { session.lock() }
            finish()
        }
    }

    override fun onDestroy() {
        worker.execute { session.lock() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun <T> run(work: () -> T, then: (T) -> Unit) {
        busy = true
        worker.execute {
            val result = try { Result.success(work()) } catch (e: Exception) { Result.failure(e) }
            main.post {
                busy = false
                result.onSuccess(then).onFailure { state = State.Refused(R.string.passkey_failed) }
            }
        }
    }

    private fun done(result: Intent) {
        setResult(Activity.RESULT_OK, result)
        worker.execute { session.lock() }
        finish()
    }

    private fun failGet() {
        val result = Intent()
        PendingIntentHandler.setGetCredentialException(result, GetCredentialUnknownException())
        done(result)
    }

    private fun readCreateRequest(): NewPasskey? = try {
        val request = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent)
        val call = request?.callingRequest as? CreatePublicKeyCredentialRequest
        val origin = originOf(request?.callingAppInfo)
        if (call == null || origin == null) {
            null
        } else {
            val json = JSONObject(call.requestJson)
            val rp = json.getJSONObject("rp")
            val rpId = rp.optString("id").ifEmpty { SiteMatch.host(origin) }.lowercase()
            WebAuthn.checkOrigin(origin, rpId)
            val algs = json.optJSONArray("pubKeyCredParams")
            val es256 = algs == null || algs.length() == 0 || (0 until algs.length()).any { algs.getJSONObject(it).optInt("alg") == -7 }
            val user = json.getJSONObject("user")
            val exclude = json.optJSONArray("excludeCredentials")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id").trimEnd('=') }.toSet() }.orEmpty()
            if (!es256) {
                null
            } else {
                NewPasskey(
                    origin, rpId, rp.optString("name").ifBlank { rpId },
                    user.optString("name").ifBlank { user.optString("displayName") },
                    WebAuthn.fromB64url(user.getString("id")), WebAuthn.fromB64url(json.getString("challenge")), exclude,
                )
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun passkeys(): List<Pair<VaultItem, WebAuthn.Passkey>> =
        session.data().items.filter { it.trashedAt == null }.mapNotNull { item -> WebAuthn.Passkey.from(item.fields)?.let { item to it } }

    /** After the vault opens: what the request needs from it. */
    private fun opened(): State? {
        // onCreate already finishes below Android 14; this repeats it so the checker can see it.
        if (Build.VERSION.SDK_INT < 34) return null
        when (intent.action) {
            ACTION_CREATE -> {
                val request = newPasskey ?: return State.Refused(R.string.passkey_refused)
                val taken = passkeys().any { (_, pk) -> pk.rpId == request.rpId && WebAuthn.b64url(pk.credentialId) in request.exclude }
                return if (taken) State.Refused(R.string.passkey_exists) else State.Confirm(request)
            }
            ACTION_UNLOCK -> {
                val result = Intent()
                PendingIntentHandler.setBeginGetCredentialResponse(result, BeginGetCredentialResponse(credentialEntries = entries()))
                main.post { done(result) }
                return null
            }
            else -> {
                val response = signFor(intent.getStringExtra(EXTRA_ITEM))
                main.post { if (response == null) failGet() else answer(response) }
                return null
            }
        }
    }

    /** The passkeys that fit the site, each ready to sign in with one tap. */
    @RequiresApi(34)
    private fun entries(): List<CredentialEntry> {
        val begin = PendingIntentHandler.retrieveBeginGetCredentialRequest(intent) ?: return emptyList()
        val origin = originOf(begin.callingAppInfo)
        val all = passkeys()
        val entries = mutableListOf<CredentialEntry>()
        for (option in begin.beginGetCredentialOptions.filterIsInstance<BeginGetPublicKeyCredentialOption>()) {
            val json = runCatching { JSONObject(option.requestJson) }.getOrNull() ?: continue
            val rpId = json.optString("rpId").ifEmpty { origin?.let(SiteMatch::host).orEmpty() }.lowercase()
            if (rpId.isEmpty()) continue
            if (origin != null && runCatching { WebAuthn.checkOrigin(origin, rpId) }.isFailure) continue
            val allow = json.optJSONArray("allowCredentials")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("id").trimEnd('=') }.toSet() }.orEmpty()
            for ((item, pk) in all) {
                if (pk.rpId != rpId || (allow.isNotEmpty() && WebAuthn.b64url(pk.credentialId) !in allow)) continue
                val pending = if (origin != null) {
                    val challenge = runCatching { WebAuthn.fromB64url(json.getString("challenge")) }.getOrNull() ?: continue
                    val signed = WebAuthn.assert(pk, challenge, origin, option.clientDataHash)
                    PasskeyService.pending(this, ACTION_GET) {
                        putExtra(EXTRA_RESPONSE, signed)
                        putExtra(EXTRA_ORIGIN, origin)
                        putExtra(EXTRA_CHALLENGE, WebAuthn.b64url(challenge))
                        option.clientDataHash?.let { putExtra(EXTRA_HASH, WebAuthn.b64url(it)) }
                    }
                } else {
                    PasskeyService.pending(this, ACTION_GET) { putExtra(EXTRA_ITEM, item.id.toString()) }
                }
                entries += PublicKeyCredentialEntry.Builder(this, pk.userName.ifEmpty { item.title }, pending, option)
                    .setDisplayName(item.title)
                    .build()
            }
        }
        return entries
    }

    /** The final request must be the one that was signed: same web address and same challenge. */
    private fun sameRequest(): GetPublicKeyCredentialOption? {
        val request = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) ?: return null
        val origin = originOf(request.callingAppInfo) ?: return null
        val option = request.credentialOptions.filterIsInstance<GetPublicKeyCredentialOption>().firstOrNull() ?: return null
        val expected = intent.getStringExtra(EXTRA_ORIGIN)
        if (expected != null && expected != origin) return null
        return option
    }

    private fun answerSigned() {
        val option = sameRequest()
        val challenge = option?.let { runCatching { JSONObject(it.requestJson).getString("challenge").trimEnd('=') }.getOrNull() }
        val hash = option?.clientDataHash?.let(WebAuthn::b64url)
        if (option == null || challenge != intent.getStringExtra(EXTRA_CHALLENGE) || hash != intent.getStringExtra(EXTRA_HASH)) return failGet()
        answer(intent.getStringExtra(EXTRA_RESPONSE)!!)
    }

    /** Signs with the item's passkey after an unlock (when the list was made without the address). */
    private fun signFor(itemId: String?): String? {
        val request = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) ?: return null
        val origin = originOf(request.callingAppInfo) ?: return null
        val option = request.credentialOptions.filterIsInstance<GetPublicKeyCredentialOption>().firstOrNull() ?: return null
        val pk = passkeys().firstOrNull { it.first.id.toString() == itemId }?.second ?: return null
        val json = JSONObject(option.requestJson)
        val rpId = json.optString("rpId").ifEmpty { SiteMatch.host(origin) }.lowercase()
        if (pk.rpId != rpId) return null
        WebAuthn.checkOrigin(origin, rpId)
        return WebAuthn.assert(pk, WebAuthn.fromB64url(json.getString("challenge")), origin, option.clientDataHash)
    }

    private fun answer(responseJson: String) {
        val result = Intent()
        PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PublicKeyCredential(responseJson)))
        done(result)
    }

    private fun save(request: NewPasskey) = run({
        val made = WebAuthn.create(request.rpId, request.userName, request.userHandle, request.challenge, request.origin)
        val now = Instant.now()
        // Joins the saved login for the same site and account when there is one.
        val existing = session.data().items.firstOrNull {
            it.trashedAt == null && it.kind == ItemKind.LOGIN && it.username.equals(request.userName, ignoreCase = true) &&
                SiteMatch.fit(it, request.rpId, null) == SiteMatch.Fit.SURE && WebAuthn.Passkey.from(it.fields) == null
        }
        val item = existing?.copy(fields = existing.fields + made.passkey.fields())
            ?: VaultItem(
                id = UUID.randomUUID(), kind = ItemKind.LOGIN, title = request.rpName, username = request.userName,
                url = "https://${request.rpId}", createdAt = now, modifiedAt = now, fields = made.passkey.fields(),
            )
        session.saveItem(item, now)
        made.responseJson
    }) { json ->
        val result = Intent()
        PendingIntentHandler.setCreateCredentialResponse(result, CreatePublicKeyCredentialResponse(json))
        done(result)
    }

    private fun unlockWithPassword(pin: String) = run({
        when (session.unlockWithPassword(pin)) {
            is UnlockResult.Opened -> if (session.mustSetPassword) State.Refused(R.string.autofill_open_app) else opened() ?: State.Checking
            else -> null
        }
    }) { next -> if (next == null) wrong++ else state = next }

    private fun askFingerprint(cipher: Cipher) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val unlocked = result.cryptoObject?.cipher ?: return
                run({
                    when (session.unlockWithBio(KeystoreBioKey.AuthenticatedWrapper(unlocked))) {
                        is UnlockResult.Opened -> opened() ?: State.Checking
                        else -> null
                    }
                }) { next -> if (next != null) state = next }
            }
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.passkey_bio_title))
            .setSubtitle(getString(R.string.bio_prompt_subtitle))
            .setNegativeButtonText(getString(R.string.lock_password))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    @Composable
    private fun Screen() {
        BackHandler { finish() }
        val where = newPasskey?.rpId.orEmpty()
        Page(
            stringResource(R.string.passkey_title),
            busy = busy,
            header = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Mascot(40.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(stringResource(R.string.passkey_title), style = MaterialTheme.typography.titleLarge, color = Color.White)
                        if (where.isNotEmpty()) Text(where, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.72f))
                    }
                }
            },
            bottom = {
                when (val s = state) {
                    is State.Locked -> {
                        if (s.bioCipher != null) BigButton(stringResource(R.string.lock_bio), enabled = !busy) { askFingerprint(s.bioCipher) }
                        PinPad(resetKey = wrong, enabled = !busy, actionLabel = stringResource(R.string.lock_password_open), minLength = 1) { unlockWithPassword(it) }
                    }
                    is State.Confirm -> {
                        BigButton(stringResource(R.string.passkey_save), enabled = !busy) { save(s.request) }
                        QuietButton(stringResource(R.string.action_cancel)) { finish() }
                    }
                    else -> QuietButton(stringResource(R.string.action_cancel)) { finish() }
                }
            },
        ) {
            when (val s = state) {
                State.Checking -> {}
                is State.Refused -> Body(stringResource(s.message))
                is State.Locked -> {
                    LaunchedEffect(s) {
                        if (s.bioCipher != null && !bioAsked) {
                            bioAsked = true
                            askFingerprint(s.bioCipher)
                        }
                    }
                    Body(stringResource(R.string.passkey_unlock_body))
                    if (wrong > 0) Warning(stringResource(R.string.autofill_wrong))
                }
                is State.Confirm -> {
                    Body(stringResource(R.string.passkey_save_body, s.request.rpId, s.request.userName.ifEmpty { "-" }))
                    Body(stringResource(R.string.passkey_save_note))
                }
            }
        }
    }
}
