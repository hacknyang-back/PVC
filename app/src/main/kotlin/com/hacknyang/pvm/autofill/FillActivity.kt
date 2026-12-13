package com.hacknyang.pvm.autofill

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.autofill.Dataset
import android.view.WindowManager
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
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
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import com.hacknyang.pvm.R
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.keys.KeystoreBioKey
import com.hacknyang.pvm.keys.KeystoreKeyring
import com.hacknyang.pvm.policy.KoreanSearch
import com.hacknyang.pvm.policy.SiteMatch
import com.hacknyang.pvm.session.Startup
import com.hacknyang.pvm.session.UnlockResult
import com.hacknyang.pvm.session.VaultSession
import com.hacknyang.pvm.ui.BigButton
import com.hacknyang.pvm.ui.Body
import com.hacknyang.pvm.ui.LineIcons
import com.hacknyang.pvm.ui.Mascot
import com.hacknyang.pvm.ui.Page
import com.hacknyang.pvm.ui.PinPad
import com.hacknyang.pvm.ui.PvmTheme
import com.hacknyang.pvm.ui.QuietButton
import com.hacknyang.pvm.ui.SearchBox
import com.hacknyang.pvm.ui.SeriesCard
import com.hacknyang.pvm.ui.SeriesRow
import com.hacknyang.pvm.ui.Warning
import java.io.File
import java.util.concurrent.Executors
import javax.crypto.Cipher

/**
 * Opened by Android when the person taps "금고냥으로 채우기" in another app's login form. Opens the
 * vault with the fingerprint or the vault password, shows the items that fit the site first, and
 * returns the picked item's id and password to that form only. The vault is locked again as soon
 * as this screen closes or goes to the background. Nothing is written to the vault here.
 */
class FillActivity : FragmentActivity() {
    companion object {
        const val EXTRA_USERNAME_IDS = "pvm.usernameIds"
        const val EXTRA_PASSWORD_IDS = "pvm.passwordIds"
        const val EXTRA_WEB_DOMAIN = "pvm.webDomain"
        const val EXTRA_PACKAGE = "pvm.package"
    }

    private sealed interface State {
        data object Checking : State
        class Locked(val bioCipher: Cipher?) : State
        data object NoVault : State
        class Open(val sure: List<VaultItem>, val others: List<VaultItem>) : State
    }

    private val session by lazy { VaultSession(File(noBackupFilesDir, "vault"), KeystoreKeyring) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var state by mutableStateOf<State>(State.Checking)
    private var busy by mutableStateOf(false)
    private var wrong by mutableStateOf(0)
    private var query by mutableStateOf("")
    private var bioAsked = false

    private lateinit var usernameIds: List<AutofillId>
    private lateinit var passwordIds: List<AutofillId>
    private var webDomain: String? = null
    private var target: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // These extras come from this app's own PendingIntent (the activity is not exported).
        usernameIds = IntentCompat.getParcelableArrayExtra(intent, EXTRA_USERNAME_IDS, AutofillId::class.java)?.filterIsInstance<AutofillId>().orEmpty()
        passwordIds = IntentCompat.getParcelableArrayExtra(intent, EXTRA_PASSWORD_IDS, AutofillId::class.java)?.filterIsInstance<AutofillId>().orEmpty()
        webDomain = intent.getStringExtra(EXTRA_WEB_DOMAIN)
        target = intent.getStringExtra(EXTRA_PACKAGE)
        setResult(Activity.RESULT_CANCELED)
        setContent { PvmTheme { Screen() } }
        run({
            when (val s = session.startup()) {
                is Startup.Locked -> {
                    val nonce = s.bioNonce
                    val bio = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
                    val cipher = if (nonce != null && bio) {
                        (KeystoreBioKey.decryptCipher(KeystoreBioKey.aliasFor(s.vaultId), nonce) as? KeystoreBioKey.CipherResult.Ready)?.cipher
                    } else {
                        null
                    }
                    State.Locked(cipher)
                }
                else -> State.NoVault
            }
        }) { state = it }
    }

