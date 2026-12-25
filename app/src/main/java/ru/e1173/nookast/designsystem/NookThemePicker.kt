package ru.e1173.nookast.designsystem

import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.NookType.scaled

/** The theme's name in the settings list. */
@StringRes
fun ThemePalette.nameRes(): Int = when (this) {
    ThemePalette.SIGNATURE -> R.string.settings_palette_signature
    ThemePalette.LAVENDER -> R.string.settings_palette_lavender
    ThemePalette.AUTUMN -> R.string.settings_palette_autumn
    ThemePalette.WINTER -> R.string.settings_palette_winter
    ThemePalette.MINT -> R.string.settings_palette_mint
    ThemePalette.ON_AIR -> R.string.settings_palette_on_air
    ThemePalette.FIREFLY -> R.string.settings_palette_firefly
    ThemePalette.BEACON -> R.string.settings_palette_beacon
}

/** The theme's history (DEC-061), shown under its name once it is chosen. */
@StringRes
fun ThemePalette.storyRes(): Int = when (this) {
    ThemePalette.SIGNATURE -> R.string.settings_palette_story_signature
    ThemePalette.LAVENDER -> R.string.settings_palette_story_lavender
    ThemePalette.AUTUMN -> R.string.settings_palette_story_autumn
    ThemePalette.WINTER -> R.string.settings_palette_story_winter
    ThemePalette.MINT -> R.string.settings_palette_story_mint
    ThemePalette.ON_AIR -> R.string.settings_palette_story_on_air
    ThemePalette.FIREFLY -> R.string.settings_palette_story_firefly
    ThemePalette.BEACON -> R.string.settings_palette_story_beacon
}

/**
 * The eight themes (DEC-061, DEC-105): circles in rows of four (of two with large text), each with its theme's own background and
 * timeline thumb, and under them the history of the chosen one. Only the chosen thumb moves. Radio buttons for
 * accessibility; the touch starts the theme's circular reveal.
 */
@Composable
fun NookThemePicker(selected: ThemePalette, onSelect: (ThemePalette) -> Unit, modifier: Modifier = Modifier, scale: Float = 1f) {
    val colors = LocalNookastColors.current
    val reduced = rememberReducedMotion()
    val names = ThemePalette.entries.map { stringResource(it.nameRes()) }
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // One size for all the names: the longest decides it. With large text, when even the smallest size would cut it, the rows are of two.
        val density = LocalDensity.current
        fun fit(inRow: Int) = with(density) {
            val place = (maxWidth / inRow).toPx() - 4.dp.toPx()
            names.minOf { place / measurer.measure(it, NookType.label, maxLines = 1).size.width }
        }
        val inRow = if (fit(IN_ROW) >= MIN_NAME) IN_ROW else IN_ROW / 2
        val fits = fit(inRow).coerceIn(MIN_NAME, 1f)
        Column {
            ThemePalette.entries.chunked(inRow).forEach { row ->
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    row.forEach { palette ->
                        ThemeCircle(palette, names[palette.ordinal], palette == selected, fits, scale, Modifier.weight(1f)) { onSelect(palette) }
                    }
                }
            }
            Text(
                stringResource(selected.storyRes()),
                Modifier
                    .padding(top = NookSpacing.s)
                    .fillMaxWidth()
                    .clip(NookShapes.m)
                    .background(colors.tintContainer)
                    .then(if (reduced) Modifier else Modifier.animateContentSize(NookMotion.standard()))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                style = NookType.bodySmall,
                color = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun ThemeCircle(palette: ThemePalette, name: String, selected: Boolean, fits: Float, scale: Float, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalNookastColors.current
    val own = nookastColors(palette, colors.isDark)
    Column(
        modifier
            .clip(NookShapes.m)
            .themeRevealSource()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(top = 6.dp, bottom = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Box(
            Modifier
                .size(RING * scale)
                .then(if (selected) Modifier.border(2.dp, colors.accent, CircleShape) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalNookastColors provides own, LocalThemePalette provides palette) {
                Box(
                    Modifier
                        .size(CIRCLE * scale)
                        .clip(CircleShape)
                        .background(own.background)
                        .background(Brush.radialGradient(listOf(own.accent.copy(alpha = if (own.isDark) 0.34f else 0.20f), Color.Transparent)))
                        .border(1.dp, colors.cardOutline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    NookTimelineThumb(
                        palette,
                        scale = scale,
                        motion = if (selected) rememberThemeMotion(playing = palette != ThemePalette.AUTUMN) else ThemeMotion.Still,
                        compact = true,
                    )
                }
            }
        }
        Text(name, style = NookType.label.scaled(fits), color = if (selected) colors.accentText else colors.textSecondary, maxLines = 1, softWrap = false)
    }
}

private const val IN_ROW = 4
private const val MIN_NAME = 0.7f
private val CIRCLE = 52.dp
private val RING = 60.dp
