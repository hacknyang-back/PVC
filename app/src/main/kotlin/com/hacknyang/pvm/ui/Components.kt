package com.hacknyang.pvm.ui

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hacknyang.pvm.policy.RecoveryCode
import com.hacknyang.pvm.R

private val Light = lightColorScheme(
    primary = Brand.AccentDeep,
    onPrimary = Color.White,
    primaryContainer = Brand.AccentMist,
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondaryContainer = Color(0xFFEEF0F5),
    onSecondaryContainer = Brand.Ink,
    background = Brand.Page,
    onBackground = Brand.Ink,
    surface = Brand.Card,
    onSurface = Brand.Ink,
    surfaceVariant = Color(0xFFF1F4F9),
    onSurfaceVariant = Brand.Slate,
    surfaceContainerHigh = Brand.Card,
    outline = Color(0xFFC8CDD8),
    outlineVariant = Brand.Line,
    error = Brand.Danger,
    errorContainer = Brand.DangerMist,
    onErrorContainer = Color(0xFF6B1515),
)

private val Dark = darkColorScheme(
    primary = Brand.Accent,
    onPrimary = Brand.Night,
    primaryContainer = Color(0xFF16284A),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondaryContainer = Color(0xFF232C40),
    onSecondaryContainer = Color(0xFFE8EBF2),
    background = Color(0xFF0C111C),
    onBackground = Color(0xFFE8EBF2),
    surface = Color(0xFF161D2C),
    onSurface = Color(0xFFE8EBF2),
    surfaceVariant = Color(0xFF1F2738),
    onSurfaceVariant = Color(0xFFA6AEC0),
    surfaceContainerHigh = Color(0xFF1C2435),
    outline = Color(0xFF3A4459),
    outlineVariant = Color(0xFF2A3345),
    error = Color(0xFFFF8A80),
    errorContainer = Color(0xFF3D1616),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun PvmTheme(content: @Composable () -> Unit) {
    val base = Typography()
    // One step larger than the defaults: the main users include older people.
    // Korean reads badly when a line breaks inside a word: break between phrases where the system can.
    val korean = LineBreak.Paragraph.copy(wordBreak = LineBreak.WordBreak.Phrase)
    val type = base.copy(
        bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp, lineBreak = korean),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, lineBreak = korean),
        labelLarge = base.labelLarge.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, lineBreak = korean),
        titleLarge = base.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, lineBreak = korean),
        headlineSmall = base.headlineSmall.copy(fontSize = 23.sp, lineHeight = 30.sp, fontWeight = FontWeight.ExtraBold, lineBreak = korean),
    )
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, typography = type, content = content)
}

/**
 * The top of every page: the page's own light ground, the title in dark ink and a hairline under it.
 * Every tab uses the same height and type (HackNyang, 2026-12-13: the dark bands of different sizes looked
 * dated); the mascot stays on the welcome and lock screens only.
 */
@Composable
fun HeaderBand(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 8.dp), content = content)
    }
}

/** The title row of a tab or page: one size everywhere, actions at the right. */
@Composable
fun TitleRow(title: String, actions: @Composable () -> Unit = {}) {
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, modifier = Modifier.weight(1f).semantics { heading() })
        actions()
    }
}

/** "HackNyang PVC / Vault (볼트) / Password Vault Center" with the mascot: the series' product line. */
@Composable
fun BrandLine(mascot: Dp = 56.dp, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Mascot(mascot)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onBackground)) { append("HackNyang ") }
                    withStyle(SpanStyle(color = Brand.Mark)) { append("PVC") }
                },
                fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Paw(16.dp, Brand.Mark)
                Spacer(Modifier.width(5.dp))
                Text(stringResource(R.string.brand_product), fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onBackground, maxLines = 1)
            }
            Text("Password Vault Center", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        trailing()
    }
}

