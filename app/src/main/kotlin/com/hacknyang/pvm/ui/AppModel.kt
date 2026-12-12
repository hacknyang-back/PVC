package com.hacknyang.pvm.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.keys.KeystoreBioKey
import com.hacknyang.pvm.keys.KeystoreKeyring
import com.hacknyang.pvm.policy.RecoveryCode
import com.hacknyang.pvm.session.CardResult
import com.hacknyang.pvm.session.FailureReport
import com.hacknyang.pvm.session.Startup
import com.hacknyang.pvm.session.UnlockResult
import com.hacknyang.pvm.session.VaultSession
import java.io.File
import java.util.concurrent.Executors
import javax.crypto.Cipher

private const val CLIP_LABEL = "금고냥"
private const val CLIP_CLEAR_MS = 30_000L

enum class PasswordPurpose { FIRST, AFTER_RECOVERY }

enum class HomeFilter { ALL, FAVORITE, LOGIN, LIFE, DEVICE, NOTE }

enum class BioReason { FIRST, CHANGED, REBOUND, FROM_HOME }

/** Messages the screens can show. Each maps to one string resource. */
enum class Notice {
    PASSWORD_WRONG,
    DEVICE_KEY,
    RECOVERY_WRONG,
    CARD_MISMATCH,
    CARD_INCOMPLETE,
    CARD_PASSWORD,
    BIO_FAILED,
    BIO_ENROL,
    UNEXPECTED,
}

class HomeSummary(
    /** Items outside the trash, sorted by title. */
    val items: List<VaultItem>,
    val trashCount: Int,
    val cardConfirmed: Boolean,
    val deviceBound: Boolean,
    val bioOn: Boolean,
    val bioAvailable: Boolean,
    val failures: FailureReport?,
    val usedPreviousFile: Boolean,
)

sealed interface Screen {
    data object Loading : Screen
    data object Welcome : Screen
    data class NewPassword(val purpose: PasswordPurpose) : Screen
    data object CardIntro : Screen

    /** [code] is the candidate recovery code. It stays in memory only while the card step is open. */
    class CardWrite(val code: String) : Screen
    class CardVerify(val code: String, val needPassword: Boolean) : Screen {
        /** Kept here, not in the composable, so a rotation does not throw away 44 typed digits. */
        val input = CodeInput()
    }
    data object CardConfirmed : Screen
    data class BioOffer(val reason: BioReason) : Screen
    data object Finish : Screen
    class Locked(val bioReady: Boolean) : Screen
    data object PasswordEntry : Screen
    class RecoveryEntry : Screen {
        val input = CodeInput()
    }
    data object Damaged : Screen
    class Home(val summary: HomeSummary) : Screen
    class ItemView(val item: VaultItem) : Screen

    /** [original] null means a new item of [kind]. */
    class ItemEdit(val original: VaultItem?, val kind: ItemKind) : Screen {
        val draft = ItemDraft(original)
    }
    class Trash(val items: List<VaultItem>) : Screen
}

/** Asks the fingerprint sensor to unlock [cipher]. Provided by the activity while it is alive. */
fun interface BioPrompter {
    fun authenticate(cipher: Cipher, enrol: Boolean, onSuccess: (Cipher) -> Unit, onGaveUp: () -> Unit)
}

/**
 * Screen state and the single worker thread that talks to the vault. Holds no secret across a lock:
 * [lock] drops everything and goes back to the lock screen.
 */
class AppModel(app: Application) : AndroidViewModel(app) {
    private val session = VaultSession(File(app.noBackupFilesDir, "vault"), KeystoreKeyring)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Bumped on every lock. Results of work started before a lock are thrown away. */
    private var epoch = 0

    var screen: Screen by mutableStateOf(Screen.Loading)
        private set
    var busy: Boolean by mutableStateOf(false)
        private set
    var notice: Notice? by mutableStateOf(null)
        private set
    var noticeDetail: String by mutableStateOf("")
        private set

