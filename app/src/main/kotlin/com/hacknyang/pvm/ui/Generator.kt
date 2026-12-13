package com.hacknyang.pvm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hacknyang.pvm.R
import com.hacknyang.pvm.policy.PasswordGenerator
import com.hacknyang.pvm.policy.PasswordGenerator.Strength
import com.hacknyang.pvm.policy.PasswordGenerator.Style

/** Colour and words for a strength level. The words carry the meaning; the colour only repeats it. */
@Composable
private fun strengthLook(s: Strength): Pair<Color, String> = when (s) {
    Strength.WEAK -> MaterialTheme.colorScheme.error to stringResource(R.string.gen_strength_weak)
    Strength.FAIR -> Color(0xFFD97706) to stringResource(R.string.gen_strength_fair)
    Strength.STRONG -> Color(0xFF16A34A) to stringResource(R.string.gen_strength_strong)
    Strength.VERY_STRONG -> Color(0xFF15803D) to stringResource(R.string.gen_strength_very_strong)
}

/** Four short segments, filled up to the level, then the level in words. */
@Composable
internal fun StrengthBar(bits: Double) {
    val level = PasswordGenerator.strength(bits)
    val (color, words) = strengthLook(level)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = words }) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (i in 0..3) {
                Box(
                    Modifier.weight(1f).height(5.dp).background(
                        if (i <= level.ordinal) color else MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(50),
                    ),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(words, style = MaterialTheme.typography.labelLarge, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

/**
 * The generator itself, used both on its own tab and inside the item editor. What it shows lives
 * only in this composable: nothing is stored until the person uses or copies it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GeneratorPanel(made: String, style: Style, length: Int, onStyle: (Style) -> Unit, onLength: (Int) -> Unit, onAgain: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(made, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
                StrengthBar(PasswordGenerator.bits(style, length))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((option, label) in listOf(
                Style.STRONG to R.string.gen_strong_short,
                Style.READABLE to R.string.gen_readable_short,
                Style.EASY to R.string.gen_easy_short,
                Style.DIGITS to R.string.gen_digits_short,
            )) {
                FilterChip(
                    selected = style == option,
                    onClick = { onStyle(option) },
                    label = { Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.heightIn(min = 34.dp),
                    shape = RoundedCornerShape(50),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        selectedContainerColor = Brand.AccentDeep,
                        selectedLabelColor = Color.White,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = style == option,
                        borderColor = MaterialTheme.colorScheme.outlineVariant,
                        selectedBorderColor = Brand.AccentDeep,
                    ),
                )
            }
        }
        Text(
            stringResource(
                when (style) {
                    Style.STRONG -> R.string.gen_strong
                    Style.READABLE -> R.string.gen_readable
                    Style.EASY -> R.string.gen_easy
                    Style.DIGITS -> R.string.gen_digits
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (style == Style.DIGITS) Text(stringResource(R.string.gen_digits_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (style == Style.READABLE) R.string.gen_words else R.string.gen_length, length),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                )
                TextButton({ if (length > style.minLength) onLength(length - 1) }, enabled = length > style.minLength) { Text(stringResource(R.string.gen_shorter)) }
                TextButton({ if (length < style.maxLength) onLength(length + 1) }, enabled = length < style.maxLength) { Text(stringResource(R.string.gen_longer)) }
                IconButton(onAgain, Modifier.size(48.dp)) {
                    Icon(LineIcons.Restore, stringResource(R.string.gen_again), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** State for one generator: the style, the length and what was made last. */
internal class GeneratorState {
    var style by mutableStateOf(Style.STRONG)
    var length by mutableIntStateOf(Style.STRONG.defaultLength)
    var made by mutableStateOf(PasswordGenerator.generate(Style.STRONG))

    fun remake() {
        made = PasswordGenerator.generate(style, length)
    }

    fun pick(option: Style) {
        style = option
        length = option.defaultLength
        remake()
    }

    fun resize(n: Int) {
        length = n
        remake()
    }
}

@Composable
internal fun GeneratorPanel(state: GeneratorState) =
    GeneratorPanel(state.made, state.style, state.length, state::pick, state::resize, state::remake)

/** The "만들기" tab: make a password without saving it anywhere, and copy it. */
@Composable
internal fun GeneratorScreen(model: AppModel) {
    val state = remember { GeneratorState() }
    BackHandler { model.goHome() }
    Page(
        stringResource(R.string.gen_title),
        busy = model.busy,
        bottom = {
            CopiedLine(model)
            BigButton(stringResource(R.string.gen_copy), enabled = !model.busy) { model.copyText(null, state.made) }
        },
        tabs = { TabBar(model, Tab.MAKE) },
    ) {
        GeneratorPanel(state)
        Text(stringResource(R.string.gen_not_saved), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
