package ru.e1173.nookast.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.designsystem.NookType.scaled

/**
 * A choice of a few words in one capsule across a settings card, as the light, the dark or the system theme
 * (DEC-105). Each word takes a share of the width by its own length, and where they do not fit all of them get
 * smaller together. The tint under the chosen word slides to the next one.
 */
@Composable
fun NookWordSegments(words: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, scale: Float = 1f) {
    val colors = LocalNookastColors.current
    // By day the card is white: the track is a grey on it, and the chosen word a white capsule.
    val track = if (colors.isDark) colors.tintContainer.copy(alpha = colors.tintContainer.alpha * TRACK) else colors.textPrimary.copy(alpha = TRACK_DAY)
    val haptics = rememberNookHaptics()
    val measurer = rememberTextMeasurer()
    val reduced = rememberReducedMotion()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val widths = words.map { with(density) { measurer.measure(it, NookType.label, maxLines = 1).size.width.toDp() } }
        val room = maxWidth - INSET * 2
        val spare = ((room - widths.reduce { a, b -> a + b }) / words.size).coerceAtLeast(WORD_SIDE * 2)
        val fits = ((room - spare * words.size) / widths.reduce { a, b -> a + b }).coerceIn(MIN_WORD, 1f)
        val places = widths.map { it * fits + spare }
        val starts = places.runningFold(0.dp) { sum, place -> sum + place }
        val chosen = selectedIndex.coerceIn(words.indices)
        val spec = if (reduced) snap<Float>() else NookMotion.spatial()
        val start by animateFloatAsState(starts[chosen].value, spec, label = "wordStart")
        val width by animateFloatAsState(places[chosen].value, spec, label = "wordWidth")
        Box(Modifier.height(HEIGHT * scale).padding(vertical = FINGER).fillMaxWidth().background(track, NookShapes.full))
        Box(Modifier.height(HEIGHT * scale).padding(horizontal = INSET)) {
            Box(Modifier.offset(x = start.dp).width(width.dp.coerceAtLeast(0.dp)).fillMaxHeight().padding(vertical = FINGER + INSET).background(if (colors.isDark) colors.tintContainer else colors.surface, NookShapes.full))
            Row(Modifier.selectableGroup()) {
                words.forEachIndexed { index, word ->
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .width(places[index])
                            .fillMaxHeight()
                            .focusRing(NookShapes.full)
                            .selectable(index == chosen, interaction, indication = null, role = Role.RadioButton) {
                                if (index != chosen) {
                                    haptics.tick()
                                    onSelect(index)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(word, style = NookType.label.scaled(fits), color = if (index == chosen) colors.accentText else colors.textSecondary, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

private val HEIGHT = 48.dp

/** The capsule is 40 dp high, the place for the finger 48. */
private val FINGER = 4.dp
private val INSET = 4.dp
private val WORD_SIDE = 6.dp
private const val MIN_WORD = 0.7f
private const val TRACK = 0.35f
private const val TRACK_DAY = 0.1f
