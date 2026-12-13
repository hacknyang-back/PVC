package com.hacknyang.pvm.ui

import com.hacknyang.pvm.domain.ItemTemplates
import com.hacknyang.pvm.domain.ItemField
import androidx.compose.runtime.mutableStateListOf
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.os.PersistableBundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.hacknyang.pvm.backup.BackupFormatException
import com.hacknyang.pvm.backup.KdbxBackup
import com.hacknyang.pvm.domain.BackupAttempt
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.keys.KeystoreBioKey
import com.hacknyang.pvm.keys.KeystoreDeviceKey
import com.hacknyang.pvm.session.PasswordChange
import com.hacknyang.pvm.keys.KeystoreKeyring
import com.hacknyang.pvm.policy.RecoveryCode
import com.hacknyang.pvm.session.CardResult
import com.hacknyang.pvm.session.FailureReport
import com.hacknyang.pvm.session.Startup
import com.hacknyang.pvm.session.UnlockResult
import com.hacknyang.pvm.session.VaultSession
import com.hacknyang.pvm.policy.PasswordHealth
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher

private const val CLIP_LABEL = "금고냥"
private const val CLIP_CLEAR_MS = 30_000L

enum class PasswordPurpose { FIRST, AFTER_RECOVERY, RESTORE, CHANGE }

enum class HomeFilter { ALL, FAVORITE, LOGIN, LIFE, DEVICE, NOTE, CARD, IDENTITY, WIFI }

enum class BioReason { FIRST, CHANGED, REBOUND, FROM_HOME }

enum class CopyWhat { USERNAME, PASSWORD, OTHER }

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
    RESTORE_WRONG,
    RESTORE_NOT_BACKUP,
    RESTORE_TOO_LARGE,
    RESTORE_READ,
    PRINT_FAILED,
    PICKER_MISSING,
    IMPORT_NOT_LIST,
    UNEXPECTED,
}

/** Groups typed back from a printed card (ADR-024). */
const val PRINTED_CHECK_GROUPS = 3

/**
 * What the protection page shows (spec 2.7 security status). [keyLevel] null: not tied to this
 * phone. [internet] null: the permission list could not be read.
 */
class SecurityStatus(val home: HomeSummary, val keyLevel: KeystoreDeviceKey.Level?, val internet: Boolean?, val hasArchive: Boolean)

/** What a picked backup file is for: a real restore, or practice that changes nothing (spec 3.6). */
enum class RestoreMode { RESTORE, PRACTICE }

class HomeSummary(
    /** Items outside the trash: favourites first, then by title. */
    val items: List<VaultItem>,
    /** When each item was last copied or opened on this phone. */
    val lastUsed: Map<UUID, Instant>,
    val trashCount: Int,
    val cardConfirmed: Boolean,
    val deviceBound: Boolean,
    val bioOn: Boolean,
    val bioAvailable: Boolean,
    val failures: FailureReport?,
    val usedPreviousFile: Boolean,
    /** The newest backup confirmed as saved, or null. */
    val lastBackup: BackupAttempt?,
    val changedSinceBackup: Boolean,
)

/** What a backup holds, without any of its secrets. */
class RestoreSummary(
    val fileName: String,
    val createdAtMs: Long?,
    val dataRevision: Long?,
    val activeCount: Int,
    val trashedCount: Int,
    val unsupported: List<String>,
)

sealed interface BackupOutcome {
    /** [verified] false: the place could not be read again, so the copy could not be compared. */
    class Saved(val name: String, val verified: Boolean) : BackupOutcome
    data object Mismatch : BackupOutcome
    data object Failed : BackupOutcome
    data object Cancelled : BackupOutcome
    data object NoPicker : BackupOutcome
}

sealed interface Screen {
    data object Loading : Screen
    data object Welcome : Screen
    data class NewPassword(val purpose: PasswordPurpose) : Screen
    data object CardIntro : Screen

    /** [code] is the candidate recovery code. It stays in memory only while the card step is open. */
    class CardWrite(val code: String) : Screen {
        /** True once the print dialog has closed: the owner may have a printed card now. */
        var printed by mutableStateOf(false)
    }

    /** [indices] are the groups to type back: all of them, or three random ones for a printed card. */
    class CardVerify(val code: String, val needPassword: Boolean, indices: List<Int>) : Screen {
        /** Kept here, not in the composable, so a rotation does not throw away typed digits. */
        val input = CardCheckInput(code.split("-"), indices)
        val partial: Boolean = indices.size < RecoveryCode.GROUPS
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
    class Settings(val status: SecurityStatus) : Screen
    class Guard(val status: SecurityStatus, val record: GuardRecord?, val appVersion: String, val health: com.hacknyang.pvm.policy.PasswordHealth.Report) : Screen

