package com.hacknyang.pvm.ui

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.policy.PasswordRejection
import com.hacknyang.pvm.policy.VaultPasswordPolicy
import com.hacknyang.pvm.R
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun App(model: AppModel) {
    when (val screen = model.screen) {
        Screen.Loading -> Page(stringResource(R.string.app_name), busy = true, bottom = {}) {}
        Screen.Welcome -> WelcomeScreen(model)
        is Screen.NewPassword -> NewPasswordScreen(model, screen.purpose)
        Screen.CardIntro -> CardIntroScreen(model)
        is Screen.CardWrite -> CardWriteScreen(model, screen)
        is Screen.CardVerify -> CardVerifyScreen(model, screen)
        Screen.CardConfirmed -> CardConfirmedScreen(model)
        is Screen.BioOffer -> BioOfferScreen(model, screen.reason)
        Screen.Finish -> FinishScreen(model)
        is Screen.Locked -> LockedScreen(model, screen)
        Screen.PasswordEntry -> PasswordEntryScreen(model)
        is Screen.RecoveryEntry -> RecoveryEntryScreen(model, screen.input)
        Screen.Damaged -> Page(stringResource(R.string.damaged_title), busy = false, bottom = {}) {
            Warning(stringResource(R.string.damaged_body))
        }
        is Screen.Home -> HomeScreen(model, screen.summary)
        is Screen.Settings -> SettingsScreen(model, screen.status)
        is Screen.Guard -> GuardScreen(model, screen.status, screen.record, screen.appVersion, screen.health)
        is Screen.Generator -> GeneratorScreen(model)
        is Screen.ImportPreview -> ImportScreen(model, screen)
        Screen.CurrentPassword -> CurrentPasswordScreen(model, remainingSeconds(model.waitUntilElapsed)) { WaitBox(it) }
        is Screen.ItemView -> ItemViewScreen(model, screen.item)
        is Screen.ItemEdit -> ItemEditScreen(model, screen)
        is Screen.Trash -> TrashScreen(model, screen.items)
        is Screen.RestoreCode -> RestoreCodeScreen(model, screen)
        is Screen.RestorePreview -> RestorePreviewScreen(model, screen)
        is Screen.PracticeResult -> PracticeResultScreen(model, screen.summary)
    }
    BackupDialogs(model)
}

/** Shown over any page, the lock screen included: the copy of a backup ends after the vault has locked. */
@Composable
private fun BackupDialogs(model: AppModel) {
    val outcome = model.backupOutcome
    if (model.backupCopying) {
        AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text(stringResource(R.string.backup_copying)) })
    } else if (outcome != null) {
        val (title, body) = when (outcome) {
            is BackupOutcome.Saved -> stringResource(R.string.backup_done_title) to
                stringResource(if (outcome.verified) R.string.backup_done_verified else R.string.backup_done_unverified, outcome.name)
            BackupOutcome.Mismatch -> stringResource(R.string.backup_mismatch_title) to stringResource(R.string.backup_mismatch_body)
            BackupOutcome.Failed -> stringResource(R.string.backup_failed_title) to stringResource(R.string.backup_failed_body)
            BackupOutcome.Cancelled -> stringResource(R.string.backup_cancelled_title) to stringResource(R.string.backup_cancelled_body)
            BackupOutcome.NoPicker -> stringResource(R.string.backup_failed_title) to stringResource(R.string.backup_no_picker_body)
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = { TextButton({ model.backupOutcomeSeen() }) { Text(stringResource(R.string.action_ok)) } },
        )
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
    Notice.RESTORE_WRONG -> stringResource(R.string.restore_error_wrong)
    Notice.RESTORE_NOT_BACKUP -> stringResource(R.string.restore_error_not_backup)
    Notice.RESTORE_TOO_LARGE -> stringResource(R.string.restore_error_too_large)
    Notice.RESTORE_READ -> stringResource(R.string.restore_error_read)
    Notice.PRINT_FAILED -> stringResource(R.string.card_print_failed)
    Notice.IMPORT_NOT_LIST -> stringResource(R.string.import_not_list)
    Notice.PICKER_MISSING -> stringResource(R.string.sync_picker_failed)
    Notice.UNEXPECTED -> stringResource(R.string.error_unexpected, model.noticeDetail)
}