    override fun onStop() {
        super.onStop()
        // Leaving locks at once, as in the app itself; the form gets nothing.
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
                result.onSuccess(then).onFailure { state = State.NoVault }
            }
        }
    }

    private fun opened(): State.Open {
        // Accounts only: a card PIN or a door code never goes into a login form.
        val items = session.data().items.filter {
            it.trashedAt == null && it.password.isNotEmpty() && (it.kind == com.hacknyang.pvm.domain.ItemKind.LOGIN || it.kind == com.hacknyang.pvm.domain.ItemKind.DEVICE)
        }
        val fits = items.groupBy { SiteMatch.fit(it, webDomain, target) }
        return State.Open(
            sure = (fits[SiteMatch.Fit.SURE].orEmpty() + fits[SiteMatch.Fit.LIKELY].orEmpty()),
            others = fits[SiteMatch.Fit.NONE].orEmpty().sortedBy { it.title.lowercase() },
        )
    }

    private fun unlockWithPassword(pin: String) = run({
        when (val r = session.unlockWithPassword(pin)) {
            is UnlockResult.Opened -> if (session.mustSetPassword) State.NoVault else opened()
            else -> null
        }
    }) { next -> if (next == null) wrong++ else state = next }

    private fun askFingerprint(cipher: Cipher) {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val unlocked = result.cryptoObject?.cipher ?: return
                run({
                    when (session.unlockWithBio(KeystoreBioKey.AuthenticatedWrapper(unlocked))) {
                        is UnlockResult.Opened -> opened()
                        else -> null
                    }
                }) { next -> if (next != null) state = next }
            }
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.autofill_bio_title))
            .setSubtitle(getString(R.string.bio_prompt_subtitle))
            .setNegativeButtonText(getString(R.string.lock_password))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), callback).authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    /** Hands the picked item to the form: id into id fields, password into password fields. */
    private fun fill(item: VaultItem) {
        val views = RemoteViews(packageName, R.layout.autofill_item).apply { setTextViewText(R.id.autofill_text, item.title) }
        @Suppress("DEPRECATION")
        val dataset = Dataset.Builder(views).apply {
            for (id in usernameIds) setValue(id, AutofillValue.forText(item.username))
            for (id in passwordIds) setValue(id, AutofillValue.forText(item.password))
        }.build()
        setResult(Activity.RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset))
        worker.execute { session.lock() }
        finish()
    }

    @Composable
    private fun Screen() {
        BackHandler { finish() }
        val where = webDomain ?: target.orEmpty()
        Page(
            stringResource(R.string.autofill_title),
            busy = busy,
            header = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Mascot(40.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(stringResource(R.string.autofill_title), style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text(where, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.72f))
                    }
                }
            },
            bottom = {
                when (val s = state) {
                    is State.Locked -> {
                        if (s.bioCipher != null) BigButton(stringResource(R.string.lock_bio), enabled = !busy) { askFingerprint(s.bioCipher) }
                        PinPad(resetKey = wrong, enabled = !busy, actionLabel = stringResource(R.string.lock_password_open), minLength = 1) { unlockWithPassword(it) }
                    }
                    else -> QuietButton(stringResource(R.string.action_cancel)) { finish() }
                }
            },
        ) {
            when (val s = state) {
                State.Checking -> {}
                State.NoVault -> Body(stringResource(R.string.autofill_open_app))
                is State.Locked -> {
                    LaunchedEffect(s) {
                        if (s.bioCipher != null && !bioAsked) {
                            bioAsked = true
                            askFingerprint(s.bioCipher)
                        }
                    }
                    Body(stringResource(R.string.autofill_unlock_body))
                    if (wrong > 0) Warning(stringResource(R.string.autofill_wrong))
                }
                is State.Open -> {
                    SearchBox(stringResource(R.string.home_search), stringResource(R.string.home_search_hint), query) { query = it }
                    val q = query.trim()
                    val sure = s.sure.filter { q.isEmpty() || KoreanSearch.matches(it.title, q) || KoreanSearch.matches(it.username, q) }
                    val others = if (q.isEmpty()) emptyList() else s.others.filter { KoreanSearch.matches(it.title, q) || KoreanSearch.matches(it.username, q) }
                    if (sure.isNotEmpty()) {
                        SeriesCard(title = stringResource(R.string.autofill_fits)) {
                            sure.forEachIndexed { i, item -> SeriesRow(LineIcons.Key, item.title, item.username.ifEmpty { null }, first = i == 0, chevron = true) { fill(item) } }
                        }
                    } else if (q.isEmpty()) {
                        Body(stringResource(R.string.autofill_none_fit))
                    }
                    if (others.isNotEmpty()) {
                        Warning(stringResource(R.string.autofill_others_warning, where))
                        SeriesCard(title = stringResource(R.string.autofill_others)) {
                            others.forEachIndexed { i, item -> SeriesRow(LineIcons.Key, item.title, item.username.ifEmpty { null }, first = i == 0, chevron = true) { fill(item) } }
                        }
                    }
                }
            }
        }
    }
}
