package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * The tile under a white glyph in the settings list (owner, 7.12.2026, observer item DP-3): one muted
 * tone of the theme's accent for every section, which the glyph and the label tell apart. By day the
 * accent leans halfway to the secondary text. At night it leans towards the background, because the
 * night accents are too light for a white glyph as they are; less than halfway, or the rust, brick
 * and peach tiles looked switched off. Opaque, so translucent cards do not change it.
 */
val NookastColors.settingsTile: Color
    get() = if (isDark) lerp(accent, background, NIGHT_MUTE) else lerp(accent, textSecondary, DAY_MUTE)

private const val DAY_MUTE = 0.5f
private const val NIGHT_MUTE = 0.45f
