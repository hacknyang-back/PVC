package com.hacknyang.pvm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hacknyang.pvm.R
import com.hacknyang.pvm.domain.ItemKind
import com.hacknyang.pvm.domain.VaultItem
import java.text.DateFormat
import java.time.Instant
import java.util.Date
import java.util.UUID

private fun kindLabel(kind: ItemKind): Int = when (kind) {
    ItemKind.LOGIN -> R.string.home_kind_login
    ItemKind.LIFE -> R.string.home_kind_life
    ItemKind.DEVICE -> R.string.home_kind_device
    ItemKind.NOTE -> R.string.home_kind_note
}

private fun kindHint(kind: ItemKind): Int = when (kind) {
    ItemKind.LOGIN -> R.string.home_kind_login_hint
    ItemKind.LIFE -> R.string.home_kind_life_hint
    ItemKind.DEVICE -> R.string.home_kind_device_hint
    ItemKind.NOTE -> R.string.home_kind_note_hint
}

private val ItemKind.hasUsername get() = this == ItemKind.LOGIN || this == ItemKind.DEVICE
private val ItemKind.hasPassword get() = this != ItemKind.NOTE
private val ItemKind.hasUrl get() = this == ItemKind.LOGIN

private fun HomeFilter.accepts(item: VaultItem): Boolean = when (this) {
    HomeFilter.ALL -> true
    HomeFilter.FAVORITE -> item.favorite
    HomeFilter.LOGIN -> item.kind == ItemKind.LOGIN
    HomeFilter.LIFE -> item.kind == ItemKind.LIFE
    HomeFilter.DEVICE -> item.kind == ItemKind.DEVICE
    HomeFilter.NOTE -> item.kind == ItemKind.NOTE
}

/** Search looks at the name, the id and the address only. Passwords and notes are never searched. */
private fun VaultItem.matches(query: String): Boolean {
    val q = query.trim()
    return q.isEmpty() || title.contains(q, ignoreCase = true) || username.contains(q, ignoreCase = true) || url.contains(q, ignoreCase = true)
}