    /** Consecutive wrong passwords, for the message under the keypad. */
    var failuresInARow: Int by mutableStateOf(0)
        private set

    /** [SystemClock.elapsedRealtime] at which a password attempt may start again; 0 when no wait. */
    var waitUntilElapsed: Long by mutableStateOf(0L)
        private set

    var prompter: BioPrompter? = null

    /** Search text and filter of the home list. Forgotten on lock. */
    var query: String by mutableStateOf("")
    var filter: HomeFilter by mutableStateOf(HomeFilter.ALL)

    /** True for a moment after a copy, to show the "copied" line. */
    var copied: Boolean by mutableStateOf(false)
        private set

    /** True right after a save has reached the disk. */
    var justSaved: Boolean by mutableStateOf(false)
        private set

    @Volatile private var inOnboarding = false
    @Volatile private var onboardingPassword: String? = null
    @Volatile private var bioSlotDead = false
    @Volatile private var lockedInfo: Startup.Locked? = null
    @Volatile private var usedPreviousFile = false
    @Volatile private var cardBioDropped = false
    private var bioAutoPromptDone = false

    init {
        start()
    }

    private fun bioAvailable(): Boolean =
        BiometricManager.from(getApplication()).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS

    /** Runs [block] on the worker; the function it returns runs on the main thread unless a lock came first. */
    private fun work(block: () -> (() -> Unit)) {
        busy = true
        notice = null
        val started = epoch
        worker.execute {
            val ui: () -> Unit = try {
                block()
            } catch (t: Throwable) {
                // Class name only: exception messages never reach the screen or a log.
                val name = t.javaClass.simpleName
                val failure: () -> Unit = {
                    notice = Notice.UNEXPECTED
                    noticeDetail = name
                }
                failure
            }
            main.post {
                if (started == epoch) {
                    busy = false
                    ui()
                }
            }
        }
    }

    private fun show(next: Screen): () -> Unit = { screen = next }

    private fun fail(what: Notice): () -> Unit = { notice = what }

    fun dismissNotice() {
        notice = null
    }

    // --- start and lock ---

    private fun start() = work {
        val startup = session.startup()
        val next = lockedScreen(startup)
        val wait = if (startup is Startup.Locked) session.waitRemainingMs() else 0
        val ui: () -> Unit = {
            setWait(wait)
            screen = next
        }
        ui
    }

    /** Worker thread. */
    private fun lockedScreen(startup: Startup): Screen = when (startup) {
        Startup.NoVault -> Screen.Welcome
        Startup.Damaged -> Screen.Damaged
        is Startup.Locked -> {
            lockedInfo = startup
            val nonce = startup.bioNonce
            val cipher = if (nonce != null && bioAvailable()) {
                KeystoreBioKey.decryptCipher(KeystoreBioKey.aliasFor(startup.vaultId), nonce)
            } else {
                null
            }
            // A slot whose key is gone or invalidated is dead. The file is cleaned up after the
            // next unlock with the password or the card (ADR-002).
            bioSlotDead = nonce != null && (cipher == KeystoreBioKey.CipherResult.Missing || cipher == KeystoreBioKey.CipherResult.Invalidated)
            Screen.Locked(bioReady = cipher is KeystoreBioKey.CipherResult.Ready)
        }
    }

    private fun setWait(remainingMs: Long) {
        waitUntilElapsed = if (remainingMs > 0) SystemClock.elapsedRealtime() + remainingMs else 0
    }

    /**
     * Called when the app leaves the foreground ([byOwner] false) and by the lock button. After the
     * button the fingerprint prompt does not open by itself; after coming back to the app it does.
     */
    fun lock(byOwner: Boolean) {
        if (screen is Screen.Welcome || screen is Screen.Loading || screen is Screen.Damaged) return
        epoch++
        busy = false
        notice = null
        failuresInARow = 0
        query = ""
        filter = HomeFilter.ALL
        copied = false
        justSaved = false
        inOnboarding = false
        onboardingPassword = null
        bioAutoPromptDone = byOwner
        screen = Screen.Loading
        worker.execute { session.lock() }
        start()
    }

