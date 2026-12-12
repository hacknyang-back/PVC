package com.hacknyang.pvm.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hacknyang.pvm.R
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.policy.PasswordRejection
import com.hacknyang.pvm.policy.VaultPasswordPolicy
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable
fun App(model: AppModel) {
    when (val screen = model.screen) {
        Screen.Loading -> Page(stringResource(R.string.app_name), busy = true, bottom = {}) {}
        Screen.Welcome -> WelcomeScreen(model)
        is Screen.NewPassword -> NewPasswordScreen(model, screen.purpose)
        Screen.CardIntro -> CardIntroScreen(model)
        is Screen.CardWrite -> CardWriteScreen(model, screen.code)
        is Screen.CardVerify -> CardVerifyScreen(model, screen)
        Screen.CardConfirmed -> CardConfirmedScreen(model)
        is Screen.BioOffer -> BioOfferScreen(model, screen.reason)
        Screen.Finish -> FinishScreen(model)
        is Screen.Locked -> LockedScreen(model, screen)
        Screen.PasswordEntry -> PasswordEntryScreen(model)
        Screen.RecoveryEntry -> RecoveryEntryScreen(model)
        Screen.Damaged -> Page(stringResource(R.string.damaged_title), busy = false, bottom = {}) {
            Warning(stringResource(R.string.damaged_body))
        }
        is Screen.Home -> HomeScreen(model, screen.summary)
    }
}

@Composable
private fun noticeText(model: AppModel): String? = when (model.notice) {
    null -> null
    Notice.PASSWORD_WRONG -> stringResource(R.string.lock_wrong, model.failuresInARow)
    Notice.DEVICE_KEY -> stringResource(R.string.lock_device_key)
    Notice.RECOVERY_WRONG -> stringResource(R.string.lock_recovery_wrong)
    Notice.CARD_MISMATCH -> stringResource(R.string.card_error_mismatch)
    Notice.CARD_INCOMPLETE -> stringResource(R.string.card_error_incomplete)
    Notice.CARD_PASSWORD -> stringResource(R.string.card_error_password)
    Notice.BIO_FAILED -> stringResource(R.string.bio_error_failed)
    Notice.BIO_ENROL -> stringResource(R.string.bio_error_enrol)
    Notice.UNEXPECTED -> stringResource(R.string.error_unexpected, model.noticeDetail)
}

@Composable
private fun NoticeBox(model: AppModel) {
    noticeText(model)?.let { Warning(it) }
}

// --- first run ---

@Composable
private fun WelcomeScreen(model: AppModel) {
    Page(
        stringResource(R.string.welcome_title),
        busy = model.busy,
        bottom = { BigButton(stringResource(R.string.welcome_start), enabled = !model.busy) { model.beginOnboarding() } },
    ) {
        Body(stringResource(R.string.welcome_body_1))
        Body(stringResource(R.string.welcome_body_2))
        Body(stringResource(R.string.welcome_body_3))
        Info(stringResource(R.string.welcome_paper))
    }
}

@Composable
private fun rejectionText(reason: PasswordRejection): String = stringResource(
    when (reason) {
        PasswordRejection.TOO_SHORT -> R.string.password_reject_too_short
        PasswordRejection.NOT_DIGITS -> R.string.password_reject_not_digits
        PasswordRejection.SAME_DIGIT -> R.string.password_reject_same_digit
        PasswordRejection.SEQUENCE -> R.string.password_reject_sequence
        PasswordRejection.REPEATED_PATTERN -> R.string.password_reject_pattern
        PasswordRejection.DATE -> R.string.password_reject_date
        PasswordRejection.COMMON -> R.string.password_reject_common
    },
)