/** The series' outlined pill tag, in the accent colour. */
@Composable
fun BrandPill(text: String) {
    Surface(shape = RoundedCornerShape(50), color = Color.Transparent, border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * One page: the dark header band with the title (or [header] instead), scrolling content on the
 * light page, and a fixed area at the bottom for the keypad and buttons so that they stay
 * reachable at large font sizes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Page(
    title: String,
    busy: Boolean,
    bottom: (@Composable ColumnScope.() -> Unit)?,
    actions: @Composable () -> Unit = {},
    header: (@Composable ColumnScope.() -> Unit)? = null,
    /** The tab bar of an open vault, under everything else. */
    tabs: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val keyboardUp = WindowInsets.isImeVisible
    Scaffold(contentWindowInsets = WindowInsets.navigationBars) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()) {
            HeaderBand {
                if (header != null) {
                    header()
                } else {
                    // Actions such as "edit" or "lock" sit at the top right, away from the everyday buttons.
                    TitleRow(title, actions)
                }
            }
            // The welcome and lock heroes float on the page without a rule under them.
            if (header == null || tabs != null) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.fillMaxWidth().height(3.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 26.dp), color = Brand.Accent, trackColor = Color.Transparent)
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Spacer(Modifier.height(6.dp))
                content()
                if (busy) Text(stringResource(R.string.busy_working), color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                // With the keyboard up there is too little room to pin the buttons: they scroll with the page.
                if (keyboardUp && bottom != null) Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = bottom)
            }
            if (!keyboardUp && bottom != null) Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = bottom)
            if (!keyboardUp && tabs != null) tabs()
        }
    }
}

/** A white button on the dark band: lock, settings, edit. Text with an icon, never an icon alone. */
@Composable
fun BandAction(text: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary), contentPadding = PaddingValues(horizontal = 10.dp)) {
        Icon(icon, null, Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * The series card: white, a thin accent outline and a soft glow of the accent. Lists of rows go in
 * one card with hairlines between them, never one card per row.
 */
@Composable
fun SeriesCard(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title != null) {
            Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        // Flat white with a hairline: quiet, like the grouped lists of professional apps.
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(content = content)
        }
    }
}

/** A row of a series card: line icon, bold title, one grey line. Hairline above unless [first]. */
@Composable
fun SeriesRow(
    icon: ImageVector?,
    title: String,
    detail: String? = null,
    first: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.primary,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
    chevron: Boolean = false,
    trailing: @Composable () -> Unit = {},
    onClick: (() -> Unit)? = null,
) {
    Column {
        if (!first) HorizontalDivider(Modifier.padding(start = if (icon != null) 62.dp else 14.dp), thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                // The icon sits in a soft tile of its own colour, as on the series cards.
                Box(Modifier.size(34.dp).background(tint.copy(alpha = 0.11f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(18.dp), tint = if (enabled) tint else tint.copy(alpha = 0.4f))
                }
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = if (enabled) titleColor else titleColor.copy(alpha = 0.4f))
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = detailColor)
            }
            trailing()
            if (chevron) Icon(LineIcons.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)

@Composable
private fun Note(text: String, icon: ImageVector, fill: Color, ink: Color, mark: Color) {
    Surface(color = fill, shape = RoundedCornerShape(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)) {
            Icon(icon, null, Modifier.padding(top = 1.dp).size(18.dp), tint = mark)
            Spacer(Modifier.width(10.dp))
            Text(text, color = ink, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun Warning(text: String) = Note(text, LineIcons.Alert, MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, MaterialTheme.colorScheme.error)

@Composable
fun Info(text: String) = Note(text, LineIcons.Info, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primary)

private val ButtonShape = RoundedCornerShape(12.dp)

@Composable
fun BigButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled, shape = ButtonShape) {
        Text(text, textAlign = TextAlign.Center, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun QuietButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick,
        Modifier.fillMaxWidth().heightIn(min = 50.dp),
        enabled = enabled,
        shape = ButtonShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface),
    ) { Text(text, textAlign = TextAlign.Center) }
}

@Composable
fun LinkButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) { Text(text, textAlign = TextAlign.Center) }
}
/** Keeps the screen on while a page that takes minutes of handwriting is showing. */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * The app's own number pad. Digits never pass through a keyboard app, so there is nothing for a
 * keyboard to learn or suggest.
 */
@Composable
fun NumberPad(enabled: Boolean, onDigit: (Char) -> Unit, onDelete: () -> Unit) {
    val deleteLabel = stringResource(R.string.keypad_delete_label)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in listOf("123", "456", "789")) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (digit in row) PadKey(digit.toString(), enabled, Modifier.weight(1f)) { onDigit(digit) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Spacer(Modifier.weight(1f))
            PadKey("0", enabled, Modifier.weight(1f)) { onDigit('0') }
            Surface(
                onClick = onDelete,
                modifier = Modifier.weight(1f).height(54.dp).semantics { contentDescription = deleteLabel },
                enabled = enabled,
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    // Shrinks instead of being cut off at large system font sizes.
                    Text(stringResource(R.string.keypad_delete), maxLines = 1, fontWeight = FontWeight.SemiBold, autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 18.sp))
                }
            }
        }
    }
}

