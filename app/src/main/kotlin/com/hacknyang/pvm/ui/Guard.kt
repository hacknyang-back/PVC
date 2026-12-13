package com.hacknyang.pvm.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hacknyang.pvm.R
import com.hacknyang.pvm.policy.PasswordHealth
import com.hacknyang.pvm.domain.VaultItem
import com.hacknyang.pvm.keys.KeystoreDeviceKey
import org.json.JSONObject

/**
 * The public verification record, built from TEST_MATRIX by scripts/make-security-status.ps1 and
 * shipped as an asset. The screen only reads it: nothing here checks or scores anything.
 */
class GuardRecord(
    val version: String,
    val commit: String,
    val checkedOn: String,
    val unitTests: Int,
    val claims: Map<String, String>,
    val areas: List<GuardArea>,
    val fixed: List<String>,
) {
    /** A promise or card that depends on a check is shown only once that check passed. */
    fun verified(claim: String) = claims[claim] == OK

    companion object {
        const val OK = "ok"

        /** Null when the file is missing or unreadable; the screen then says the record is missing. */
        fun load(context: Context): GuardRecord? = try {
            val o = JSONObject(context.assets.open("security_status.json").bufferedReader(Charsets.UTF_8).use { it.readText() })
            val claims = o.getJSONObject("claims").let { c -> c.keys().asSequence().associateWith { c.getString(it) } }
            val areas = o.getJSONArray("areas").let { a ->
                (0 until a.length()).map { i ->
                    val x = a.getJSONObject(i)
                    GuardArea(x.getString("title"), x.getString("status"), x.optString("what"), x.optString("how"), x.optString("pending"))
                }
            }
            val fixed = o.getJSONArray("fixed").let { a -> (0 until a.length()).map { a.getString(it) } }
            GuardRecord(o.getString("version"), o.getString("commit"), o.getString("checked_on"), o.getInt("unit_tests"), claims, areas, fixed)
        } catch (e: Exception) {
            null
        }
    }
}

class GuardArea(val title: String, val status: String, val what: String, val how: String, val pending: String)

/** How each state of the record looks: a shape and a colour, never colour alone. */
private enum class Mark(val key: String, val label: Int) {
    OK("ok", R.string.guard_mark_ok),
    FAIL("fail", R.string.guard_mark_fail),
    PENDING("pending", R.string.guard_mark_pending),
    BLOCKED("blocked", R.string.guard_mark_blocked),
    RISK("risk", R.string.guard_mark_risk),
    NA("na", R.string.guard_mark_na);

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: PENDING
    }
}

@Composable
private fun markLook(mark: Mark): Pair<ImageVector, Color> = when (mark) {
    Mark.OK -> LineIcons.Check to Brand.Good
    Mark.FAIL -> LineIcons.Alert to MaterialTheme.colorScheme.error
    Mark.PENDING -> LineIcons.Clock to Brand.Slate
    Mark.BLOCKED -> LineIcons.Lock to Brand.Slate
    Mark.RISK -> LineIcons.Alert to Brand.AccentDeep
    Mark.NA -> LineIcons.Info to Brand.Slate
}

/** A section heading on the light page, larger than a card title: the page reads in five parts. */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() },
    )
}