    /** First step of "change the vault password": the current one. */
    data object CurrentPassword : Screen
    class ItemView(val item: VaultItem) : Screen

    /** The "만들기" tab. Nothing it makes is stored. */
    data object Generator : Screen
    data class ImportPreview(val fileName: String, val count: Int, val skipped: Int, val duplicates: Int, val done: Boolean = false) : Screen

    /** [original] null means a new item of [kind]. */
    class ItemEdit(val original: VaultItem?, val kind: ItemKind) : Screen {
        val draft = ItemDraft(original, kind)
    }
    class Trash(val items: List<VaultItem>) : Screen

    /** A backup file was picked; the card that opens it is typed here. */
    class RestoreCode(val fileName: String, val mode: RestoreMode) : Screen {
        val input = CodeInput()
    }

    /** [overExisting]: this phone has a vault, which will be kept as the archive. [archiveGoes]: an archive is already kept and would be deleted. */
    class RestorePreview(val summary: RestoreSummary, val overExisting: Boolean, val archiveGoes: Boolean) : Screen

    /** Recovery practice opened the backup in memory. Nothing was changed. */
    class PracticeResult(val summary: RestoreSummary) : Screen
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
    /** Home order: recently used (the default) or by name. Kept until the app process ends. */
    var byName: Boolean by mutableStateOf(false)

    /** What was copied last, to show the "copied" line; null when nothing is to be shown. */
    var copied: CopyWhat? by mutableStateOf(null)
        private set

    /** True right after a save has reached the disk. */
    var justSaved: Boolean by mutableStateOf(false)
        private set

    @Volatile private var inOnboarding = false

    /** True while the first-run steps are on screen: they show which step of four this is. */
    val onboarding: Boolean get() = inOnboarding
    @Volatile private var onboardingPassword: String? = null
    @Volatile private var bioSlotDead = false
    @Volatile private var lockedInfo: Startup.Locked? = null
    @Volatile private var usedPreviousFile = false
    @Volatile private var cardBioDropped = false
    private var bioAutoPromptDone = false

