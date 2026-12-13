package com.hacknyang.pvm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hacknyang.pvm.keys.KeystoreDeviceKey
import com.hacknyang.pvm.R
import java.text.DateFormat
import java.util.Date

/**
 * One line of the protection list: a mark in a small circle, the plain words, and the technical
 * name when asked. The mark is a shape as well as a colour (tick, warning, question).
 */
@Composable
internal fun StatusRow(ok: Boolean?, text: String, detail: String?, showDetail: Boolean, first: Boolean = false) {
    val (icon, tint) = when (ok) {
        true -> LineIcons.Check to Brand.Good
        false -> LineIcons.Alert to MaterialTheme.colorScheme.error
        null -> LineIcons.Info to MaterialTheme.colorScheme.onSurfaceVariant
    }
    // "Backup: changed since..." reads as a series row: the subject bold, what it is in grey below.
    val cut = text.indexOf(": ")
    val subject = if (cut > 0) text.substring(0, cut) else text
    val state = if (cut > 0) text.substring(cut + 2) else null
    val more = listOfNotNull(state, detail?.takeIf { showDetail }).joinToString("\n").ifEmpty { null }
    SeriesRow(
        icon = icon,
        title = subject,
        detail = more,
        first = first,
        tint = tint,
        detailColor = if (ok == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A setting that does something: icon, bold words, chevron. */
@Composable
private fun ActionRow(icon: ImageVector, text: String, model: AppModel, first: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    SeriesRow(
        icon = icon,
        title = text,
        first = first,
        tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        titleColor = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        enabled = !model.busy,
        chevron = true,
        onClick = onClick,
    )
}
/**
 * Settings with the protection status first (spec 2.7). The status only reports what the system
 * says; it is not a scanner, and what could not be read is shown as "could not check".
 */
@Composable
internal fun SettingsScreen(model: AppModel, status: SecurityStatus) {
    val home = status.home
    var showDetail by remember { mutableStateOf(false) }
    var askBioOff by remember { mutableStateOf(false) }
    var askNewCard by remember { mutableStateOf(false) }
    var backupIntro by remember { mutableStateOf(false) }
    var askImport by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<RestoreAsk?>(null) }
    BackHandler { model.goHome() }
    Page(
        stringResource(R.string.settings_title),
        busy = model.busy,
        bottom = null,
        tabs = { TabBar(model, Tab.SETTINGS) },
    ) {
        if (model.passwordChanged) Info(stringResource(R.string.change_done))
        SeriesCard(title = stringResource(R.string.home_status_title)) {
            val (keyOk, keyText, keyDetail) = when (status.keyLevel) {
                null -> Triple(false, stringResource(R.string.status_key_unbound), null)
                KeystoreDeviceKey.Level.STRONGBOX -> Triple(true, stringResource(R.string.status_key_chip), "StrongBox")
                KeystoreDeviceKey.Level.TEE -> Triple(true, stringResource(R.string.status_key_area), "TEE (Trusted Execution Environment)")
                KeystoreDeviceKey.Level.SOFTWARE -> Triple(false, stringResource(R.string.status_key_software), "Software")
                KeystoreDeviceKey.Level.UNKNOWN -> Triple(null, stringResource(R.string.status_key_unknown), null)
            }
            StatusRow(keyOk, keyText, keyDetail, showDetail, first = true)
            StatusRow(
                status.internet != null,
                stringResource(
                    when (status.internet) {
                        false -> R.string.status_internet_none
                        true -> R.string.status_internet_present
                        null -> R.string.status_internet_unknown
                    },
                ),
                "android.permission.INTERNET",
                showDetail,
            )
            val lastBackup = home.lastBackup?.savedAt?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it.toEpochMilli())) }
            when {
                !home.cardConfirmed -> StatusRow(false, stringResource(R.string.backup_status_need_card), null, showDetail)
                lastBackup == null -> StatusRow(false, stringResource(R.string.backup_status_none), null, showDetail)
                home.changedSinceBackup -> StatusRow(false, stringResource(R.string.backup_status_changed, lastBackup), null, showDetail)
                else -> StatusRow(true, stringResource(R.string.backup_status_ok, lastBackup), null, showDetail)
            }
            StatusRow(home.cardConfirmed, stringResource(if (home.cardConfirmed) R.string.home_status_card_ok else R.string.home_status_card_missing), null, showDetail)
            // Off is a choice, not a problem or an unknown: no warning mark.
            val bio = stringResource(if (home.bioOn) R.string.home_status_bio_on else R.string.home_status_bio_off)
            SeriesRow(
                LineIcons.Fingerprint,
                bio.substringBefore(": "),
                detail = bio.substringAfter(": ", ""),
                tint = if (home.bioOn) Brand.Good else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinkButton(stringResource(if (showDetail) R.string.status_detail_hide else R.string.status_detail_show)) { showDetail = !showDetail }
        Text(stringResource(R.string.status_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp))
        SeriesCard {
            SeriesRow(LineIcons.Shield, stringResource(R.string.guard_title), detail = stringResource(R.string.guard_entry_line), first = true, enabled = !model.busy, chevron = true) { model.openGuard() }
        }
        AutofillRow(model)
        IconsRow()
        SeriesCard(title = stringResource(R.string.settings_lock)) {
            ActionRow(LineIcons.Key, stringResource(R.string.change_action), model, first = true) { model.openChangePassword() }
            if (home.bioOn) {
                ActionRow(LineIcons.Fingerprint, stringResource(R.string.settings_bio_off), model) { askBioOff = true }
            } else if (home.bioAvailable) {
                ActionRow(LineIcons.Fingerprint, stringResource(R.string.home_bio_action), model) { model.openBioOffer() }
            }
        }
        SeriesCard(title = stringResource(R.string.settings_backup)) {
            if (home.cardConfirmed) {
                ActionRow(LineIcons.Download, stringResource(R.string.backup_action), model, first = true) { backupIntro = true }
                ActionRow(LineIcons.Card, stringResource(R.string.settings_new_card), model) { askNewCard = true }
            } else {
                ActionRow(LineIcons.Card, stringResource(R.string.home_card_missing_action), model, first = true) { model.openCardIntro() }
            }
            if (home.trashCount > 0) {
                ActionRow(LineIcons.Trash, stringResource(R.string.home_trash, home.trashCount), model) { model.openTrash() }
            }
        }
        if (home.cardConfirmed) SyncRow(model)
        SeriesCard(title = stringResource(R.string.settings_restore)) {
            ActionRow(LineIcons.Shield, stringResource(R.string.practice_action), model, first = true) { ask = RestoreAsk.PRACTICE }
            ActionRow(LineIcons.Restore, stringResource(R.string.restore_over_action), model) { ask = RestoreAsk.RESTORE }
            ActionRow(LineIcons.Download, stringResource(R.string.import_action), model) { askImport = true }
        }
        if (status.hasArchive) {
            SeriesCard(title = stringResource(R.string.archive_kept_line)) {
                ActionRow(LineIcons.Swap, stringResource(R.string.archive_revert_action), model, first = true) { ask = RestoreAsk.REVERT }
                ActionRow(LineIcons.Trash, stringResource(R.string.archive_delete_action), model, danger = true) { ask = RestoreAsk.DELETE }
            }
        }
        NoticeBox(model)
    }
    if (askBioOff) {
        AlertDialog(
            onDismissRequest = { askBioOff = false },
            title = { Text(stringResource(R.string.settings_bio_off)) },
            text = { Text(stringResource(R.string.settings_bio_off_body)) },
            confirmButton = {
                TextButton({
                    askBioOff = false
                    model.turnOffBio()
                }) { Text(stringResource(R.string.settings_bio_off_confirm)) }
            },
            dismissButton = { TextButton({ askBioOff = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    } else if (askNewCard) {
        AlertDialog(
            onDismissRequest = { askNewCard = false },
            title = { Text(stringResource(R.string.settings_new_card)) },
            text = { Text(stringResource(R.string.settings_new_card_body)) },
            confirmButton = {
                TextButton({
                    askNewCard = false
                    model.openCardIntro()
                }) { Text(stringResource(R.string.settings_new_card_confirm)) }
            },
            dismissButton = { TextButton({ askNewCard = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    } else if (ask != null) {
        val which = ask!!
        val (title, body, go) = when (which) {
            RestoreAsk.PRACTICE -> Triple(R.string.practice_action, R.string.practice_intro_body, R.string.restore_pick_file)
            RestoreAsk.RESTORE -> Triple(R.string.restore_over_action, R.string.restore_over_intro_body, R.string.restore_pick_file)
            RestoreAsk.REVERT -> Triple(R.string.archive_revert_action, R.string.archive_revert_body, R.string.archive_revert_confirm)
            RestoreAsk.DELETE -> Triple(R.string.archive_delete_action, R.string.archive_delete_body, R.string.archive_delete_confirm)
        }
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(stringResource(title)) },
            text = { Text(stringResource(body)) },
            confirmButton = {
                TextButton({
                    ask = null
                    when (which) {
                        RestoreAsk.PRACTICE -> model.startRestore(RestoreMode.PRACTICE)
                        RestoreAsk.RESTORE -> model.startRestore(RestoreMode.RESTORE)
                        RestoreAsk.REVERT -> model.revertToArchive()
                        RestoreAsk.DELETE -> model.deleteArchive()
                    }
                }) {
                    Text(stringResource(go), color = if (which == RestoreAsk.DELETE) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified)
                }
            },
            dismissButton = { TextButton({ ask = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    } else if (askImport) {
        AlertDialog(
            onDismissRequest = { askImport = false },
            title = { Text(stringResource(R.string.import_action)) },
            text = { Text(stringResource(R.string.import_intro)) },
            confirmButton = { TextButton({ askImport = false; model.startImport() }) { Text(stringResource(R.string.restore_pick_file)) } },
            dismissButton = { TextButton({ askImport = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    } else if (backupIntro) {
        AlertDialog(
            onDismissRequest = { backupIntro = false },
            title = { Text(stringResource(R.string.backup_intro_title)) },
            text = { Text(stringResource(R.string.backup_intro_body)) },
            confirmButton = {
                TextButton({
                    backupIntro = false
                    model.startBackup()
                }) { Text(stringResource(R.string.backup_intro_go)) }
            },
            dismissButton = { TextButton({ backupIntro = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** First step of a password change: the current password, with the same waits as the lock screen. */
@Composable
internal fun CurrentPasswordScreen(model: AppModel, waitSeconds: Long, waitBox: @Composable (Long) -> Unit) {
    BackHandler { if (!model.busy) model.leaveChangePassword() }
    Page(
        stringResource(R.string.change_current_title),
        busy = model.busy,
        bottom = {
            PinPad(
                resetKey = model.failuresInARow to model.notice,
                enabled = !model.busy && waitSeconds == 0L,
                actionLabel = stringResource(R.string.action_next),
                minLength = 1,
            ) { model.currentPasswordTyped(it) }
            LinkButton(stringResource(R.string.action_cancel), enabled = !model.busy) { model.leaveChangePassword() }
        },
    ) {
        Body(stringResource(R.string.change_current_body))
        if (waitSeconds > 0) waitBox(waitSeconds)
        NoticeBox(model)
    }
}

private enum class RestoreAsk { PRACTICE, RESTORE, REVERT, DELETE }

/**
 * Whether this app is the phone's autofill service, and the way to the system setting that picks
 * one. Opening that setting leaves the app, so the vault locks as usual.
 */
@Composable
private fun AutofillRow(model: AppModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val on = remember {
        runCatching { context.getSystemService(android.view.autofill.AutofillManager::class.java)?.hasEnabledAutofillServices() == true }.getOrDefault(false)
    }
    SeriesCard {
        SeriesRow(
            LineIcons.Key,
            stringResource(R.string.autofill_setting_title),
            detail = stringResource(if (on) R.string.autofill_setting_on else R.string.autofill_setting_off),
            first = true,
            enabled = !model.busy && !on,
            chevron = !on,
        ) {
            val intent = android.content.Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE)
                .setData(android.net.Uri.parse("package:" + context.packageName))
            runCatching { context.startActivity(intent) }
        }
    }
}

/** Automatic backup to one file the owner picked, written whenever the vault locks after a change. */
@Composable
private fun SyncRow(model: AppModel) {
    val sync = model.syncState
    var askStop by remember { mutableStateOf(false) }
    SeriesCard(title = stringResource(R.string.sync_title)) {
        if (sync == null) {
            SeriesRow(LineIcons.Download, stringResource(R.string.sync_setup), detail = stringResource(R.string.sync_setup_detail), first = true, enabled = !model.busy, chevron = true) {
                model.startSyncSetup()
            }
        } else {
            val whenText = sync.savedAt?.let { java.text.SimpleDateFormat("M월 d일 HH:mm", java.util.Locale.KOREA).format(java.util.Date(it)) }
            val detail = when {
                !sync.ok -> stringResource(R.string.sync_failed, sync.placeName)
                whenText == null -> stringResource(R.string.sync_waiting, sync.placeName)
                else -> stringResource(R.string.sync_saved, sync.placeName, whenText)
            }
            SeriesRow(LineIcons.Download, stringResource(R.string.sync_on), detail = detail, first = true, tint = if (sync.ok) Brand.Good else MaterialTheme.colorScheme.error)
            SeriesRow(LineIcons.Swap, stringResource(R.string.sync_change), enabled = !model.busy, chevron = true) { model.startSyncSetup() }
            SeriesRow(LineIcons.Trash, stringResource(R.string.sync_stop), enabled = !model.busy, chevron = true) { askStop = true }
        }
    }
    if (askStop) {
        AlertDialog(
            onDismissRequest = { askStop = false },
            title = { Text(stringResource(R.string.sync_stop)) },
            text = { Text(stringResource(R.string.sync_stop_body)) },
            confirmButton = { TextButton({ askStop = false; model.stopSync() }) { Text(stringResource(R.string.sync_stop)) } },
            dismissButton = { TextButton({ askStop = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Site icons are off until turned on here; the line says exactly what is fetched and from where. */
@Composable
private fun IconsRow() {
    val on = SiteIcons.enabled.value
    SeriesCard {
        SeriesRow(
            LineIcons.Box,
            stringResource(R.string.icons_title),
            detail = stringResource(if (on) R.string.icons_on else R.string.icons_off),
            first = true,
            trailing = { androidx.compose.material3.Switch(checked = on, onCheckedChange = null) },
        ) { SiteIcons.setEnabled(!on) }
    }
}

/** What a moved-in list holds, before anything is added; then what was added. */
@Composable
internal fun ImportScreen(model: AppModel, screen: Screen.ImportPreview) {
    BackHandler { if (screen.done) model.goHome() else model.cancelImport() }
    Page(
        stringResource(R.string.import_action),
        busy = model.busy,
        bottom = {
            if (screen.done) {
                BigButton(stringResource(R.string.action_done)) { model.goHome() }
            } else {
                BigButton(stringResource(R.string.import_go, screen.count), enabled = !model.busy && screen.count > 0) { model.importApproved() }
                QuietButton(stringResource(R.string.action_cancel), enabled = !model.busy) { model.cancelImport() }
            }
        },
    ) {
        if (screen.done) {
            Body(stringResource(R.string.import_done, screen.count))
        } else {
            Body(stringResource(R.string.import_found, screen.fileName, screen.count))
            if (screen.duplicates > 0) Body(stringResource(R.string.import_duplicates, screen.duplicates))
            if (screen.skipped > 0) Body(stringResource(R.string.import_skipped, screen.skipped))
        }
        Warning(stringResource(R.string.import_delete_file))
    }
}