/** One promise: a big icon tile and a short sentence a parent reads in three seconds. */
@Composable
private fun PromiseRow(icon: ImageVector, title: String, body: String, first: Boolean) {
    Column {
        if (!first) HorizontalDivider(Modifier.padding(start = 58.dp), thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(30.dp).background(Brand.AccentMist, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(18.dp), tint = Brand.AccentDeep)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * A row that opens in place: plain words first, the technical names or the details only when asked.
 * The chevron turns to show that it opened.
 */
@Composable
private fun OpenRow(icon: ImageVector, tint: Color, title: String, line: String?, first: Boolean, more: @Composable () -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Column {
        if (!first) HorizontalDivider(Modifier.padding(start = 58.dp), thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { open = !open }.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(30.dp).background(tint.copy(alpha = 0.10f), RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(18.dp), tint = tint)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                if (line != null) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(LineIcons.ChevronRight, null, Modifier.size(20.dp).rotate(if (open) 90f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Column(Modifier.padding(start = 58.dp, end = 14.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { more() }
    }
}

@Composable
private fun SmallGrey(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Labeled(label: String, text: String) {
    if (text.isBlank()) return
    Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A count of one state: the mark, its word and the number. No score, no percentage, no ring. */
@Composable
private fun CountChip(mark: Mark, count: Int) {
    val (icon, tint) = markLook(mark)
    Surface(shape = RoundedCornerShape(50), color = tint.copy(alpha = 0.10f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint = tint)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.guard_count, stringResource(mark.label), count), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

private class TechCard(val icon: ImageVector, val title: Int, val line: Int, val names: Int, val claim: String? = null)

private val techCards = listOf(
    TechCard(LineIcons.Lock, R.string.tech_aes_title, R.string.tech_aes_line, R.string.tech_aes_names),
    TechCard(LineIcons.Clock, R.string.tech_kdf_title, R.string.tech_kdf_line, R.string.tech_kdf_names),
    TechCard(LineIcons.Key, R.string.tech_hkdf_title, R.string.tech_hkdf_line, R.string.tech_hkdf_names),
    TechCard(LineIcons.Shield, R.string.tech_chip_title, R.string.tech_chip_line, R.string.tech_chip_names, "device_binding_strongbox"),
    TechCard(LineIcons.Fingerprint, R.string.tech_bio_title, R.string.tech_bio_line, R.string.tech_bio_names, "fingerprint_strong"),
    TechCard(LineIcons.EyeOff, R.string.tech_screen_title, R.string.tech_screen_line, R.string.tech_screen_names, "screen_capture_block"),
    TechCard(LineIcons.Copy, R.string.tech_clip_title, R.string.tech_clip_line, R.string.tech_clip_names),
    TechCard(LineIcons.Download, R.string.tech_backup_title, R.string.tech_backup_line, R.string.tech_backup_names),
    TechCard(LineIcons.Sparkle, R.string.tech_gen_title, R.string.tech_gen_line, R.string.tech_gen_names),
    TechCard(LineIcons.Box, R.string.tech_libs_title, R.string.tech_libs_line, R.string.tech_libs_names),
)

/**
 * "금고냥은 이렇게 지켜요": what this phone reports now, five plain promises, the techniques, the
 * verification record and the honest limits, in that order (design doc, HackNyang 2026-12-13). A promise
 * that rests on a check is shown only when the shipped record says that check passed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuardScreen(model: AppModel, status: SecurityStatus, record: GuardRecord?, appVersion: String, health: PasswordHealth.Report) {
    var showNames by remember { mutableStateOf(false) }
    BackHandler { model.goHome() }
    Page(
        stringResource(R.string.guard_title),
        busy = model.busy,
        bottom = null,
        tabs = { TabBar(model, Tab.GUARD) },
    ) {
        Text(stringResource(R.string.guard_lead), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
        // 0. The passwords themselves, checked on the phone.
        SectionTitle(stringResource(R.string.health_title))
        HealthSection(model, health)

        // 1. This phone, now.
        SectionTitle(stringResource(R.string.guard_now_title))
        SmallGrey(stringResource(R.string.guard_now_body))
        StatusCard(status, showNames)
        LinkButton(stringResource(if (showNames) R.string.status_detail_hide else R.string.status_detail_show)) { showNames = !showNames }

        // 2. Promises.
        SectionTitle(stringResource(R.string.guard_promise_title))
        val strongbox = status.keyLevel == KeystoreDeviceKey.Level.STRONGBOX
        val promises = buildList {
            add(Triple(LineIcons.Globe, R.string.promise_offline_title, stringResource(R.string.promise_offline_body)))
            add(Triple(LineIcons.Lock, R.string.promise_locked_title, stringResource(R.string.promise_locked_body)))
            if (record?.verified("device_binding_strongbox") == true && strongbox) {
                add(Triple(LineIcons.Shield, R.string.promise_device_title, stringResource(R.string.promise_device_body)))
            }
            if (record?.verified("screen_capture_block") == true) {
                val lock = if (record.verified("lock_on_leave")) " " + stringResource(R.string.promise_screen_lock) else ""
                add(Triple(LineIcons.EyeOff, R.string.promise_screen_title, stringResource(R.string.promise_screen_body) + lock))
            }
            val apps = stringResource(if (record?.verified("keepassdx_opens_backup") == true) R.string.promise_backup_apps_both else R.string.promise_backup_apps_pc)
            add(Triple(LineIcons.Download, R.string.promise_backup_title, stringResource(R.string.promise_backup_body, apps)))
        }
        SeriesCard {
            promises.forEachIndexed { i, (icon, title, body) -> PromiseRow(icon, stringResource(title), body, first = i == 0) }
        }

        // 3. Techniques: plain title, one line, the real names when opened.
        SectionTitle(stringResource(R.string.guard_tech_title))
        SmallGrey(stringResource(R.string.guard_tech_body))
        SeriesCard {
            techCards.filter { (it.claim == null || record?.verified(it.claim) == true) && (it.claim != "device_binding_strongbox" || strongbox) }.forEachIndexed { i, card ->
                OpenRow(card.icon, MaterialTheme.colorScheme.primary, stringResource(card.title), stringResource(card.line), first = i == 0) {
                    Text(stringResource(card.names), style = MaterialTheme.typography.bodyMedium, color = Brand.Slate)
                }
            }
        }

        // 4. The verification record.
        SectionTitle(stringResource(R.string.guard_record_title))
        if (record == null) {
            Warning(stringResource(R.string.guard_record_missing))
        } else {
            if (record.version != appVersion) Warning(stringResource(R.string.guard_record_old, record.version))
            SmallGrey(stringResource(R.string.guard_record_summary, record.version, record.checkedOn, record.unitTests))
            val counts = record.areas.groupingBy { Mark.of(it.status) }.eachCount()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Mark.entries.forEach { m -> counts[m]?.let { CountChip(m, it) } }
            }
            SeriesCard {
                record.areas.forEachIndexed { i, area ->
                    val mark = Mark.of(area.status)
                    val (icon, tint) = markLook(mark)
                    OpenRow(icon, tint, area.title, stringResource(mark.label), first = i == 0) {
                        Labeled(stringResource(R.string.guard_area_what), area.what)
                        Labeled(stringResource(R.string.guard_area_how), area.how)
                        Labeled(stringResource(R.string.guard_area_pending), area.pending)
                    }
                }
            }
            if (record.fixed.isNotEmpty()) {
                SeriesCard(title = stringResource(R.string.guard_fixed_title)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        record.fixed.forEach { line ->
                            Row {
                                Icon(LineIcons.Check, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Brand.Good)
                                Spacer(Modifier.width(10.dp))
                                Text(line, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
        // Not hidden and not small: the record is AI cross-review and automatic tools, not an audit.
        Text(stringResource(R.string.guard_no_audit), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)

        // 5. Honest limits, in a calm grey box.
        SectionTitle(stringResource(R.string.guard_limits_title))
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.string.limit_digits, R.string.limit_card, R.string.limit_backup, R.string.limit_rooted, R.string.limit_keyboard).forEach {
                    Row {
                        Text("•", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
        SmallGrey(stringResource(R.string.guard_footer, appVersion, record?.commit ?: "-"))
    }
}

/** The four lines of section 1, read from the system each time the page opens. */
@Composable
private fun StatusCard(status: SecurityStatus, showNames: Boolean) {
    val home = status.home
    SeriesCard {
        StatusRow(
            status.internet != null,
            stringResource(when (status.internet) { false -> R.string.guard_now_internet_ok; true -> R.string.status_internet_present; null -> R.string.status_internet_unknown }),
            "android.permission.INTERNET",
            showNames,
            first = true,
        )
        val (keyOk, keyText, keyDetail) = when (status.keyLevel) {
            null -> Triple(false, stringResource(R.string.guard_now_key_unbound), null)
            KeystoreDeviceKey.Level.STRONGBOX -> Triple(true, stringResource(R.string.status_key_chip), "StrongBox")
            KeystoreDeviceKey.Level.TEE -> Triple(true, stringResource(R.string.status_key_area), "TEE (Trusted Execution Environment)")
            KeystoreDeviceKey.Level.SOFTWARE -> Triple(false, stringResource(R.string.status_key_software), "Software")
            KeystoreDeviceKey.Level.UNKNOWN -> Triple(null, stringResource(R.string.status_key_unknown), null)
        }
        StatusRow(keyOk, keyText, keyDetail, showNames)
        StatusRow(home.cardConfirmed, stringResource(if (home.cardConfirmed) R.string.home_status_card_ok else R.string.home_status_card_missing), null, showNames)
        val last = home.lastBackup?.savedAt?.let { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it.toEpochMilli())) }
        when {
            !home.cardConfirmed -> StatusRow(false, stringResource(R.string.backup_status_need_card), null, showNames)
            last == null -> StatusRow(false, stringResource(R.string.backup_status_none), null, showNames)
            home.changedSinceBackup -> StatusRow(false, stringResource(R.string.backup_status_changed, last), null, showNames)
            else -> StatusRow(true, stringResource(R.string.backup_status_ok, last), null, showNames)
        }
    }
}

private enum class HealthKind { WEAK, REUSED, OLD }

/**
 * Three counts side by side: weak, reused and old passwords. A count of zero shows a check; tapping
 * a count lists those items, and tapping one opens it to change the password.
 */
@Composable
private fun HealthSection(model: AppModel, health: PasswordHealth.Report) {
    var open by rememberSaveable { mutableStateOf<HealthKind?>(null) }
    if (health.checked == 0) {
        SmallGrey(stringResource(R.string.health_none))
        return
    }
    // One summary line on top, as the watch screens of rival apps: pale green when all is well.
    run {
        val issues = health.weak.size + health.reusedCount + health.old.size
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        val ok = issues == 0
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (dark) MaterialTheme.colorScheme.surface else if (ok) Brand.GoodMist else Brand.DangerMist.copy(alpha = 0.6f),
            border = BorderStroke(1.dp, if (ok) Brand.Good.copy(alpha = 0.25f) else Brand.Danger.copy(alpha = 0.18f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).background(if (ok) Brand.Good.copy(alpha = 0.16f) else Brand.Danger.copy(alpha = 0.10f), androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
                    Icon(if (ok) LineIcons.Shield else LineIcons.Alert, null, Modifier.size(24.dp), tint = if (ok) Brand.Good else Brand.Danger)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (ok) stringResource(R.string.health_summary_ok) else stringResource(R.string.health_summary_bad, issues),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (ok) (if (dark) Brand.Good else Brand.GoodInk) else MaterialTheme.colorScheme.error,
                    )
                    Text(stringResource(R.string.health_summary_detail, health.checked), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((kind, count, label) in listOf(
            Triple(HealthKind.WEAK, health.weak.size, R.string.health_weak),
            Triple(HealthKind.REUSED, health.reusedCount, R.string.health_reused),
            Triple(HealthKind.OLD, health.old.size, R.string.health_old),
        )) {
            val bad = count > 0
            val tint = if (bad) Brand.Danger else Brand.Good
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            // Nothing to fix: a pale green card. Something to fix: white with the count in red.
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (bad || dark) MaterialTheme.colorScheme.surface else Brand.GoodMist,
                border = BorderStroke(1.dp, if (open == kind) tint else if (bad || dark) MaterialTheme.colorScheme.outlineVariant else Brand.Good.copy(alpha = 0.25f)),
                modifier = Modifier.weight(1f).clickable(enabled = bad, role = Role.Button) { open = if (open == kind) null else kind },
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$count", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = if (bad) tint else if (dark) Brand.Good else Brand.GoodInk)
                        Spacer(Modifier.weight(1f))
                        Icon(if (bad) LineIcons.Alert else LineIcons.Check, null, Modifier.size(18.dp), tint = tint)
                    }
                    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    val list: List<VaultItem> = when (open) {
        HealthKind.WEAK -> health.weak
        HealthKind.REUSED -> health.reused.flatten()
        HealthKind.OLD -> health.old
        null -> emptyList()
    }
    if (list.isNotEmpty()) {
        SeriesCard {
            list.forEachIndexed { i, item ->
                SeriesRow(LineIcons.Key, item.title, item.username.ifEmpty { null }, first = i == 0, chevron = true) { model.openItem(item) }
            }
        }
        SmallGrey(stringResource(when (open) {
            HealthKind.WEAK -> R.string.health_weak_hint
            HealthKind.REUSED -> R.string.health_reused_hint
            else -> R.string.health_old_hint
        }))
    } else {
        SmallGrey(stringResource(R.string.health_body, health.checked))
    }
    BreachBlock(model)
    NewsBlock(model)
}

/** Breached sites and sites that offer sign-in codes, from whole public lists compared on the phone. */
@Composable
private fun NewsBlock(model: AppModel) {
    when (val n = model.news) {
        null -> SeriesCard {
            SeriesRow(LineIcons.Download, stringResource(R.string.news_action), detail = stringResource(R.string.news_what), first = true, enabled = !model.busy, chevron = true) { model.loadSiteNews() }
        }
        AppModel.News.Loading -> SmallGrey(stringResource(R.string.news_loading))
        AppModel.News.Failed -> {
            Warning(stringResource(R.string.breach_failed))
            SeriesCard { SeriesRow(LineIcons.Download, stringResource(R.string.breach_again), first = true, chevron = true) { model.loadSiteNews() } }
        }
        is AppModel.News.Done -> {
            if (n.breached.isEmpty()) {
                SeriesCard { SeriesRow(LineIcons.Check, stringResource(R.string.news_no_breach), first = true, tint = Brand.Good) }
            } else {
                SeriesCard(title = stringResource(R.string.news_breached, n.breached.size)) {
                    n.breached.forEachIndexed { i, (item, b) ->
                        val date = java.time.format.DateTimeFormatter.ofPattern("yyyy년 M월").withZone(java.time.ZoneId.systemDefault()).format(b.added)
                        SeriesRow(LineIcons.Alert, item.title, stringResource(R.string.news_breached_line, b.title, date), first = i == 0, tint = Brand.Danger, chevron = true) { model.openItem(item) }
                    }
                }
                SmallGrey(stringResource(R.string.news_breached_hint))
            }
            if (n.canAddCodes.isNotEmpty()) {
                SeriesCard(title = stringResource(R.string.news_codes, n.canAddCodes.size)) {
                    n.canAddCodes.forEachIndexed { i, item ->
                        SeriesRow(LineIcons.Shield, item.title, item.username.ifEmpty { null }, first = i == 0, chevron = true) { model.openItem(item) }
                    }
                }
                SmallGrey(stringResource(R.string.news_codes_hint))
            }
            SmallGrey(stringResource(R.string.news_sources))
        }
    }
}

/** The leak check: runs only on a tap, and says exactly what leaves the phone. */
@Composable
private fun BreachBlock(model: AppModel) {
    when (val b = model.breach) {
        null -> SeriesCard {
            SeriesRow(LineIcons.Shield, stringResource(R.string.breach_action), detail = stringResource(R.string.breach_what_leaves), first = true, enabled = !model.busy, chevron = true) {
                model.checkBreaches()
            }
        }
        AppModel.Breach.Checking -> SmallGrey(stringResource(R.string.breach_checking))
        AppModel.Breach.Failed -> {
            Warning(stringResource(R.string.breach_failed))
            SeriesCard { SeriesRow(LineIcons.Shield, stringResource(R.string.breach_again), first = true, chevron = true) { model.checkBreaches() } }
        }
        is AppModel.Breach.Done -> if (b.found.isEmpty()) {
            SeriesCard { SeriesRow(LineIcons.Check, stringResource(R.string.breach_none, b.checked), first = true, tint = Brand.Good) }
        } else {
            SeriesCard(title = stringResource(R.string.breach_found, b.found.size)) {
                b.found.forEachIndexed { i, (item, times) ->
                    SeriesRow(LineIcons.Alert, item.title, stringResource(R.string.breach_times, times), first = i == 0, tint = Brand.Danger, chevron = true) { model.openItem(item) }
                }
            }
            SmallGrey(stringResource(R.string.breach_found_hint))
        }
    }
}