    init {
        worker.execute { File(app.noBackupFilesDir, "backup-tmp").listFiles()?.forEach { it.delete() } }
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
        // The file picker of "restore from a backup" sends the app to the background from the welcome page.
        if (screen is Screen.Welcome || screen is Screen.Loading || screen is Screen.Damaged) return
        epoch++
        busy = false
        notice = null
        failuresInARow = 0
        query = ""
        filter = HomeFilter.ALL
        copied = null
        justSaved = false
        restoreJob = null
        pendingCurrent = null
        passwordChanged = false
        holdingForPrint = false
        breach = null
        news = null
        inOnboarding = false
        onboardingPassword = null
        // The file picker of a restore or practice must not come back to a fingerprint prompt.
        bioAutoPromptDone = byOwner || pickerTicket != null
        screen = Screen.Loading
        worker.execute {
            syncBeforeLock()
            session.lock()
        }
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

    /**
     * [printed] true: the card came out of a printer, so copying mistakes are not possible and three
     * random groups are enough to show that the paper is in hand (ADR-024).
     */
    fun cardWritten(code: String, printed: Boolean) = work {
        val needPassword = onboardingPassword == null && !session.deviceBound
        val all = (0 until RecoveryCode.GROUPS).toList()
        val indices = if (printed) {
            val random = java.security.SecureRandom()
            all.toMutableList().apply { for (i in lastIndex downTo 1) java.util.Collections.swap(this, i, random.nextInt(i + 1)) }
                .take(PRINTED_CHECK_GROUPS).sorted()
        } else {
            all
        }
        show(Screen.CardVerify(code, needPassword, indices))
    }

    // --- printing the card (ADR-024) ---

    /** Sends the card to the system's print dialog. Set by the activity. */
    var printCardWith: ((String) -> Boolean)? = null

    /**
     * True while the system's print dialog is open over the card page. The activity then waits a
     * little before locking, because leaving would throw the card away (it is not saved anywhere).
     */
    var holdingForPrint: Boolean = false
        private set

    fun printCard(code: String) {
        val write = screen as? Screen.CardWrite ?: return
        if (write.code != code) return
        holdingForPrint = true
        if (printCardWith?.invoke(code) != true) {
            holdingForPrint = false
            notice = Notice.PRINT_FAILED
        }
    }

    /** The print dialog has closed, printed or not. */
    fun printFinished() {
        holdingForPrint = false
        (screen as? Screen.CardWrite)?.printed = true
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
        importPreview()?.let { return it }
        return home()
    }

    /** Worker thread. */
    private fun home(): Screen.Home {
        val data = session.data()
        // Favourites first, then by name.
        val active = data.items.filter { it.trashedAt == null }.sortedWith(compareBy({ !it.favorite }, { it.title.lowercase() }))
        return Screen.Home(
            HomeSummary(
                items = active,
                lastUsed = data.lastUsed,
                trashCount = data.items.size - active.size,
                cardConfirmed = data.recoveryCodeConfirmed,
                deviceBound = session.deviceBound,
                bioOn = session.hasBioSlot,
                bioAvailable = bioAvailable(),
                failures = session.failureReport(),
                usedPreviousFile = usedPreviousFile,
                lastBackup = data.backups.filter { it.savedAt != null }.maxByOrNull { it.savedAt!! },
                changedSinceBackup = data.changedSinceBackup,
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
            PasswordPurpose.RESTORE -> {
                val job = restoreJob ?: throw IllegalStateException("no backup chosen")
                val code = job.code ?: throw IllegalStateException("no card typed")
                session.restoreFromBackup(job.file, code, password, job.replaceArchive)
                restoreJob = null
                inOnboarding = true
                show(nextAfterCard(bioDropped = false))
            }
            PasswordPurpose.CHANGE -> {
                val current = pendingCurrent ?: throw IllegalStateException("current password not typed")
                pendingCurrent = null
                when (val result = session.changePassword(current, password)) {
                    PasswordChange.Changed -> {
                        val next = settings()
                        val ui: () -> Unit = {
                            passwordChanged = true
                            screen = next
                        }
                        ui
                    }
                    is PasswordChange.Wrong -> {
                        val ui: () -> Unit = {
                            failuresInARow = result.failuresInARow
                            setWait(result.waitMs)
                            notice = Notice.PASSWORD_WRONG
                            screen = Screen.CurrentPassword
                        }
                        ui
                    }
                    is PasswordChange.MustWait -> {
                        val ui: () -> Unit = {
                            setWait(result.remainingMs)
                            screen = Screen.CurrentPassword
                        }
                        ui
                    }
                    PasswordChange.DeviceKeyUnavailable -> {
                        val ui: () -> Unit = {
                            notice = Notice.DEVICE_KEY
                            screen = Screen.CurrentPassword
                        }
                        ui
                    }
                }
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

    // --- settings and protection status ---

    /** The current password typed for a change. Memory only; dropped on lock and once used. */
    @Volatile private var pendingCurrent: String? = null

    /** True right after the vault password was changed, for the line on the settings page. */
    var passwordChanged: Boolean by mutableStateOf(false)
        private set

    fun openSettings() = work { show(settings()) }

    fun openGenerator() {
        copied = null
        screen = Screen.Generator
    }

    /** "금고냥은 이렇게 지켜요": the same live status, plus the shipped verification record. */
    fun openGuard() = work {
        val status = settings().status
        val app = getApplication<Application>()
        val version = try {
            app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?"
        } catch (e: Exception) {
            "?"
        }
        val health = com.hacknyang.pvm.policy.PasswordHealth.check(session.data().items, java.time.Instant.now())
        show(Screen.Guard(status, GuardRecord.load(app), version, health))
    }

    /** Worker thread. Reads the state as the system reports it; nothing is guessed. */
    private fun settings(): Screen.Settings {
        val summary = home().summary
        val level = if (summary.deviceBound) {
            KeystoreDeviceKey.aliasesFor(session.vaultId).map(KeystoreDeviceKey::level).firstOrNull() ?: KeystoreDeviceKey.Level.UNKNOWN
        } else {
            null
        }
        val internet = try {
            val app = getApplication<Application>()
            @Suppress("DEPRECATION")
            val info = app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
            info.requestedPermissions?.contains(android.Manifest.permission.INTERNET) ?: false
        } catch (e: Exception) {
            null
        }
        return Screen.Settings(SecurityStatus(summary, level, internet, session.hasArchive))
    }

    fun openChangePassword() {
        notice = null
        passwordChanged = false
        screen = Screen.CurrentPassword
    }

    fun currentPasswordTyped(password: String) {
        pendingCurrent = password
        notice = null
        screen = Screen.NewPassword(PasswordPurpose.CHANGE)
    }

    fun leaveChangePassword() {
        pendingCurrent = null
        notice = null
        openSettings()
    }

    /** Turns fingerprint unlocking off: the slot leaves the file and its key leaves the key store. */
    fun turnOffBio() = work {
        session.removeBio()
        KeystoreBioKey.delete(KeystoreBioKey.aliasFor(session.vaultId))
        show(settings())
    }

    // --- items ---

    fun goHome() = work {
        val next = home()
        val ui: () -> Unit = {
            copied = null
            screen = next
        }
        ui
    }

    fun openItem(item: VaultItem) {
        copied = null
        justSaved = false
        screen = Screen.ItemView(item)
        markUsed(item)
    }

    /** Remembers the use for the "recently used" order. Never shown as an error: it is only an order. */
    private fun markUsed(item: VaultItem) {
        worker.execute {
            try { session.markUsed(item.id) } catch (e: Exception) { /* locked meanwhile, or the write failed */ }
        }
    }

    fun newItem(kind: ItemKind) {
        screen = Screen.ItemEdit(null, kind)
    }

    /** One item holds one account, as in KeePass; a second account on the same site is a new item with the same name and address. */
    fun newItemLike(item: VaultItem) {
        screen = Screen.ItemEdit(null, item.kind).also {
            it.draft.title = item.title
            it.draft.url = item.url
        }
    }

    fun editItem(item: VaultItem) {
        screen = Screen.ItemEdit(item, item.kind)
    }

    fun saveItem(item: VaultItem) = work {
        session.saveItem(item)
        val stored = Screen.ItemView(session.data().items.first { it.id == item.id })
        val ui: () -> Unit = {
            copied = null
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
        copied = null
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
    fun copy(item: VaultItem, what: CopyWhat) = copyText(item, if (what == CopyWhat.PASSWORD) item.password else item.username, what)

    /** Copies [text] from [item] as sensitive, and tries to clear it after 30 seconds. */
    fun copyText(item: VaultItem?, text: String, what: CopyWhat = CopyWhat.OTHER) {
        if (item != null) markUsed(item)
        val clip = ClipData.newPlainText(CLIP_LABEL, text)
        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        getApplication<Application>().getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        copied = what
        main.removeCallbacks(clearClipboard)
        main.postDelayed(clearClipboard, CLIP_CLEAR_MS)
    }

    // --- restore from a backup, and recovery practice ---

    /**
     * [overExisting]: started from the settings of an open vault; the file picker locked the vault.
     * [replaceArchive]: the owner confirmed that the vault kept from an earlier restore may go.
     */
    private class RestoreJob(
        val file: ByteArray,
        val fileName: String,
        val mode: RestoreMode,
        val overExisting: Boolean,
        var code: String? = null,
        var replaceArchive: Boolean = false,
    )

    /**
     * Set when the owner, with the vault open, asks to pick a backup file. Opening the picker locks
     * the vault (ADR-019); this lets the one answer of that picker through. Used once.
     */
    @Volatile private var pickerTicket: RestoreMode? = null

    /** The picked file and, once typed, the card's code. Dropped on lock and when the restore ends. */
    @Volatile private var restoreJob: RestoreJob? = null

    /** Opens the system's file picker. Set by the activity. */
    var openBackupFrom: (() -> Boolean)? = null

    fun startRestore(mode: RestoreMode = RestoreMode.RESTORE) {
        notice = null
        // Only from an open vault (its settings); the welcome page needs no ticket.
        pickerTicket = if (screen is Screen.Settings) mode else null
        if (openBackupFrom?.invoke() != true) {
            pickerTicket = null
            notice = Notice.RESTORE_READ
        }
    }

    /** The picker closed without a file. */
    fun pickerClosed() {
        importTicket = false
        pickerTicket = null
    }

    /** The picked file is read into memory with a size limit. Nothing is parsed until the card is typed. */
    fun restoreSource(uri: Uri?) {
        if (importTicket) {
            importTicket = false
            importSource(uri)
            return
        }
        val ticket = pickerTicket
        pickerTicket = null
        if (uri == null) return
        val (mode, overExisting) = when {
            ticket != null -> ticket to true
            screen is Screen.Welcome -> RestoreMode.RESTORE to false
            else -> return
        }
        work {
            val resolver = getApplication<Application>().contentResolver
            val limit = KdbxBackup.MAX_FILE_SIZE + 1
            val bytes = try {
                resolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    while (out.size() < limit) {
                        val n = input.read(chunk, 0, minOf(chunk.size, limit - out.size()))
                        if (n < 0) break
                        out.write(chunk, 0, n)
                    }
                    out.toByteArray()
                }
            } catch (e: Exception) {
                null
            }
            val name = try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (e: Exception) {
                null
            } ?: "?"
            when {
                bytes == null || bytes.isEmpty() -> fail(Notice.RESTORE_READ)
                bytes.size > KdbxBackup.MAX_FILE_SIZE -> fail(Notice.RESTORE_TOO_LARGE)
                else -> {
                    restoreJob = RestoreJob(bytes, name, mode, overExisting)
                    show(Screen.RestoreCode(name, mode))
                }
            }
        }
    }

    fun restoreCodeEntered(typed: String) {
        val job = restoreJob ?: return
        when (val parsed = RecoveryCode.parse(typed)) {
            RecoveryCode.ParseResult.Incomplete -> notice = Notice.CARD_INCOMPLETE
            is RecoveryCode.ParseResult.CheckFailed -> notice = Notice.CARD_MISMATCH
            is RecoveryCode.ParseResult.Valid -> work {
                try {
                    val preview = session.previewBackup(job.file, parsed.canonical)
                    val summary = RestoreSummary(
                        job.fileName, preview.createdAt?.toEpochMilli(), preview.dataRevision,
                        preview.activeCount, preview.trashedCount, preview.unsupported,
                    )
                    if (job.mode == RestoreMode.PRACTICE) {
                        // Practice ends here: the opened copy is dropped and nothing is kept.
                        restoreJob = null
                        show(Screen.PracticeResult(summary))
                    } else {
                        job.code = parsed.canonical
                        show(Screen.RestorePreview(summary, job.overExisting, job.overExisting && session.hasArchive))
                    }
                } catch (e: BackupFormatException) {
                    fail(
                        when (e.reason) {
                            BackupFormatException.Reason.WRONG_CODE_OR_DAMAGED -> Notice.RESTORE_WRONG
                            BackupFormatException.Reason.TOO_LARGE, BackupFormatException.Reason.EXPANDS_TOO_LARGE -> Notice.RESTORE_TOO_LARGE
                            else -> Notice.RESTORE_NOT_BACKUP
                        },
                    )
                }
            }
        }
    }

    /** [replaceArchive]: given only after the separate "the kept vault will be deleted" question (ADR-005). */
    fun restoreApproved(replaceArchive: Boolean = false) {
        val job = restoreJob ?: return
        if (job.code == null) return
        job.replaceArchive = replaceArchive
        screen = Screen.NewPassword(PasswordPurpose.RESTORE)
    }

    fun cancelRestore() {
        restoreJob = null
        notice = null
        // Back to wherever this phone stands: the welcome page, or the lock screen of its vault.
        start()
    }

    /** Back to the lock screen after practice: the vault was locked by the file picker. */
    fun practiceDone() {
        notice = null
        start()
    }

    /** Swaps the open vault and the archive, then locks: the vault that came back opens with its own password. */
    fun revertToArchive() = work {
        session.revertToArchive()
        val ui: () -> Unit = { lock(byOwner = true) }
        ui
    }

    /** Deletes the archive after the owner's separate yes, with its fingerprint key when it had its own. */
    fun deleteArchive() = work {
        val goneId = session.deleteArchive()
        if (goneId != null) KeystoreBioKey.delete(KeystoreBioKey.aliasFor(goneId))
        show(settings())
    }

    // --- backup ---

    private class BackupJob(val attemptId: UUID, val file: File, val sha256: String)

    private val backupTemp = File(app.noBackupFilesDir, "backup-tmp")

    /** The encrypted file waiting for a destination. Survives a lock: it holds no plaintext. */
    @Volatile private var backupJob: BackupJob? = null

    /** Opens the system's "save to" picker with the suggested file name. Set by the activity. */
    var saveBackupTo: ((String) -> Boolean)? = null

    var backupOutcome: BackupOutcome? by mutableStateOf(null)
        private set
    var backupCopying: Boolean by mutableStateOf(false)
        private set

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Step 1 (unlocked): build and verify the encrypted file, then ask where to put it. */
    fun startBackup() = work {
        backupTemp.listFiles()?.forEach { it.delete() }
        backupTemp.mkdirs()
        val prepared = session.prepareBackup()
        val file = File(backupTemp, "${prepared.attemptId}.kdbx")
        file.writeBytes(prepared.file)
        check(sha256(file.readBytes()) == prepared.sha256) { "temp file differs" }
        backupJob = BackupJob(prepared.attemptId, file, prepared.sha256)
        val name = "금고냥-백업-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".kdbx"
        val ui: () -> Unit = {
            if (saveBackupTo?.invoke(name) != true) backupDestination(null, pickerMissing = true)
        }
        ui
    }

    /**
     * Steps 3 to 5: copy the encrypted bytes to the chosen place, read them back and compare. The
     * vault is usually locked by now (the picker sent the app to the background); no secret is needed.
     */
    fun backupDestination(uri: Uri?, pickerMissing: Boolean = false) {
        val job = backupJob ?: return
        backupJob = null
        if (uri == null) {
            worker.execute { job.file.delete() }
            backupOutcome = if (pickerMissing) BackupOutcome.NoPicker else BackupOutcome.Cancelled
            return
        }
        backupCopying = true
        worker.execute {
            val resolver = getApplication<Application>().contentResolver
            val outcome: BackupOutcome = try {
                val bytes = job.file.readBytes()
                (resolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")).use { it.write(bytes) }
                val readBack: Boolean? = try {
                    resolver.openInputStream(uri)?.use { input ->
                        val limit = bytes.size + 1
                        val out = ByteArrayOutputStream(limit)
                        val chunk = ByteArray(64 * 1024)
                        while (out.size() < limit) {
                            val n = input.read(chunk, 0, minOf(chunk.size, limit - out.size()))
                            if (n < 0) break
                            out.write(chunk, 0, n)
                        }
                        sha256(out.toByteArray()) == job.sha256
                    }
                } catch (e: Exception) {
                    null
                }
                if (readBack == false) {
                    BackupOutcome.Mismatch
                } else {
                    val name = try {
                        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0) else null
                        }
                    } catch (e: Exception) {
                        null
                    } ?: "?"
                    session.recordBackupSaved(job.attemptId, name, readBack)
                    BackupOutcome.Saved(name, verified = readBack == true)
                }
            } catch (e: Exception) {
                BackupOutcome.Failed
            } finally {
                job.file.delete()
            }
            main.post {
                backupCopying = false
                backupOutcome = outcome
            }
        }
    }

    fun backupOutcomeSeen() {
        backupOutcome = null
        // If the vault was opened again meanwhile, the home page shows the new backup state.
        if (screen is Screen.Home) goHome()
    }

    // --- automatic backup to a file the owner picked once (Google Drive or any other place) ---

    /** What the settings row shows. Nothing secret: the place's name and when it was last written. */
    data class SyncState(val placeName: String, val savedAt: Long?, val ok: Boolean)

    /** uri | place name | data revision written | time | 1 or 0. Holds no secret. */
    private val syncFile = File(app.noBackupFilesDir, "sync-target")

    var pickSyncTarget: ((String) -> Boolean)? = null

    var syncState: SyncState? by mutableStateOf(readSync()?.let { SyncState(it[1], it[3].toLongOrNull()?.takeIf { t -> t > 0 }, it[4] == "1") })
        private set

    private fun readSync(): List<String>? = try {
        syncFile.takeIf { it.exists() }?.readText(Charsets.UTF_8)?.split("|")?.takeIf { it.size == 5 }
    } catch (e: IOException) {
        null
    }

    private fun writeSync(parts: List<String>) {
        syncFile.writeText(parts.joinToString("|"), Charsets.UTF_8)
        val s = SyncState(parts[1], parts[3].toLongOrNull()?.takeIf { it > 0 }, parts[4] == "1")
        main.post { syncState = s }
    }

    fun startSyncSetup() {
        if (pickSyncTarget?.invoke("금고냥-자동백업.kdbx") != true) notice = Notice.PICKER_MISSING
    }

    /** The place was picked. It is written at the next lock, because only an open vault can make the file. */
    fun syncTargetChosen(uri: Uri?) {
        if (uri == null) return
        val resolver = getApplication<Application>().contentResolver
        val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            notice = Notice.PICKER_MISSING
            return
        }
        worker.execute {
            readSync()?.let { old -> runCatching { resolver.releasePersistableUriPermission(Uri.parse(old[0]), flags) } }
            writeSync(listOf(uri.toString(), placeName(uri).replace("|", " "), "-1", "0", "1"))
        }
    }

    fun stopSync() {
        worker.execute {
            readSync()?.let { old ->
                val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                runCatching { getApplication<Application>().contentResolver.releasePersistableUriPermission(Uri.parse(old[0]), flags) }
            }
            syncFile.delete()
            main.post { syncState = null }
        }
    }

    private fun placeName(uri: Uri): String = try {
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) {
        null
    } ?: "?"

    /**
     * Runs on the worker just before the vault locks: when anything changed since the last write, the
     * same encrypted backup file as "make a backup" (opened only with the recovery card) replaces the
     * one in the chosen place, is read back and compared. Any failure leaves the vault as it is.
     */
    private fun syncBeforeLock() {
        val parts = readSync() ?: return
        try {
            val data = session.data()
            if (!data.recoveryCodeConfirmed || parts[2] == data.dataRevision.toString()) return
            val prepared = session.prepareBackup()
            val uri = Uri.parse(parts[0])
            val resolver = getApplication<Application>().contentResolver
            (resolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")).use { it.write(prepared.file) }
            val same = resolver.openInputStream(uri)?.use { sha256(it.readBytes()) == prepared.sha256 } == true
            session.recordBackupSaved(prepared.attemptId, parts[1], same)
            writeSync(listOf(parts[0], parts[1], if (same) data.dataRevision.toString() else "-1", System.currentTimeMillis().toString(), if (same) "1" else "0"))
        } catch (e: Exception) {
            // Locked already, no recovery card yet, or the place is gone: try again next time.
            if (e !is IllegalStateException) writeSync(listOf(parts[0], parts[1], "-1", parts[3], "0"))
        }
    }

    // --- leak check (Have I Been Pwned, only 5 letters of each fingerprint leave the phone) ---

    sealed interface Breach {
        data object Checking : Breach
        data object Failed : Breach
        /** Items found in a known leak, with how many times; dropped at the next lock. */
        class Done(val found: List<Pair<VaultItem, Int>>, val checked: Int) : Breach
    }

    var breach: Breach? by mutableStateOf(null)
        private set

    fun checkBreaches() {
        if (breach == Breach.Checking) return
        breach = Breach.Checking
        val started = epoch
        worker.execute {
            // Fingerprints are made while the vault is open; the network wait happens off the vault's thread.
            val items = try { PasswordHealth.checkedItems(session.data().items) } catch (e: Exception) { emptyList() }
            val hashes = items.associate { it.id.toString() to com.hacknyang.pvm.policy.BreachCheck.sha1Hex(it.password) }
            Thread {
                val result: Breach = try {
                    val counts = com.hacknyang.pvm.policy.BreachCheck.check(hashes)
                    Breach.Done(items.mapNotNull { item -> counts[item.id.toString()]?.takeIf { it > 0 }?.let { item to it } }, items.size)
                } catch (e: Exception) {
                    Breach.Failed
                }
                main.post { if (epoch == started) breach = result }
            }.start()
        }
    }

    // --- site news: whole public lists downloaded, compared on the phone ---

    sealed interface News {
        data object Loading : News
        data object Failed : News
        class Done(val breached: List<Pair<VaultItem, com.hacknyang.pvm.policy.SiteNews.Breach>>, val canAddCodes: List<VaultItem>) : News
    }

    var news: News? by mutableStateOf(null)
        private set

    fun loadSiteNews() {
        if (news == News.Loading) return
        news = News.Loading
        val started = epoch
        Thread {
            val lists = try {
                val b = org.json.JSONArray(com.hacknyang.pvm.policy.SiteNews.get(com.hacknyang.pvm.policy.SiteNews.BREACHES_URL))
                val breaches = (0 until b.length()).mapNotNull { i ->
                    val o = b.getJSONObject(i)
                    if (o.optBoolean("IsSpamList") || o.optBoolean("IsFabricated") || o.optBoolean("IsRetired")) return@mapNotNull null
                    val added = runCatching { java.time.Instant.parse(o.getString("AddedDate")) }.getOrNull() ?: return@mapNotNull null
                    com.hacknyang.pvm.policy.SiteNews.Breach(o.optString("Title"), o.optString("Domain"), added)
                }
                val t = org.json.JSONArray(com.hacknyang.pvm.policy.SiteNews.get(com.hacknyang.pvm.policy.SiteNews.TOTP_SITES_URL))
                val domains = (0 until t.length()).flatMap { i ->
                    val o = t.optJSONArray(i)?.optJSONObject(1) ?: return@flatMap emptyList()
                    val extra = o.optJSONArray("additional-domains")
                    listOf(o.optString("domain")) + (0 until (extra?.length() ?: 0)).map { extra!!.optString(it) }
                }.filter { it.isNotBlank() }
                breaches to domains
            } catch (e: Exception) {
                null
            }
            // Comparing needs the open vault: back on the vault's thread.
            worker.execute {
                val result: News = if (lists == null) News.Failed else try {
                    val items = session.data().items
                    News.Done(com.hacknyang.pvm.policy.SiteNews.breached(items, lists.first), com.hacknyang.pvm.policy.SiteNews.canAddCodes(items, lists.second))
                } catch (e: Exception) {
                    News.Failed
                }
                main.post { if (epoch == started) news = result }
            }
        }.start()
    }

    // --- moving in from other apps (CSV lists from Chrome, Samsung Internet, Firefox, Bitwarden, ...) ---

    private class ImportJob(val bytes: ByteArray, val fileName: String, val at: Long) {
        var items: List<VaultItem> = emptyList()
    }

    @Volatile private var importTicket = false
    @Volatile private var importJob: ImportJob? = null

    fun startImport() {
        notice = null
        importTicket = true
        if (openBackupFrom?.invoke() != true) {
            importTicket = false
            notice = Notice.RESTORE_READ
        }
    }

    /** The picker locked the vault; the file is only read here and opened after the next unlock. */
    private fun importSource(uri: Uri?) {
        if (uri == null) return
        Thread {
            val resolver = getApplication<Application>().contentResolver
            val limit = 5 * 1024 * 1024
            val bytes = try {
                resolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val chunk = ByteArray(64 * 1024)
                    while (out.size() <= limit) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        out.write(chunk, 0, n)
                    }
                    out.toByteArray()
                }
            } catch (e: Exception) {
                null
            }
            if (bytes != null && bytes.isNotEmpty() && bytes.size <= limit) importJob = ImportJob(bytes, placeName(uri), SystemClock.elapsedRealtime())
        }.start()
    }

    /** Worker thread, right after an unlock: a waiting list is opened and shown before anything is added. */
    private fun importPreview(): Screen? {
        val job = importJob ?: return null
        if (SystemClock.elapsedRealtime() - job.at > 10 * 60 * 1000) {
            dropImport()
            return null
        }
        return try {
            val text = String(job.bytes, Charsets.UTF_8)
            val result = com.hacknyang.pvm.policy.CsvImport.read(text, session.data().items)
            job.bytes.fill(0)
            job.items = result.items
            Screen.ImportPreview(job.fileName, result.items.size, result.skipped, result.duplicates)
        } catch (e: Exception) {
            dropImport()
            notice = Notice.IMPORT_NOT_LIST
            null
        }
    }

    fun importApproved() = work {
        val job = importJob ?: return@work { goHome() }
        session.addItems(job.items)
        val done = Screen.ImportPreview(job.fileName, job.items.size, 0, 0, done = true)
        dropImport()
        show(done)
    }

    fun dropImport() {
        importJob?.let { it.bytes.fill(0); it.items = emptyList() }
        importJob = null
    }

    fun cancelImport() {
        dropImport()
        goHome()
    }

    override fun onCleared() {
        worker.execute { session.lock() }
        worker.shutdown()
    }
}

/** What is being typed on the edit page. Lives in memory only and goes away with the page or a lock. */
class ItemDraft(original: VaultItem?, kind: ItemKind) {
    var title by mutableStateOf(original?.title ?: "")
    var username by mutableStateOf(original?.username ?: "")
    var password by mutableStateOf(original?.password ?: "")
    var url by mutableStateOf(original?.url ?: "")
    var notes by mutableStateOf(original?.notes ?: "")
    /** The two-step key as typed or pasted; turned into an otpauth URI when saved. */
    var totp by mutableStateOf(original?.totp ?: "")
    /** Template fields of the kind, then the item's other fields. */
    val fields = mutableStateListOf<ItemField>().apply { addAll(ItemTemplates.merged(kind, original?.fields.orEmpty())) }

    private val startFields = ItemTemplates.merged(kind, original?.fields.orEmpty())

    fun setField(index: Int, value: String) {
        fields[index] = fields[index].copy(value = value)
    }

    /** Fields worth storing: template fields left empty are dropped. */
    fun storedFields(): List<ItemField> = fields.filter { it.value.isNotEmpty() }

    fun differsFrom(original: VaultItem?): Boolean =
        title != (original?.title ?: "") || username != (original?.username ?: "") || password != (original?.password ?: "") ||
            url != (original?.url ?: "") || notes != (original?.notes ?: "") || totp != (original?.totp ?: "") ||
            fields.toList() != startFields
}