    /** True once per arrival at the lock screen: the fingerprint prompt opens by itself. */
    fun takeBioAutoPrompt(): Boolean {
        if (bioAutoPromptDone) return false
        bioAutoPromptDone = true
        return true
    }

    // --- navigation without vault work ---

    fun beginOnboarding() {
        inOnboarding = true
        screen = Screen.NewPassword(PasswordPurpose.FIRST)
    }

    fun openPasswordEntry() {
        notice = null
        screen = Screen.PasswordEntry
    }

    fun openRecoveryEntry() {
        notice = null
        screen = Screen.RecoveryEntry()
    }

    fun backToLockScreen() = start()

    fun openCardIntro() {
        screen = Screen.CardIntro
    }

    /** Back from the card explanation: home when it was opened from home, nowhere during first run. */
    fun leaveCardIntro() {
        if (!inOnboarding) work { show(home()) }
    }

    fun showCardAgain(code: String) {
        notice = null
        screen = Screen.CardWrite(code)
    }

    fun cardWritten(code: String) = work {
        val needPassword = onboardingPassword == null && !session.deviceBound
        show(Screen.CardVerify(code, needPassword))
    }

    // --- unlocking ---

    fun unlockWithPassword(password: String) = work {
        when (val result = session.unlockWithPassword(password)) {
            is UnlockResult.Opened -> afterUnlock(result)
            is UnlockResult.Wrong -> {
                val ui: () -> Unit = {
                    failuresInARow = result.failuresInARow
                    setWait(result.waitMs)
                    notice = Notice.PASSWORD_WRONG
                }
                ui
            }
            is UnlockResult.MustWait -> {
                val ui: () -> Unit = { setWait(result.remainingMs) }
                ui
            }
            UnlockResult.DeviceKeyUnavailable -> fail(Notice.DEVICE_KEY)
            UnlockResult.Damaged -> show(Screen.Damaged)
        }
    }

    /** Returns false when the digits are not a complete, well-formed code; nothing slow is started then. */
    fun unlockWithRecovery(typed: String) {
        when (val parsed = RecoveryCode.parse(typed)) {
            RecoveryCode.ParseResult.Incomplete -> notice = Notice.CARD_INCOMPLETE
            is RecoveryCode.ParseResult.CheckFailed -> notice = Notice.CARD_MISMATCH
            is RecoveryCode.ParseResult.Valid -> work {
                when (val result = session.unlockWithRecoveryCode(parsed.canonical)) {
                    is UnlockResult.Opened -> afterUnlock(result)
                    UnlockResult.Damaged -> show(Screen.Damaged)
                    else -> fail(Notice.RECOVERY_WRONG)
                }
            }
        }
    }

    fun unlockWithBio() {
        val info = lockedInfo ?: return
        val nonce = info.bioNonce ?: return
        val ask = prompter ?: return
        work {
            when (val cipher = KeystoreBioKey.decryptCipher(KeystoreBioKey.aliasFor(info.vaultId), nonce)) {
                is KeystoreBioKey.CipherResult.Ready -> {
                    val ui: () -> Unit = {
                        ask.authenticate(cipher.cipher, enrol = false, onSuccess = ::bioUnlocked, onGaveUp = {})
                    }
                    ui
                }
                else -> {
                    bioSlotDead = true
                    show(Screen.Locked(bioReady = false))
                }
            }
        }
    }

    private fun bioUnlocked(cipher: Cipher) = work {
        when (val result = session.unlockWithBio(KeystoreBioKey.AuthenticatedWrapper(cipher))) {
            is UnlockResult.Opened -> afterUnlock(result)
            UnlockResult.Damaged -> show(Screen.Damaged)
            else -> fail(Notice.BIO_FAILED)
        }
    }

