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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hacknyang.pvm.R
import com.hacknyang.pvm.keys.KeystoreDeviceKey
import java.text.DateFormat
import java.util.Date

/** One line of the protection list: a mark, the plain words, and the technical name when asked. */
@Composable
private fun StatusRow(ok: Boolean?, text: String, detail: String?, showDetail: Boolean) {
    val mark = when (ok) {
        true -> "✓ "
        false -> "! "
        null -> "? "
    }
    Column {
        Text(
            mark + text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (ok == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (showDetail && detail != null) {
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 20.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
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
    var ask by remember { mutableStateOf<RestoreAsk?>(null) }
    BackHandler { model.goHome() }
    Page(
        stringResource(R.string.settings_title),
        busy = model.busy,
        bottom = { QuietButton(stringResource(R.string.action_back), enabled = !model.busy) { model.goHome() } },
    ) {
        if (model.passwordChanged) Info(stringResource(R.string.change_done))
        Section(stringResource(R.string.home_status_title)) {
            val (keyOk, keyText, keyDetail) = when (status.keyLevel) {
                null -> Triple(false, stringResource(R.string.status_key_unbound), null)
                KeystoreDeviceKey.Level.STRONGBOX -> Triple(true, stringResource(R.string.status_key_chip), "StrongBox")
                KeystoreDeviceKey.Level.TEE -> Triple(true, stringResource(R.string.status_key_area), "TEE (Trusted Execution Environment)")
                KeystoreDeviceKey.Level.SOFTWARE -> Triple(false, stringResource(R.string.status_key_software), "Software")
                KeystoreDeviceKey.Level.UNKNOWN -> Triple(null, stringResource(R.string.status_key_unknown), null)
            }
            StatusRow(keyOk, keyText, keyDetail, showDetail)
            StatusRow(
                when (status.internet) {
                    false -> true
                    true -> false
                    null -> null
                },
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
            // Off is a choice, not a problem or an unknown: a plain dash.
            Text((if (home.bioOn) "✓ " else "- ") + stringResource(if (home.bioOn) R.string.home_status_bio_on else R.string.home_status_bio_off), style = MaterialTheme.typography.bodyLarge)
            LinkButton(stringResource(if (showDetail) R.string.status_detail_hide else R.string.status_detail_show)) { showDetail = !showDetail }
            Text(stringResource(R.string.status_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Section(stringResource(R.string.settings_lock)) {
            QuietButton(stringResource(R.string.change_action), enabled = !model.busy) { model.openChangePassword() }
            if (home.bioOn) {
                QuietButton(stringResource(R.string.settings_bio_off), enabled = !model.busy) { askBioOff = true }
            } else if (home.bioAvailable) {
                QuietButton(stringResource(R.string.home_bio_action), enabled = !model.busy) { model.openBioOffer() }
            }
        }
        Section(stringResource(R.string.settings_backup)) {
            if (home.cardConfirmed) {
                QuietButton(stringResource(R.string.backup_action), enabled = !model.busy) { backupIntro = true }
                QuietButton(stringResource(R.string.settings_new_card), enabled = !model.busy) { askNewCard = true }
            } else {
                QuietButton(stringResource(R.string.home_card_missing_action), enabled = !model.busy) { model.openCardIntro() }
            }
            if (home.trashCount > 0) {
                QuietButton(stringResource(R.string.home_trash, home.trashCount), enabled = !model.busy) { model.openTrash() }
            }
        }
        Section(stringResource(R.string.settings_restore)) {
            QuietButton(stringResource(R.string.practice_action), enabled = !model.busy) { ask = RestoreAsk.PRACTICE }
            QuietButton(stringResource(R.string.restore_over_action), enabled = !model.busy) { ask = RestoreAsk.RESTORE }
            if (status.hasArchive) {
                Body(stringResource(R.string.archive_kept_line))
                QuietButton(stringResource(R.string.archive_revert_action), enabled = !model.busy) { ask = RestoreAsk.REVERT }
                QuietButton(stringResource(R.string.archive_delete_action), enabled = !model.busy) { ask = RestoreAsk.DELETE }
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