@Composable
private fun StatusLine(ok: Boolean, text: String) {
    // The mark carries the state as text, not only as colour.
    Text((if (ok) "✓ " else "! ") + text, style = MaterialTheme.typography.bodyLarge, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
}

@Composable
private fun ItemRow(item: VaultItem, onClick: () -> Unit) {
    val favorite = stringResource(R.string.home_favorite_mark)
    val kind = stringResource(kindLabel(item.kind))
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull(item.title, item.username.ifEmpty { null }, kind, favorite.takeIf { item.favorite }).joinToString(", ")
            },
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text((if (item.favorite) "★ " else "") + item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                listOfNotNull(kind, item.username.ifEmpty { null }).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun HomeScreen(model: AppModel, summary: HomeSummary) {
    var showFailures by remember(summary) { mutableStateOf(summary.failures != null) }
    var showPrevious by remember(summary) { mutableStateOf(summary.usedPreviousFile) }
    var choosingKind by remember { mutableStateOf(false) }
    var backupIntro by remember { mutableStateOf(false) }
    BackHandler { model.lock(byOwner = true) }
    Page(
        stringResource(R.string.home_title),
        busy = model.busy,
        bottom = {
            BigButton(stringResource(R.string.home_add), enabled = !model.busy) { choosingKind = true }
            QuietButton(stringResource(R.string.home_lock)) { model.lock(byOwner = true) }
        },
    ) {
        if (!summary.cardConfirmed) {
            Warning(stringResource(R.string.home_card_missing_title) + "\n" + stringResource(R.string.home_card_missing_body))
            BigButton(stringResource(R.string.home_card_missing_action), enabled = !model.busy) { model.openCardIntro() }
        }
        if (summary.items.isEmpty()) {
            Body(stringResource(R.string.home_empty))
        } else {
            SecretField(stringResource(R.string.home_search), model.query, FieldKind.PLAIN) { model.query = it }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((filter, label) in listOf(
                    HomeFilter.ALL to R.string.home_filter_all,
                    HomeFilter.FAVORITE to R.string.home_filter_favorite,
                    HomeFilter.LOGIN to R.string.home_kind_login,
                    HomeFilter.LIFE to R.string.home_kind_life,
                    HomeFilter.DEVICE to R.string.home_kind_device,
                    HomeFilter.NOTE to R.string.home_kind_note,
                )) {
                    FilterChip(
                        selected = model.filter == filter,
                        onClick = { model.filter = filter },
                        label = { Text(stringResource(label), style = MaterialTheme.typography.bodyLarge) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            val shown = summary.items.filter { model.filter.accepts(it) && it.matches(model.query) }
            if (shown.isEmpty()) Body(stringResource(R.string.home_no_match))
            for (item in shown) ItemRow(item) { model.openItem(item) }
        }
        if (summary.trashCount > 0) {
            LinkButton(stringResource(R.string.home_trash, summary.trashCount), enabled = !model.busy) { model.openTrash() }
        }
        Text(stringResource(R.string.home_status_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        StatusLine(summary.deviceBound, stringResource(if (summary.deviceBound) R.string.home_status_bound else R.string.home_status_unbound))
        StatusLine(summary.cardConfirmed, stringResource(if (summary.cardConfirmed) R.string.home_status_card_ok else R.string.home_status_card_missing))
        Text(
            (if (summary.bioOn) "✓ " else "- ") + stringResource(if (summary.bioOn) R.string.home_status_bio_on else R.string.home_status_bio_off),
            style = MaterialTheme.typography.bodyLarge,
        )
        val lastBackup = summary.lastBackup?.savedAt?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it.toEpochMilli())) }
        when {
            !summary.cardConfirmed -> StatusLine(false, stringResource(R.string.backup_status_need_card))
            lastBackup == null -> StatusLine(false, stringResource(R.string.backup_status_none))
            summary.changedSinceBackup -> StatusLine(false, stringResource(R.string.backup_status_changed, lastBackup))
            else -> StatusLine(true, stringResource(R.string.backup_status_ok, lastBackup))
        }
        if (summary.cardConfirmed) {
            QuietButton(stringResource(R.string.backup_action), enabled = !model.busy) { backupIntro = true }
        }
        if (!summary.bioOn && summary.bioAvailable) {
            QuietButton(stringResource(R.string.home_bio_action), enabled = !model.busy) { model.openBioOffer() }
        }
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
            confirmButton = {
                TextButton({
                    showPrevious = false
                    model.previousFileSeen()
                }) { Text(stringResource(R.string.action_ok)) }
            },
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
    } else if (choosingKind) {
        AlertDialog(
            onDismissRequest = { choosingKind = false },
            title = { Text(stringResource(R.string.home_add_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (kind in ItemKind.entries) {
                        OutlinedButton(
                            onClick = {
                                choosingKind = false
                                model.newItem(kind)
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(stringResource(kindLabel(kind)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(stringResource(kindHint(kind)), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ choosingKind = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun Labeled(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun SmallButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp)) { Text(text) }
}

@Composable
internal fun ItemViewScreen(model: AppModel, item: VaultItem) {
    var shown by remember(item) { mutableStateOf(false) }
    var askTrash by remember { mutableStateOf(false) }
    BackHandler { model.goHome() }
    Page(
        item.title,
        busy = model.busy,
        bottom = {
            BigButton(stringResource(R.string.item_edit), enabled = !model.busy) { model.editItem(item) }
            QuietButton(stringResource(R.string.action_back), enabled = !model.busy) { model.goHome() }
        },
    ) {
        Text(stringResource(kindLabel(item.kind)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (model.justSaved) Info(stringResource(R.string.item_saved))
        if (item.kind.hasUsername && item.username.isNotEmpty()) {
            Labeled(stringResource(R.string.item_username)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.username, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    SmallButton(stringResource(R.string.item_copy)) { model.copy(item.username) }
                }
            }
        }
        if (item.kind.hasPassword && item.password.isNotEmpty()) {
            val hidden = stringResource(R.string.item_hidden_password)
            Labeled(stringResource(R.string.item_password)) {
                Text(
                    if (shown) item.password else "••••••••",
                    Modifier.fillMaxWidth().semantics { if (!shown) contentDescription = hidden },
                    style = MaterialTheme.typography.headlineSmall,
                    fontFamily = FontFamily.Monospace,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton(stringResource(if (shown) R.string.item_hide else R.string.item_show), Modifier.weight(1f)) { shown = !shown }
                    SmallButton(stringResource(R.string.item_copy), Modifier.weight(1f)) { model.copy(item.password) }
                }
            }
        }
        if (model.copied) Info(stringResource(R.string.item_copied))
        if (item.kind.hasUrl && item.url.isNotEmpty()) {
            Labeled(stringResource(R.string.item_url)) { Text(item.url, style = MaterialTheme.typography.bodyLarge) }
        }
        if (item.notes.isNotEmpty()) {
            Labeled(stringResource(R.string.item_notes)) { Text(item.notes, style = MaterialTheme.typography.bodyLarge) }
        }
        if (item.history.isNotEmpty()) {
            Text(stringResource(R.string.item_history, item.history.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        NoticeBox(model)
        LinkButton(stringResource(if (item.favorite) R.string.item_favorite_off else R.string.item_favorite_on), enabled = !model.busy) {
            model.setFavorite(item, !item.favorite)
        }
        LinkButton(stringResource(R.string.item_to_trash), enabled = !model.busy) { askTrash = true }
    }
    if (askTrash) {
        AlertDialog(
            onDismissRequest = { askTrash = false },
            title = { Text(stringResource(R.string.item_trash_title)) },
            text = { Text(stringResource(R.string.item_trash_body, item.title)) },
            confirmButton = {
                TextButton({
                    askTrash = false
                    model.moveToTrash(item)
                }) { Text(stringResource(R.string.item_to_trash)) }
            },
            dismissButton = { TextButton({ askTrash = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
internal fun ItemEditScreen(model: AppModel, screen: Screen.ItemEdit) {
    val draft = screen.draft
    val original = screen.original
    val kind = screen.kind
    var shown by remember(screen) { mutableStateOf(original == null) }
    var needTitle by remember(screen) { mutableStateOf(false) }
    var askDiscard by remember(screen) { mutableStateOf(false) }
    val leave = { if (original != null) model.openItem(original) else model.goHome() }
    val back = { if (draft.differsFrom(original)) askDiscard = true else leave() }
    BackHandler(onBack = back)
    Page(
        stringResource(if (original == null) R.string.item_new_title else R.string.item_edit_title) + " · " + stringResource(kindLabel(kind)),
        busy = model.busy,
        bottom = {
            BigButton(stringResource(R.string.item_save), enabled = !model.busy) {
                if (draft.title.isBlank()) {
                    needTitle = true
                } else {
                    model.saveItem(
                        VaultItem(
                            id = original?.id ?: UUID.randomUUID(),
                            kind = kind,
                            title = draft.title.trim(),
                            username = if (kind.hasUsername) draft.username.trim() else "",
                            password = if (kind.hasPassword) draft.password else "",
                            url = if (kind.hasUrl) draft.url.trim() else "",
                            notes = draft.notes,
                            favorite = original?.favorite ?: false,
                            // Replaced with the real times when the item is saved.
                            createdAt = original?.createdAt ?: Instant.EPOCH,
                            modifiedAt = original?.modifiedAt ?: Instant.EPOCH,
                        ),
                    )
                }
            }
            QuietButton(stringResource(R.string.action_cancel), enabled = !model.busy, onClick = back)
        },
    ) {
        Warning(stringResource(R.string.item_synthetic_warning))
        SecretField(stringResource(R.string.item_title), draft.title, FieldKind.PLAIN) {
            draft.title = it
            needTitle = false
        }
        if (needTitle) Warning(stringResource(R.string.item_need_title))
        if (kind.hasUsername) SecretField(stringResource(R.string.item_username), draft.username, FieldKind.PLAIN) { draft.username = it }
        if (kind.hasPassword) {
            SecretField(
                stringResource(R.string.item_password),
                draft.password,
                if (shown) FieldKind.PASSWORD_SHOWN else FieldKind.PASSWORD_HIDDEN,
            ) { draft.password = it }
            SmallButton(stringResource(if (shown) R.string.item_hide else R.string.item_show)) { shown = !shown }
        }
        if (kind.hasUrl) SecretField(stringResource(R.string.item_url), draft.url, FieldKind.PLAIN) { draft.url = it }
        SecretField(stringResource(R.string.item_notes), draft.notes, FieldKind.MULTILINE) { draft.notes = it }
        NoticeBox(model)
    }
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text(stringResource(R.string.item_discard_title)) },
            text = { Text(stringResource(R.string.item_discard_body)) },
            confirmButton = {
                TextButton({
                    askDiscard = false
                    leave()
                }) { Text(stringResource(R.string.item_discard_confirm)) }
            },
            dismissButton = { TextButton({ askDiscard = false }) { Text(stringResource(R.string.item_discard_stay)) } },
        )
    }
}

@Composable
internal fun TrashScreen(model: AppModel, items: List<VaultItem>) {
    BackHandler { model.goHome() }
    Page(
        stringResource(R.string.trash_title),
        busy = model.busy,
        bottom = { QuietButton(stringResource(R.string.action_back), enabled = !model.busy) { model.goHome() } },
    ) {
        Body(stringResource(if (items.isEmpty()) R.string.trash_empty else R.string.trash_body))
        for (item in items) {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(kindLabel(item.kind)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SmallButton(stringResource(R.string.trash_restore)) { model.restoreFromTrash(item) }
                }
            }
        }
        NoticeBox(model)
    }
}