    /** Worker thread, vault open. Decides where the owner lands. */
    private fun afterUnlock(opened: UnlockResult.Opened): () -> Unit {
        usedPreviousFile = opened.usedPreviousFile
        if (session.mustSetPassword) return show(Screen.NewPassword(PasswordPurpose.AFTER_RECOVERY))
        return show(afterKeysSettled())
    }

    /** Worker thread. Clears a dead fingerprint slot, then home or the offer to enrol again. */
    private fun afterKeysSettled(): Screen {
        if (bioSlotDead && session.hasBioSlot) {
            session.removeBio()
            KeystoreBioKey.delete(KeystoreBioKey.aliasFor(session.vaultId))
            bioSlotDead = false
            if (bioAvailable()) return Screen.BioOffer(BioReason.CHANGED)
        }
        bioSlotDead = false
        return home()
    }

    /** Worker thread. */
    private fun home(): Screen.Home {
        val data = session.data()
        val active = data.items.filter { it.trashedAt == null }.sortedBy { it.title.lowercase() }
        return Screen.Home(
            HomeSummary(
                items = active,
                trashCount = data.items.size - active.size,
                cardConfirmed = data.recoveryCodeConfirmed,
                deviceBound = session.deviceBound,
                bioOn = session.hasBioSlot,
                bioAvailable = bioAvailable(),
                failures = session.failureReport(),
                usedPreviousFile = usedPreviousFile,
            ),
        )
    }

    fun failuresSeen() {
        worker.execute { session.acknowledgeFailures() }
    }

    // --- vault password ---

    fun passwordChosen(purpose: PasswordPurpose, password: String) = work {
        when (purpose) {
            PasswordPurpose.FIRST -> {
                session.createVault(password)
                onboardingPassword = password
                show(Screen.CardIntro)
            }
            PasswordPurpose.AFTER_RECOVERY -> {
                session.setPasswordAfterRecovery(password)
                show(afterKeysSettled().let { next ->
                    // Setting a new password is a good moment to offer the fingerprint again.
                    if (next is Screen.Home && !session.hasBioSlot && bioAvailable()) Screen.BioOffer(BioReason.REBOUND) else next
                })
            }
        }
    }

    // --- recovery card ---

    fun startCard() = work {
        val code = session.newCard()
        show(Screen.CardWrite(code))
    }

    fun skipCard() = work {
        onboardingPassword = null
        show(nextAfterCard(bioDropped = false))
    }

    fun confirmCard(typed: String, password: String?) = work {
        when (val result = session.confirmCard(typed, password ?: onboardingPassword)) {
            is CardResult.Confirmed -> {
                onboardingPassword = null
                cardBioDropped = result.bioDropped
                show(Screen.CardConfirmed)
            }
            is CardResult.Mismatch -> fail(Notice.CARD_MISMATCH)
            CardResult.WrongPassword -> fail(Notice.CARD_PASSWORD)
        }
    }

    fun cardConfirmedSeen() = work { show(nextAfterCard(cardBioDropped)) }

    /** Worker thread. */
    private fun nextAfterCard(bioDropped: Boolean): Screen = when {
        inOnboarding && bioAvailable() -> Screen.BioOffer(BioReason.FIRST)
        inOnboarding -> Screen.Finish
        bioDropped && bioAvailable() -> Screen.BioOffer(BioReason.REBOUND)
        else -> home()
    }

    // --- fingerprint ---

    fun openBioOffer() {
        screen = Screen.BioOffer(BioReason.FROM_HOME)
    }