@Composable
private fun PadKey(label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(54.dp),
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(label, fontSize = 24.sp, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f))
        }
    }
}

const val MAX_PASSWORD_DIGITS = 32

private const val PIN_SLOTS = 8

/**
 * Hidden digits with the number pad. What was typed lives only in this composable's memory and is
 * gone when [resetKey] changes or the page leaves the screen.
 */
@Composable
fun PinPad(resetKey: Any?, enabled: Boolean, actionLabel: String, minLength: Int, onSubmit: (String) -> Unit) {
    var pin by remember(resetKey) { mutableStateOf("") }
    var shown by remember(resetKey) { mutableStateOf(false) }
    val count = stringResource(R.string.keypad_entered_count, pin.length)
    // Typed digits as filled dots, the rest of the usual eight as empty ones: how far along, never what.
    val filled = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.outline
    val dots = buildAnnotatedString {
        withStyle(SpanStyle(color = filled)) { append("●".repeat(pin.length)) }
        withStyle(SpanStyle(color = empty)) { append("○".repeat(maxOf(0, PIN_SLOTS - pin.length))) }
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = count },
    ) {
        Row(Modifier.padding(start = 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (shown && pin.isNotEmpty()) {
                Text(pin, Modifier.weight(1f), fontSize = if (pin.length > 14) 20.sp else 28.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, maxLines = 2)
            } else {
                Text(dots, Modifier.weight(1f), fontSize = if (pin.length > 12) 16.sp else 22.sp, letterSpacing = 6.sp, maxLines = 2)
            }
            IconButton({ shown = !shown }, Modifier.size(52.dp)) {
                Icon(
                    if (shown) LineIcons.EyeOff else LineIcons.Eye,
                    stringResource(if (shown) R.string.keypad_hide else R.string.keypad_show),
                    Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    NumberPad(
        enabled = enabled,
        onDigit = { if (pin.length < MAX_PASSWORD_DIGITS) pin += it },
        onDelete = { pin = pin.dropLast(1) },
    )
    BigButton(actionLabel, enabled = enabled && pin.length >= minLength) { onSubmit(pin) }
}

/** The eleven groups of a recovery code while they are being typed. */
class CodeInput {
    val groups: SnapshotStateList<String> = SnapshotStateList<String>().apply { repeat(RecoveryCode.GROUPS) { add("") } }
    var current by mutableIntStateOf(0)

    val text: String get() = groups.joinToString("")
    val complete: Boolean get() = groups.all { it.length == RecoveryCode.GROUP_SIZE }

    fun digit(d: Char) {
        if (groups[current].length == RecoveryCode.GROUP_SIZE) {
            val next = (0 until RecoveryCode.GROUPS).firstOrNull { groups[it].length < RecoveryCode.GROUP_SIZE } ?: return
            current = next
        }
        groups[current] = groups[current] + d
        if (groups[current].length == RecoveryCode.GROUP_SIZE) {
            (current + 1 until RecoveryCode.GROUPS).firstOrNull { groups[it].length < RecoveryCode.GROUP_SIZE }?.let { current = it }
        }
    }

    fun delete() {
        if (groups[current].isEmpty() && current > 0) current--
        groups[current] = groups[current].dropLast(1)
    }

    /** Tapping a group empties it so it can be typed again. */
    fun select(index: Int) {
        current = index
        groups[index] = ""
    }
}

/**
 * Typing back a card that the app has just shown (first run, or a new card from home). The app knows
 * the answer here, so each group is marked right or wrong as soon as its four digits are in
 * (ADR-024). Only the groups in [indices] are asked: all eleven for a handwritten card, three for a
 * printed one. Never used when unlocking or restoring: then the app does not know the answer.
 */
class CardCheckInput(private val expected: List<String>, val indices: List<Int>) {
    enum class State { EMPTY, TYPING, RIGHT, WRONG }

    val groups: SnapshotStateList<String> = SnapshotStateList<String>().apply { repeat(expected.size) { add("") } }

    /** Position in [indices], not a group number. */
    var position by mutableIntStateOf(0)
        private set

    val current: Int get() = indices[position]

    fun state(index: Int): State {
        val value = groups[index]
        return when {
            value.isEmpty() -> State.EMPTY
            value.length < RecoveryCode.GROUP_SIZE -> State.TYPING
            value == expected[index] -> State.RIGHT
            else -> State.WRONG
        }
    }

    val allRight: Boolean get() = indices.all { state(it) == State.RIGHT }
    val wrong: List<Int> get() = indices.filter { state(it) == State.WRONG }

    /** The right digits of a group typed wrong, for "show the numbers again". Wrong groups only. */
    fun answer(index: Int): String? = if (state(index) == State.WRONG) expected[index] else null

    fun digit(d: Char) {
        // A wrong group starts over with the next digit; a finished right group moves on.
        when (state(current)) {
            State.WRONG -> groups[current] = ""
            State.RIGHT -> position = indices.indices.firstOrNull { state(indices[it]) != State.RIGHT } ?: return
            else -> {}
        }
        groups[current] = groups[current] + d
        if (state(current) == State.RIGHT) {
            val next = (indices.indices.drop(position + 1) + indices.indices.take(position)).firstOrNull { state(indices[it]) != State.RIGHT }
            if (next != null) position = next
        }
    }

    fun delete() {
        if (groups[current].isEmpty() && position > 0) position--
        groups[current] = groups[current].dropLast(1)
    }

    /** Tapping a group empties it so it can be typed again. */
    fun select(index: Int) {
        val at = indices.indexOf(index)
        if (at < 0) return
        position = at
        groups[index] = ""
    }
}

/** The groups being checked, each marked right or wrong once complete. */
@Composable
fun CardCheckGrid(input: CardCheckInput) {
    val columns = if (LocalDensity.current.fontScale > 1.3f) 2 else 3
    val empty = stringResource(R.string.card_group_empty)
    val rightLabel = stringResource(R.string.card_group_right)
    val wrongLabel = stringResource(R.string.card_group_wrong)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in input.indices.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (index in row) {
                    val label = stringResource(R.string.card_group_label, index + 1)
                    val value = input.groups[index]
                    val state = input.state(index)
                    val selected = input.current == index
                    val bring = remember { BringIntoViewRequester() }
                    if (selected) LaunchedEffect(index) { bring.bringIntoView() }
                    val (fill, mark) = when (state) {
                        CardCheckInput.State.RIGHT -> MaterialTheme.colorScheme.primaryContainer to "✓"
                        CardCheckInput.State.WRONG -> MaterialTheme.colorScheme.errorContainer to "✗"
                        else -> MaterialTheme.colorScheme.surfaceVariant to ""
                    }
                    val spoken = when (state) {
                        CardCheckInput.State.RIGHT -> ", $rightLabel"
                        CardCheckInput.State.WRONG -> ", $wrongLabel"
                        else -> ""
                    }
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .bringIntoViewRequester(bring)
                            .clickable { input.select(index) }
                            .clearAndSetSemantics { contentDescription = "$label, " + value.ifEmpty { empty }.toList().joinToString(" ") + spoken },
                        shape = RoundedCornerShape(10.dp),
                        color = fill,
                        border = when {
                            selected -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                            state == CardCheckInput.State.WRONG -> BorderStroke(2.dp, MaterialTheme.colorScheme.error)
                            else -> null
                        },
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${index + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                            Text(
                                value.padEnd(RecoveryCode.GROUP_SIZE, '·'),
                                Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                maxLines = 1,
                            )
                            Text(mark, fontWeight = FontWeight.Bold, color = if (state == CardCheckInput.State.WRONG) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Groups in a grid. [input] null shows a finished code to copy onto paper. */
@Composable
fun CodeGrid(groups: List<String>, input: CodeInput?, large: Boolean) {
    val columns = if (large || LocalDensity.current.fontScale > 1.3f) 2 else 3
    val empty = stringResource(R.string.card_group_empty)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in groups.indices.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (index in row) {
                    val label = stringResource(R.string.card_group_label, index + 1)
                    val value = groups[index]
                    val selected = input != null && input.current == index
                    val bring = remember { BringIntoViewRequester() }
                    // With large fonts only a row or two fits above the keypad: follow the group being typed.
                    if (selected) LaunchedEffect(index) { bring.bringIntoView() }
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .bringIntoViewRequester(bring)
                            .then(if (input != null) Modifier.clickable { input.select(index) } else Modifier)
                            // Read out as "group 3, 4821": digit by digit would be useless on a card.
                            .clearAndSetSemantics { contentDescription = "$label, " + value.ifEmpty { empty }.toList().joinToString(" ") },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = if (large) 12.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${index + 1}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                            Text(
                                value.padEnd(RecoveryCode.GROUP_SIZE, '·'),
                                Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = if (large) 30.sp else 20.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