@Composable
private fun NewPasswordScreen(model: AppModel, purpose: PasswordPurpose) {
    // Typed twice. Both values live only in this composable and vanish with it.
    var first by remember { mutableStateOf<String?>(null) }
    var rejection by remember { mutableStateOf<PasswordRejection?>(null) }
    var mismatch by remember { mutableStateOf(false) }
    var round by remember { mutableStateOf(0) }
    val again = first != null
    BackHandler(enabled = again && !model.busy) {
        first = null
        round++
    }
    Page(
        title = stringResource(
            when {
                again -> R.string.password_again_title
                purpose == PasswordPurpose.FIRST -> R.string.password_new_title
                else -> R.string.password_recovered_title
            },
        ),
        busy = model.busy,
        bottom = {
            PinPad(
                resetKey = round,
                enabled = !model.busy,
                actionLabel = stringResource(R.string.action_next),
                minLength = if (again) 1 else VaultPasswordPolicy.MIN_LENGTH,
            ) { typed ->
                val chosen = first
                if (chosen == null) {
                    rejection = VaultPasswordPolicy.check(typed, digitsOnly = true)
                    mismatch = false
                    if (rejection == null) first = typed
                    round++
                } else if (typed == chosen) {
                    model.passwordChosen(purpose, typed)
                } else {
                    first = null
                    mismatch = true
                    round++
                }
            }
        },
    ) {
        Body(
            stringResource(
                when {
                    again -> R.string.password_again_body
                    purpose == PasswordPurpose.FIRST -> R.string.password_new_body
                    else -> R.string.password_recovered_body
                },
            ),
        )
        rejection?.let { Warning(rejectionText(it)) }
        if (mismatch) Warning(stringResource(R.string.password_mismatch))
        NoticeBox(model)
    }
}

@Composable
private fun CardIntroScreen(model: AppModel) {
    var askSkip by remember { mutableStateOf(false) }
    BackHandler { if (!model.busy) model.leaveCardIntro() }
    Page(
        stringResource(R.string.card_intro_title),
        busy = model.busy,
        bottom = {
            BigButton(stringResource(R.string.card_intro_start), enabled = !model.busy) { model.startCard() }
            LinkButton(stringResource(R.string.action_later), enabled = !model.busy) { askSkip = true }
        },
    ) {
        Body(stringResource(R.string.card_intro_body_1))
        Body(stringResource(R.string.card_intro_body_2))
        Body(stringResource(R.string.card_intro_body_3))
        Info(stringResource(R.string.card_intro_body_4))
        NoticeBox(model)
    }
    if (askSkip) {
        AlertDialog(
            onDismissRequest = { askSkip = false },
            title = { Text(stringResource(R.string.card_skip_title)) },
            text = { Text(stringResource(R.string.card_skip_body)) },
            confirmButton = {
                TextButton({
                    askSkip = false
                    model.skipCard()
                }) { Text(stringResource(R.string.card_skip_confirm)) }
            },
            dismissButton = { TextButton({ askSkip = false }) { Text(stringResource(R.string.action_back)) } },
        )
    }
}

@Composable
private fun CardWriteScreen(model: AppModel, code: String) {
    KeepScreenOn()
    BackHandler {}
    Page(
        stringResource(R.string.card_write_title),
        busy = model.busy,
        bottom = { BigButton(stringResource(R.string.card_write_done), enabled = !model.busy) { model.cardWritten(code) } },
    ) {
        Body(stringResource(R.string.card_write_body))
        CodeGrid(code.split("-"), input = null, large = true)
        Info(stringResource(R.string.card_write_keep))
    }
}

@Composable
private fun CardVerifyScreen(model: AppModel, screen: Screen.CardVerify) {
    KeepScreenOn()
    val input = remember { CodeInput() }
    var askPassword by remember { mutableStateOf(false) }
    var incomplete by remember { mutableStateOf(false) }
    BackHandler {
        if (askPassword) askPassword = false else if (!model.busy) model.showCardAgain(screen.code)
    }
    if (askPassword) {
        Page(
            stringResource(R.string.card_password_title),
            busy = model.busy,
            bottom = {
                PinPad(model.notice, enabled = !model.busy, actionLabel = stringResource(R.string.action_ok), minLength = 1) { password ->
                    model.confirmCard(input.text, password)
                }
            },
        ) {
            Body(stringResource(R.string.card_password_body))
            NoticeBox(model)
        }
        // A card mismatch found at this point goes back to the digits.
        LaunchedEffect(model.notice) { if (model.notice == Notice.CARD_MISMATCH) askPassword = false }
        return
    }
    Page(
        stringResource(R.string.card_verify_title),
        busy = model.busy,
        bottom = {
            NumberPad(enabled = !model.busy, onDigit = { incomplete = false; model.dismissNotice(); input.digit(it) }, onDelete = input::delete)
            BigButton(stringResource(R.string.card_verify_check), enabled = !model.busy) {
                when {
                    !input.complete -> incomplete = true
                    screen.needPassword -> askPassword = true
                    else -> model.confirmCard(input.text, null)
                }
            }
        },
    ) {
        Body(stringResource(R.string.card_verify_body))
        CodeGrid(input.groups, input = input, large = false)
        if (incomplete) Warning(stringResource(R.string.card_error_incomplete))
        NoticeBox(model)
        LinkButton(stringResource(R.string.card_verify_show_again), enabled = !model.busy) { model.showCardAgain(screen.code) }
    }
}