    fun enrolBio() {
        val ask = prompter ?: return
        work {
            val alias = KeystoreBioKey.aliasFor(session.vaultId)
            KeystoreBioKey.create(alias)
            when (val cipher = KeystoreBioKey.encryptCipher(alias)) {
                is KeystoreBioKey.CipherResult.Ready -> {
                    val ui: () -> Unit = {
                        ask.authenticate(cipher.cipher, enrol = true, onSuccess = ::bioEnrolled, onGaveUp = {})
                    }
                    ui
                }
                else -> fail(Notice.BIO_ENROL)
            }
        }
    }

    private fun bioEnrolled(cipher: Cipher) = work {
        session.setBio(KeystoreBioKey.AuthenticatedWrapper(cipher))
        show(afterBioOffer())
    }

    fun skipBio() = work { show(afterBioOffer()) }

    /** Worker thread. */
    private fun afterBioOffer(): Screen = if (inOnboarding) Screen.Finish else home()

    fun finishOnboarding() = work {
        inOnboarding = false
        show(home())
    }

    // --- items ---

    fun goHome() = work { show(home()) }

    fun openItem(item: VaultItem) {
        copied = false
        justSaved = false
        screen = Screen.ItemView(item)
    }

    fun newItem(kind: ItemKind) {
        screen = Screen.ItemEdit(null, kind)
    }

    fun editItem(item: VaultItem) {
        screen = Screen.ItemEdit(item, item.kind)
    }

    fun saveItem(item: VaultItem) = work {
        session.saveItem(item)
        val stored = Screen.ItemView(session.data().items.first { it.id == item.id })
        val ui: () -> Unit = {
            copied = false
            justSaved = true
            screen = stored
        }
        ui
    }

    fun previousFileSeen() {
        usedPreviousFile = false
    }

    fun setFavorite(item: VaultItem, favorite: Boolean) = work {
        session.setFavorite(item.id, favorite)
        show(Screen.ItemView(session.data().items.first { it.id == item.id }))
    }

    fun moveToTrash(item: VaultItem) = work {
        session.moveToTrash(item.id)
        show(home())
    }

    fun openTrash() = work { show(trash()) }

    fun restoreFromTrash(item: VaultItem) = work {
        session.restoreFromTrash(item.id)
        show(trash())
    }

    /** Worker thread. */
    private fun trash(): Screen.Trash =
        Screen.Trash(session.data().items.filter { it.trashedAt != null }.sortedByDescending { it.trashedAt })

    // --- clipboard ---

    private val clearClipboard = Runnable {
        val clipboard = getApplication<Application>().getSystemService(ClipboardManager::class.java)
        // In the background Android hides the clipboard from this app, so it cannot tell whether the
        // copied text is still there. It is cleared in that case too: leaving a password behind is
        // the worse outcome. A keyboard app may keep its own history; nothing here can clear that.
        val description = try { clipboard.primaryClipDescription } catch (e: SecurityException) { null }
        if (description == null || description.label == CLIP_LABEL) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }

    /** Only on the owner's tap. Marked sensitive so the system does not preview it (Android 13 and later). */
    fun copy(text: String) {
        val clip = ClipData.newPlainText(CLIP_LABEL, text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        getApplication<Application>().getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        copied = true
        main.removeCallbacks(clearClipboard)
        main.postDelayed(clearClipboard, CLIP_CLEAR_MS)
    }

    override fun onCleared() {
        worker.execute { session.lock() }
        worker.shutdown()
    }
}

/** What is being typed on the edit page. Lives in memory only and goes away with the page or a lock. */
class ItemDraft(original: VaultItem?) {
    var title by mutableStateOf(original?.title ?: "")
    var username by mutableStateOf(original?.username ?: "")
    var password by mutableStateOf(original?.password ?: "")
    var url by mutableStateOf(original?.url ?: "")
    var notes by mutableStateOf(original?.notes ?: "")

    fun differsFrom(original: VaultItem?): Boolean =
        title != (original?.title ?: "") || username != (original?.username ?: "") || password != (original?.password ?: "") ||
            url != (original?.url ?: "") || notes != (original?.notes ?: "")
}