@Composable
internal fun NoticeBox(model: AppModel) {
    noticeText(model)?.let { Warning(it) }
}

// --- first run ---

@Composable
private fun WelcomeScreen(model: AppModel) {
    Page(
        stringResource(R.string.welcome_title),
        busy = model.busy,
        header = { HeroHeader(stringResource(R.string.welcome_title), null) },
        bottom = {
            BigButton(stringResource(R.string.welcome_start), enabled = !model.busy) { model.beginOnboarding() }
            LinkButton(stringResource(R.string.restore_action), enabled = !model.busy) { model.startRestore() }
        },
    ) {
        SeriesCard {
            SeriesRow(LineIcons.Lock, stringResource(R.string.welcome_row_vault), stringResource(R.string.welcome_row_vault_detail), first = true)
            SeriesRow(LineIcons.Shield, stringResource(R.string.welcome_row_offline), stringResource(R.string.welcome_row_offline_detail), tint = Brand.Good)
        }
        // The three steps really are a sequence, so they are numbered.
        SeriesCard(title = stringResource(R.string.welcome_prepare)) {
            StepRow(1, stringResource(R.string.welcome_row_password), stringResource(R.string.welcome_row_password_detail), first = true)
            StepRow(2, stringResource(R.string.welcome_row_card), stringResource(R.string.welcome_row_card_detail))
            StepRow(3, stringResource(R.string.welcome_row_bio), stringResource(R.string.welcome_row_bio_detail))
        }
        Info(stringResource(R.string.welcome_paper))
        NoticeBox(model)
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
    BackHandler(enabled = !again && purpose == PasswordPurpose.CHANGE && !model.busy) { model.leaveChangePassword() }
    Page(
        title = stringResource(
            when {
                again -> R.string.password_again_title
                purpose == PasswordPurpose.FIRST -> R.string.password_new_title
                purpose == PasswordPurpose.CHANGE -> R.string.change_new_title
                else -> R.string.password_recovered_title
            },
        ),
        busy = model.busy,
        header = if (purpose == PasswordPurpose.FIRST && model.onboarding) {
            { SetupHeader(stringResource(if (again) R.string.password_again_title else R.string.password_new_title), 1) }
        } else {
            null
        },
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
                    purpose == PasswordPurpose.RESTORE -> R.string.password_restore_body
                    purpose == PasswordPurpose.CHANGE -> R.string.change_new_body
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
        header = setupHeader(model, stringResource(R.string.card_intro_title), 2),
        bottom = {
            BigButton(stringResource(R.string.card_intro_start), enabled = !model.busy) { model.startCard() }
            LinkButton(stringResource(R.string.action_later), enabled = !model.busy) { askSkip = true }
        },
    ) {
        SeriesCard {
            SeriesRow(LineIcons.Card, stringResource(R.string.card_intro_row_key), stringResource(R.string.card_intro_body_1), first = true)
            SeriesRow(LineIcons.Pencil, stringResource(R.string.card_intro_row_write), stringResource(R.string.card_intro_body_2))
            SeriesRow(LineIcons.Check, stringResource(R.string.card_intro_row_check), stringResource(R.string.card_intro_body_3))
        }
        Warning(stringResource(R.string.card_intro_body_4))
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
private fun CardWriteScreen(model: AppModel, screen: Screen.CardWrite) {
    KeepScreenOn()
    BackHandler {}
    val code = screen.code
    var askPrint by remember { mutableStateOf(false) }
    Page(
        stringResource(R.string.card_write_title),
        busy = model.busy,
        header = setupHeader(model, stringResource(R.string.card_write_title), 2),
        bottom = {
            if (screen.printed) {
                BigButton(stringResource(R.string.card_print_got_it), enabled = !model.busy) { model.cardWritten(code, printed = true) }
                QuietButton(stringResource(R.string.card_write_done), enabled = !model.busy) { model.cardWritten(code, printed = false) }
            } else {
                BigButton(stringResource(R.string.card_write_done), enabled = !model.busy) { model.cardWritten(code, printed = false) }
                LinkButton(stringResource(R.string.card_print_action), enabled = !model.busy) { askPrint = true }
            }
        },
    ) {
        Body(stringResource(R.string.card_write_body))
        CodeGrid(code.split("-"), input = null, large = true)
        if (screen.printed) Info(stringResource(R.string.card_print_after))
        Info(stringResource(R.string.card_write_keep))
        NoticeBox(model)
    }
    if (askPrint) {
        AlertDialog(
            onDismissRequest = { askPrint = false },
            title = { Text(stringResource(R.string.card_print_title)) },
            text = { Text(stringResource(R.string.card_print_body)) },
            confirmButton = {
                TextButton({
                    askPrint = false
                    model.printCard(code)
                }) { Text(stringResource(R.string.card_print_confirm)) }
            },
            dismissButton = { TextButton({ askPrint = false }) { Text(stringResource(R.string.action_back)) } },
        )
    }
}

@Composable
private fun CardVerifyScreen(model: AppModel, screen: Screen.CardVerify) {
    KeepScreenOn()
    val input = screen.input
    var askPassword by remember { mutableStateOf(false) }
    var showWrong by remember { mutableStateOf(false) }
    BackHandler {
        if (askPassword) askPassword = false else if (!model.busy) model.showCardAgain(screen.code)
    }
    if (askPassword) {
        Page(
            stringResource(R.string.card_password_title),
            busy = model.busy,
            bottom = {
                PinPad(model.notice, enabled = !model.busy, actionLabel = stringResource(R.string.action_ok), minLength = 1) { password ->
                    model.confirmCard(screen.code, password)
                }
            },
        ) {
            Body(stringResource(R.string.card_password_body))
            NoticeBox(model)
        }
        return
    }
    val wrong = input.wrong
    Page(
        stringResource(R.string.card_verify_title),
        busy = model.busy,
        header = setupHeader(model, stringResource(R.string.card_verify_title), 2),
        bottom = {
            NumberPad(enabled = !model.busy, onDigit = { model.dismissNotice(); input.digit(it) }, onDelete = input::delete)
            BigButton(stringResource(R.string.card_verify_check), enabled = !model.busy && input.allRight) {
                // Every asked group matched the card on screen, so the card itself is what is confirmed.
                if (screen.needPassword) askPassword = true else model.confirmCard(screen.code, null)
            }
        },
    ) {
        Body(
            if (screen.partial) {
                stringResource(R.string.card_verify_body_printed, input.indices.joinToString(", ") { "${it + 1}" })
            } else {
                stringResource(R.string.card_verify_body)
            },
        )
        CardCheckGrid(input)
        if (wrong.isNotEmpty()) {
            Warning(stringResource(R.string.card_verify_wrong, wrong.joinToString(", ") { "${it + 1}" }))
            LinkButton(stringResource(R.string.card_verify_show_wrong), enabled = !model.busy) { showWrong = true }
        }
        NoticeBox(model)
    }
    if (showWrong) {
        AlertDialog(
            onDismissRequest = { showWrong = false },
            title = { Text(stringResource(R.string.card_verify_show_wrong)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.card_verify_show_wrong_body))
                    for (index in wrong) {
                        val answer = input.answer(index) ?: continue
                        Text(
                            stringResource(R.string.card_group_label, index + 1) + "   " + answer,
                            style = MaterialTheme.typography.headlineSmall,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        )
                    }
                }
            },
            confirmButton = { TextButton({ showWrong = false }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

@Composable
private fun CardConfirmedScreen(model: AppModel) {
    BackHandler {}
    Page(
        stringResource(R.string.card_confirmed_title),
        busy = model.busy,
        header = setupHeader(model, stringResource(R.string.card_confirmed_title), 2),
        bottom = { BigButton(stringResource(R.string.action_next), enabled = !model.busy) { model.cardConfirmedSeen() } },
    ) {
        DoneBadge()
        Text(stringResource(R.string.card_confirmed_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun BioOfferScreen(model: AppModel, reason: BioReason) {
    BackHandler { if (!model.busy) model.skipBio() }
    Page(
        stringResource(R.string.bio_offer_title),
        busy = model.busy,
        header = if (reason == BioReason.FIRST) setupHeader(model, stringResource(R.string.bio_offer_title), 3) else null,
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
        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(112.dp).background(Brand.AccentMist, CircleShape), contentAlignment = Alignment.Center) {
                Icon(LineIcons.Fingerprint, null, Modifier.size(60.dp), tint = Brand.AccentDeep)
            }
        }
        Text(stringResource(R.string.bio_offer_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        NoticeBox(model)
    }
}

@Composable
private fun FinishScreen(model: AppModel) {
    BackHandler {}
    Page(
        stringResource(R.string.finish_title),
        busy = model.busy,
        header = setupHeader(model, stringResource(R.string.finish_title), 4),
        bottom = { BigButton(stringResource(R.string.finish_go), enabled = !model.busy) { model.finishOnboarding() } },
    ) {
        KeyCard()
        Info(stringResource(R.string.finish_backup))
    }
}

private const val SETUP_STEPS = 4

/** The header of a first-run page: which step of four, as text and as a bar, then the title. */
@Composable
private fun SetupHeader(title: String, step: Int) {
    Text(stringResource(R.string.setup_step, step, SETUP_STEPS), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 1..SETUP_STEPS) {
            Box(Modifier.weight(1f).height(5.dp).background(if (i <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(50)))
        }
    }
    Spacer(Modifier.height(16.dp))
    Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.semantics { heading() })
}

/** A step header only while the first run is going on; the same pages opened later from settings keep the plain title. */
@Composable
private fun setupHeader(model: AppModel, title: String, step: Int): (@Composable ColumnScope.() -> Unit)? =
    if (model.onboarding) ({ SetupHeader(title, step) }) else null

/** A numbered row: used only where the rows are steps done in this order. */
@Composable
private fun StepRow(number: Int, title: String, detail: String, first: Boolean = false) {
    Column {
        if (!first) HorizontalDivider(Modifier.padding(start = 68.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Text("$number", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A large tick for a step that has just succeeded. */
@Composable
private fun DoneBadge() {
    Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(104.dp).background(Brand.Good.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(72.dp).background(Brand.Good, CircleShape), contentAlignment = Alignment.Center) {
                Icon(LineIcons.Check, null, Modifier.size(40.dp), tint = Color.White)
            }
        }
    }
}

/** The four ways in, as rows: the key sentence of the spec, one idea per line. */
@Composable
private fun KeyCard() {
    SeriesCard(title = stringResource(R.string.key_title)) {
        SeriesRow(LineIcons.Fingerprint, stringResource(R.string.key_row_bio), first = true)
        SeriesRow(LineIcons.Key, stringResource(R.string.key_row_password))
        SeriesRow(LineIcons.Card, stringResource(R.string.key_row_card))
        SeriesRow(LineIcons.Download, stringResource(R.string.key_row_backup), tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
        header = { HeroHeader(stringResource(R.string.lock_title), stringResource(R.string.lock_subtitle)) },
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
        if (wait > 0) WaitBox(wait)
        NoticeBox(model)
    }
}

/** The product line of the series, then the page title in large type: welcome and lock screens. */
@Composable
private fun HeroHeader(title: String, subtitle: String?) {
    // The one place the cat stands large: welcome and lock. Centred, on the light page.
    Column(Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 12.dp, end = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Mascot(84.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            buildAnnotatedString {
                append("HackNyang ")
                withStyle(SpanStyle(color = Brand.Mark)) { append("PVC") }
            },
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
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
private fun RecoveryEntryScreen(model: AppModel, input: CodeInput) {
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


// --- restore from a backup ---

@Composable
private fun RestoreCodeScreen(model: AppModel, screen: Screen.RestoreCode) {
    val input = screen.input
    KeepScreenOn()
    BackHandler { if (!model.busy) model.cancelRestore() }
    Page(
        stringResource(if (screen.mode == RestoreMode.PRACTICE) R.string.practice_code_title else R.string.restore_code_title),
        busy = model.busy,
        bottom = {
            NumberPad(enabled = !model.busy, onDigit = { model.dismissNotice(); input.digit(it) }, onDelete = input::delete)
            BigButton(stringResource(R.string.restore_code_open), enabled = !model.busy) { model.restoreCodeEntered(input.text) }
        },
    ) {
        SeriesCard {
            SeriesRow(LineIcons.Download, screen.fileName, stringResource(R.string.restore_code_hint), first = true)
        }
        CodeGrid(input.groups, input = input, large = false)
        NoticeBox(model)
    }
}

@Composable
private fun RestorePreviewScreen(model: AppModel, screen: Screen.RestorePreview) {
    val summary = screen.summary
    var askArchive by remember(screen) { mutableStateOf(false) }
    BackHandler { model.cancelRestore() }
    Page(
        stringResource(R.string.restore_preview_title),
        busy = model.busy,
        bottom = {
            BigButton(stringResource(R.string.restore_preview_apply), enabled = !model.busy) {
                // The kept vault is deleted only on a separate yes (ADR-005).
                if (screen.archiveGoes) askArchive = true else model.restoreApproved()
            }
            QuietButton(stringResource(R.string.action_cancel), enabled = !model.busy) { model.cancelRestore() }
        },
    ) {
        BackupSummaryLines(summary)
        if (screen.overExisting) Info(stringResource(R.string.restore_over_keeps))
        Info(stringResource(R.string.restore_preview_next))
    }
    if (askArchive) {
        AlertDialog(
            onDismissRequest = { askArchive = false },
            title = { Text(stringResource(R.string.restore_archive_goes_title)) },
            text = { Text(stringResource(R.string.restore_archive_goes_body)) },
            confirmButton = {
                TextButton({
                    askArchive = false
                    model.restoreApproved(replaceArchive = true)
                }) { Text(stringResource(R.string.restore_archive_goes_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ askArchive = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun PracticeResultScreen(model: AppModel, summary: RestoreSummary) {
    BackHandler { model.practiceDone() }
    Page(
        stringResource(R.string.practice_done_title),
        busy = model.busy,
        bottom = { BigButton(stringResource(R.string.action_ok), enabled = !model.busy) { model.practiceDone() } },
    ) {
        DoneBadge()
        Text(stringResource(R.string.practice_done_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        BackupSummaryLines(summary)
        Text(stringResource(R.string.practice_done_after), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun BackupSummaryLines(summary: RestoreSummary) {
    run {
        val unknown = stringResource(R.string.restore_preview_unknown)
        val madeAt = summary.createdAtMs?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) } ?: unknown
        SeriesCard(title = stringResource(R.string.backup_summary_title)) {
            SeriesRow(LineIcons.Download, stringResource(R.string.backup_row_file), summary.fileName, first = true)
            SeriesRow(LineIcons.Clock, stringResource(R.string.backup_row_made), madeAt)
            SeriesRow(LineIcons.Restore, stringResource(R.string.backup_row_revision), stringResource(R.string.backup_row_revision_value, summary.dataRevision?.toString() ?: unknown))
            SeriesRow(LineIcons.Box, stringResource(R.string.backup_row_counts), stringResource(R.string.backup_row_counts_value, summary.activeCount, summary.trashedCount))
        }
        if (summary.unsupported.isNotEmpty()) {
            Warning(stringResource(R.string.restore_preview_unsupported) + "\n" + summary.unsupported.joinToString("\n") { "· $it" })
        }
    }
}