@Composable
private fun CardConfirmedScreen(model: AppModel) {
    BackHandler {}
    Page(
        stringResource(R.string.card_confirmed_title),
        busy = model.busy,
        bottom = { BigButton(stringResource(R.string.action_next), enabled = !model.busy) { model.cardConfirmedSeen() } },
    ) {
        Body(stringResource(R.string.card_confirmed_body))
        Info(stringResource(R.string.key_sentence))
    }
}

@Composable
private fun BioOfferScreen(model: AppModel, reason: BioReason) {
    BackHandler { if (!model.busy) model.skipBio() }
    Page(
        stringResource(R.string.bio_offer_title),
        busy = model.busy,
        bottom = {
            BigButton(stringResource(R.string.bio_offer_enable), enabled = !model.busy) { model.enrolBio() }
            LinkButton(stringResource(if (reason == BioReason.FIRST) R.string.bio_offer_skip else R.string.action_later), enabled = !model.busy) { model.skipBio() }
        },
    ) {
        when (reason) {
            BioReason.CHANGED -> Info(stringResource(R.string.bio_offer_changed))
            BioReason.REBOUND -> Info(stringResource(R.string.bio_offer_rebound))
            else -> Unit
        }
        Body(stringResource(R.string.bio_offer_body))
        NoticeBox(model)
    }
}

@Composable
private fun FinishScreen(model: AppModel) {
    BackHandler {}
    Page(
        stringResource(R.string.finish_title),
        busy = model.busy,
        bottom = { BigButton(stringResource(R.string.finish_go), enabled = !model.busy) { model.finishOnboarding() } },
    ) {
        Info(stringResource(R.string.key_sentence))
        Body(stringResource(R.string.finish_backup))
    }
}

// --- lock screen ---

/** Seconds left of a wait that ends at [untilElapsed], ticking once a second. 0 when there is none. */
@Composable
private fun remainingSeconds(untilElapsed: Long): Long {
    var left by remember(untilElapsed) { mutableLongStateOf(maxOf(0, untilElapsed - SystemClock.elapsedRealtime())) }
    LaunchedEffect(untilElapsed) {
        while (left > 0) {
            delay(500)
            left = maxOf(0, untilElapsed - SystemClock.elapsedRealtime())
        }
    }
    return (left + 999) / 1000
}

@Composable
private fun durationText(seconds: Long): String =
    if (seconds >= 60) stringResource(R.string.duration_minutes_seconds, seconds / 60, seconds % 60) else stringResource(R.string.duration_seconds, seconds)

@Composable
private fun WaitBox(seconds: Long) {
    Warning(stringResource(R.string.lock_wait, durationText(seconds)) + "\n" + stringResource(R.string.lock_wait_card_hint))
}

@Composable
private fun LockedScreen(model: AppModel, screen: Screen.Locked) {
    val wait = remainingSeconds(model.waitUntilElapsed)
    LaunchedEffect(screen) {
        if (screen.bioReady && model.takeBioAutoPrompt()) model.unlockWithBio()
    }
    Page(
        stringResource(R.string.lock_title),
        busy = model.busy,
        bottom = {
            if (screen.bioReady) BigButton(stringResource(R.string.lock_bio), enabled = !model.busy) { model.unlockWithBio() }
            if (screen.bioReady) {
                QuietButton(stringResource(R.string.lock_password), enabled = !model.busy) { model.openPasswordEntry() }
            } else {
                BigButton(stringResource(R.string.lock_password), enabled = !model.busy) { model.openPasswordEntry() }
            }
            LinkButton(stringResource(R.string.lock_forgot), enabled = !model.busy) { model.openRecoveryEntry() }
        },
    ) {
        Body(stringResource(R.string.lock_subtitle))
        if (wait > 0) WaitBox(wait)
        NoticeBox(model)
    }
}

