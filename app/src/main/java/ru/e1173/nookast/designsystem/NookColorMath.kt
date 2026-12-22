package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The colour's strength in Oklab: 0 is grey, the theme accents lie at 0.10–0.23. */
internal fun Color.chroma(): Float = convert(ColorSpaces.Oklab).let { hypot(it.green, it.blue) }

/** The colour's hue in Oklab, radians. */
internal fun Color.hue(): Float = convert(ColorSpaces.Oklab).let { atan2(it.blue, it.green) }

/** The signed turn from [from] to [to] the short way round, radians. */
internal fun hueTurn(from: Float, to: Float): Float = atan2(sin(to - from), cos(to - from))

/**
 * This colour leaning towards [target] by [share]: the lightness of a plain mix, its hue up to
 * [MAX_TURN] away, the chroma as before. A plain mix of near opposites turns grey: a blue accent
 * under the amber dawn kept 45 % of its chroma (BL-031). Without the limit the mint turned lime and the
 * lavender magenta.
 */
internal fun Color.leaningTo(target: Color, share: Float): Color {
    val mix = lerp(this, target.copy(alpha = alpha), share)
    val turn = hueTurn(hue(), mix.hue()).coerceIn(-MAX_TURN, MAX_TURN)
    return oklch(mix.oklabLightness(), chroma(), hue() + turn, alpha)
}

/** The same hue at another [lightness] (Oklab, 0..1) and [chroma]. */
internal fun Color.toned(lightness: Float, chroma: Float): Color = oklch(lightness, chroma, hue(), alpha)

internal fun Color.oklabLightness(): Float = convert(ColorSpaces.Oklab).red

/** Past the edge of sRGB the chroma gives way: clipping the channels would turn the hue instead. */
private fun oklch(lightness: Float, chroma: Float, hue: Float, alpha: Float): Color {
    var strength = chroma
    repeat(GAMUT_STEPS) {
        val wide = oklab(lightness, strength, hue, alpha).convert(ColorSpaces.ExtendedSrgb)
        if (minOf(wide.red, wide.green, wide.blue) >= -GAMUT_SLACK && maxOf(wide.red, wide.green, wide.blue) <= 1f + GAMUT_SLACK) {
            return wide.convert(ColorSpaces.Srgb)
        }
        strength *= GAMUT_STEP
    }
    return oklab(lightness, strength, hue, alpha).convert(ColorSpaces.Srgb)
}

private fun oklab(lightness: Float, chroma: Float, hue: Float, alpha: Float) =
    Color(lightness, chroma * cos(hue), chroma * sin(hue), alpha, ColorSpaces.Oklab)

private const val GAMUT_STEPS = 40
private const val GAMUT_STEP = 0.98f
private const val GAMUT_SLACK = 0.004f

/** 10°: the light reads as warmer, the theme is still itself. */
internal const val MAX_TURN = (10 * PI / 180).toFloat()
