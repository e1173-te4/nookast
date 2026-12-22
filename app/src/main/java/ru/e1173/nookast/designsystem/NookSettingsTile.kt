package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color

/**
 * The tile under a white glyph in the settings list (owner, 7.12.2026, observer item DP-3): one muted
 * tone of the theme for every section, which the glyph and the label tell apart. The tone keeps the
 * hue of [NookastColors.tileBase], mostly the accent: mixed with the text or the background it turned
 * brown in Beacon, olive in Firefly and dusty pink in Signature (BL-027). A pastel base gets at least
 * [TILE_LEAST_CHROMA], or it would look grey next to the other themes. The lightness carries a white
 * glyph by day and at night. Opaque, so translucent cards do not change it.
 */
val NookastColors.settingsTile: Color
    get() = tileBase.toned(
        lightness = tileBase.oklabLightness().coerceIn(TILE_DARKEST, TILE_LIGHTEST),
        chroma = (tileBase.chroma() * TILE_CHROMA).coerceAtLeast(TILE_LEAST_CHROMA),
    )

private const val TILE_DARKEST = 0.46f
private const val TILE_LIGHTEST = 0.54f
private const val TILE_CHROMA = 0.7f
private const val TILE_LEAST_CHROMA = 0.095f
