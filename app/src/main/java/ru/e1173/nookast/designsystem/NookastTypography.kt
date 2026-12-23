package ru.e1173.nookast.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import ru.e1173.nookast.R

/**
 * Manrope, the typeface of every approved mockup (design/tokens/proposal.md §4). One variable
 * file (OFL, third_party/manrope) serves all weights, including the 550 and 750 of the mockups.
 */
private fun manrope(weight: Int) = Font(
    resId = R.font.manrope,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Manrope = FontFamily(
    manrope(400),
    manrope(500),
    manrope(550),
    manrope(600),
    manrope(700),
    manrope(750),
    manrope(800),
)

private fun style(size: Float, weight: Int, lineHeight: Float, tracking: Float = 0f) = TextStyle(
    fontFamily = Manrope,
    fontSize = size.sp,
    fontWeight = FontWeight(weight),
    lineHeight = lineHeight.sp,
    letterSpacing = tracking.em,
)

/**
 * Material type scale with the mockup face and weights, on the same five sizes as [NookType]:
 * 30, 20, 15, 13 and 11 (redesign 1.2.10, DEC-098).
 */
val NookastTypography = Typography(
    displaySmall = style(30f, 700, 36f, -0.02f),
    headlineLarge = style(30f, 700, 36f, -0.02f),
    headlineMedium = style(20f, 700, 25f, -0.02f),
    headlineSmall = style(20f, 700, 25f, -0.02f),
    titleLarge = style(20f, 750, 25f, -0.02f),
    titleMedium = style(15f, 700, 20f, -0.015f),
    titleSmall = style(15f, 700, 20f, -0.01f),
    bodyLarge = style(15f, 500, 21f),
    bodyMedium = style(13f, 500, 18f),
    bodySmall = style(11f, 500, 16f),
    labelLarge = style(13f, 600, 17f),
    labelMedium = style(11f, 600, 15f),
    labelSmall = style(11f, 600, 14f),
)