@Composable
private fun PasswordEntryScreen(model: AppModel) {
    val wait = remainingSeconds(model.waitUntilElapsed)
    BackHandler { if (!model.busy) model.backToLockScreen() }
    Page(
        stringResource(R.string.lock_password_title),
        busy = model.busy,
        bottom = {
            // The typed digits are dropped after every answer from the vault.
            PinPad(
                resetKey = model.failuresInARow to model.notice,
                enabled = !model.busy && wait == 0L,
                actionLabel = stringResource(R.string.lock_password_open),
                minLength = 1,
            ) { model.unlockWithPassword(it) }
            LinkButton(stringResource(R.string.lock_forgot), enabled = !model.busy) { model.openRecoveryEntry() }
        },
    ) {
        if (wait > 0) WaitBox(wait)
        NoticeBox(model)
        if (model.notice == Notice.PASSWORD_WRONG) Body(stringResource(R.string.lock_never_deleted))
    }
}

@Composable
private fun RecoveryEntryScreen(model: AppModel) {
    val input = remember { CodeInput() }
    BackHandler { if (!model.busy) model.backToLockScreen() }
    Page(
        stringResource(R.string.lock_recovery_title),
        busy = model.busy,
        bottom = {
            NumberPad(enabled = !model.busy, onDigit = { model.dismissNotice(); input.digit(it) }, onDelete = input::delete)
            BigButton(stringResource(R.string.lock_recovery_open), enabled = !model.busy) { model.unlockWithRecovery(input.text) }
        },
    ) {
        Body(stringResource(R.string.lock_recovery_body))
        CodeGrid(input.groups, input = input, large = false)
        NoticeBox(model)
    }
}

// --- home ---

@Composable
private fun StatusLine(ok: Boolean, text: String) {
    // The mark carries the state as text, not only as colour.
    Text((if (ok) "✓ " else "! ") + text, style = MaterialTheme.typography.bodyLarge, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
}

@Composable
private fun HomeScreen(model: AppModel, summary: HomeSummary) {
    var showFailures by remember(summary) { mutableStateOf(summary.failures != null) }
    var showPrevious by remember(summary) { mutableStateOf(summary.usedPreviousFile) }
    BackHandler { model.lock(byOwner = true) }
    Page(
        stringResource(R.string.home_title),
        busy = model.busy,
        bottom = { QuietButton(stringResource(R.string.home_lock)) { model.lock(byOwner = true) } },
    ) {
        if (!summary.cardConfirmed) {
            Warning(stringResource(R.string.home_card_missing_title) + "\n" + stringResource(R.string.home_card_missing_body))
            BigButton(stringResource(R.string.home_card_missing_action), enabled = !model.busy) { model.openCardIntro() }
        }
        if (!summary.bioOn && summary.bioAvailable) {
            Body(stringResource(R.string.home_bio_body))
            QuietButton(stringResource(R.string.home_bio_action), enabled = !model.busy) { model.openBioOffer() }
        }
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((kind, label) in listOf(
                    ItemKind.LOGIN to R.string.home_kind_login,
                    ItemKind.LIFE to R.string.home_kind_life,
                    ItemKind.DEVICE to R.string.home_kind_device,
                    ItemKind.NOTE to R.string.home_kind_note,
                )) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.home_count, summary.counts[kind] ?: 0), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        Text(stringResource(R.string.home_empty_note), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.home_status_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        StatusLine(summary.deviceBound, stringResource(if (summary.deviceBound) R.string.home_status_bound else R.string.home_status_unbound))
        StatusLine(summary.cardConfirmed, stringResource(if (summary.cardConfirmed) R.string.home_status_card_ok else R.string.home_status_card_missing))
        Text(
            (if (summary.bioOn) "✓ " else "- ") + stringResource(if (summary.bioOn) R.string.home_status_bio_on else R.string.home_status_bio_off),
            style = MaterialTheme.typography.bodyLarge,
        )
        NoticeBox(model)
    }
    val failures = summary.failures
    if (showFailures && failures != null) {
        val last = failures.timesMs.lastOrNull()?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) } ?: "-"
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.home_failures_title)) },
            text = { Text(stringResource(R.string.home_failures_body, failures.count, last)) },
            confirmButton = {
                TextButton({
                    showFailures = false
                    model.failuresSeen()
                }) { Text(stringResource(R.string.action_ok)) }
            },
        )
    } else if (showPrevious) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.home_previous_title)) },
            text = { Text(stringResource(R.string.home_previous_body)) },
            confirmButton = { TextButton({ showPrevious = false }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}
