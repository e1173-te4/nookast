package ru.e1173.nookast.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import ru.e1173.nookast.designsystem.NookType.scaled

/*
 * The one row of every list (redesign 1.2.10, DEC-098): straight on the background, without cards or
 * dividers. A strip on the left tells how much was heard, and only the current item stands on a glass
 * card with light. Sizes come from design/explorations/redesign-2026-12/mock (p4.js, wide5.js).
 */

/** The measures of a list row; every row of a list has the same [height]. */
@Immutable
class NookRowMetrics(
    /** Text and spacing against the phone: 1.2 in the car profile. */
    val scale: Float,
    val height: Dp,
    val cover: Dp,
    val play: Dp,
) {
    val stripCenter: Dp = STRIP_CENTER * scale

    /** Where the cover starts, or the text of a row without one. */
    val contentStart: Dp = CONTENT_START * scale
    val coverGap: Dp = 12.dp * scale
    val coverRadius: Dp = COVER_RADIUS * scale
    val cardRadius: Dp = NookShapes.lRadius * scale
    val moreWidth: Dp = MORE_WIDTH * scale

    private companion object {
        val STRIP_CENTER = 10.5.dp
        val CONTENT_START = 23.dp
        val COVER_RADIUS = 6.dp
        val MORE_WIDTH = 43.dp
    }
}

/**
 * 72 dp on a phone, 64 dp on a wide screen, 82 dp in the car profile. Large system type raises the
 * height for all rows at once, by what two title lines and the line under them take.
 */
@Composable
fun rememberNookRowMetrics(largeControls: Boolean): NookRowMetrics {
    val wide = LocalConfiguration.current.screenWidthDp >= WIDE_SCREEN_DP
    val density = LocalDensity.current
    return remember(largeControls, wide, density.density, density.fontScale) {
        val scale = if (largeControls) CAR_SCALE else 1f
        val text = (density.lineOf(NookType.rowTitle) * 2 + density.lineOf(NookType.rowMeta)) * scale + ROW_TEXT_GAP + ROW_TEXT_MARGIN * 2
        val base = if (largeControls) 82.dp else if (wide) 64.dp else 72.dp
        NookRowMetrics(
            scale = scale,
            height = maxOf(base, text),
            cover = if (largeControls) 60.dp else 50.dp,
            play = if (largeControls) 50.dp else 38.dp,
        )
    }
}

/** A line as Text lays it out: Android grows large type less than small, and the line follows its own type. */
private fun Density.lineOf(style: TextStyle): Dp = style.fontSize.toDp() * (style.lineHeight.value / style.fontSize.value)

private const val WIDE_SCREEN_DP = 600
private const val CAR_SCALE = 1.2f
val ROW_TEXT_GAP = 3.dp

/** Between the rows of a list. */
val ROW_SPACING = 3.dp
private val ROW_TEXT_MARGIN = 3.dp

/** The heard part of an item from 0 to 1; a finished one is whole, an unknown length shows nothing. */
fun listenedShare(durationSeconds: Int?, listenedSeconds: Double?, completed: Boolean): Float {
    if (completed) return 1f
    val duration = durationSeconds?.takeIf { it > 0 } ?: return 0f
    return ((listenedSeconds ?: 0.0) / duration).toFloat().coerceIn(0f, 1f)
}

/**
 * The strip at the left edge: a quiet track with the heard part from the top in the theme's two colours.
 * On the current item's card it is shorter, clear of the rounded corners.
 */
@Composable
fun Modifier.listenedStrip(share: () -> Float, metrics: NookRowMetrics, current: Boolean = false): Modifier {
    val colors = LocalNookastColors.current
    return drawWithCache {
        val width = STRIP_WIDTH.toPx() * metrics.scale
        val inset = (if (current) STRIP_INSET_CURRENT else STRIP_INSET).toPx() * metrics.scale
        val x = metrics.stripCenter.toPx() - width / 2f
        val whole = (size.height - inset * 2f).coerceAtLeast(0f)
        val corner = CornerRadius(width / 2f)
        onDrawBehind {
            drawRoundRect(colors.stripTrack, Offset(x, inset), Size(width, whole), corner)
            val part = share()
            if (part > 0f) {
                // A little of a long episode still shows as a dot, not as a hair.
                val height = (whole * part).coerceIn(minOf(width * STRIP_MIN, whole), whole)
                drawRoundRect(
                    Brush.verticalGradient(listOf(colors.stripStart, colors.stripEnd), startY = inset, endY = inset + height),
                    Offset(x, inset),
                    Size(width, height),
                    corner,
                )
            }
        }
    }
}

private val STRIP_WIDTH = 3.dp
private val STRIP_INSET = 6.dp
private val STRIP_INSET_CURRENT = 13.dp
private const val STRIP_MIN = 1.6f

/**
 * The glass card of the current item and its light, clipped by the card. The light stands behind the
 * cover, or behind Play where a list has no covers: [lightX] is its distance from the start edge, or from
 * the end edge with [fromEnd]. It dims with Play over 300 ms, as every light of Play does.
 */
@Composable
fun Modifier.currentRowCard(metrics: NookRowMetrics, playing: Boolean, lightX: Dp, fromEnd: Boolean = false): Modifier {
    val colors = LocalNookastColors.current
    val light = animateFloatAsState(if (playing) 1f else 0f, playLightSpec(), label = "rowLight")
    val shape = NookShapes.scaled(NookShapes.lRadius, metrics.scale)
    return this.clip(shape).drawWithCache {
        val center = Offset(if (fromEnd) size.width - lightX.toPx() else lightX.toPx(), size.height / 2f)
        val glow = if (colors.isDark) lerp(colors.accent, Color.White, NIGHT_LIFT) else colors.stripStart
        val unit = metrics.scale
        val near = if (colors.isDark) {
            Brush.radialGradient(
                0f to glow.copy(alpha = 0.68f), 0.46f to glow.copy(alpha = 0.5f), 0.74f to glow.copy(alpha = 0.17f), 1f to glow.copy(alpha = 0f),
                center = center, radius = 76.dp.toPx() * unit,
            )
        } else {
            Brush.radialGradient(
                0f to glow.copy(alpha = 0.42f), 0.5f to glow.copy(alpha = 0.25f), 1f to glow.copy(alpha = 0f),
                center = center, radius = 72.dp.toPx() * unit,
            )
        }
        val far = Brush.radialGradient(
            0f to glow.copy(alpha = if (colors.isDark) 0.23f else 0.16f), 0.55f to glow.copy(alpha = if (colors.isDark) 0.1f else 0.07f), 1f to glow.copy(alpha = 0f),
            center = center, radius = 240.dp.toPx() * unit,
        )
        val rim = Brush.radialGradient(
            0f to glow.copy(alpha = if (colors.isDark) 0.7f else 0.42f), 0.5f to glow.copy(alpha = 0.25f), 1f to glow.copy(alpha = 0f),
            center = center, radius = 180.dp.toPx() * unit,
        )
        val glass = colors.stripStart.copy(alpha = if (colors.isDark) 0.12f else 0.14f)
        val quietRim = (if (colors.isDark) glow else colors.accent).copy(alpha = 0.12f)
        val line = 1.dp.toPx()
        val radius = CornerRadius(metrics.cardRadius.toPx() - line / 2f)
        val rimAt = Offset(line / 2f, line / 2f)
        val rimSize = Size(size.width - line, size.height - line)
        onDrawBehind {
            val k = 0.5f + 0.5f * light.value
            drawRect(glass)
            drawRect(far, alpha = k)
            drawRect(near, alpha = k)
            drawRoundRect(quietRim, rimAt, rimSize, radius, style = Stroke(line))
            drawRoundRect(rim, rimAt, rimSize, radius, alpha = k, style = Stroke(line))
        }
    }
}

private const val NIGHT_LIFT = 0.12f

/** Soft light round the cover of the playing podcast (DEC-098); it dims on a pause like every light of Play. */
@Composable
fun Modifier.coverGlow(current: Boolean, playing: Boolean, radius: Dp): Modifier {
    // Blur masks need API 28: a hard block instead of light would be worse than none.
    if (!current || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) return this
    val colors = LocalNookastColors.current
    val light = animateFloatAsState(if (playing) 1f else 0.45f, playLightSpec(), label = "coverGlow")
    return drawWithCache {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = colors.accent.toArgb()
            maskFilter = android.graphics.BlurMaskFilter(13.dp.toPx(), android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        val strength = if (colors.isDark) 0.5f else 0.42f
        val drop = 3.dp.toPx()
        val corner = radius.toPx()
        onDrawBehind {
            paint.alpha = (255 * strength * light.value).toInt()
            drawIntoCanvas { it.nativeCanvas.drawRoundRect(0f, drop, size.width, size.height + drop, corner, corner, paint) }
        }
    }
}

/**
 * The ground of the item open in the pane beside the list: a quiet fill in a clear outline, no light. The fill
 * alone is almost the colour of a day page (user, 24.12.2026). [filled] is off over a lit card, which has its own.
 */
@Composable
fun Modifier.selectedGround(radius: Dp, filled: Boolean = true, outset: Dp = 0.dp): Modifier {
    val colors = LocalNookastColors.current
    return drawBehind {
        val line = 2.dp.toPx()
        val out = outset.toPx()
        val corner = CornerRadius(radius.toPx() + out)
        if (filled) drawRoundRect(colors.tintContainer, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), corner)
        val edge = line / 2 - out
        drawRoundRect(colors.accent, Offset(edge, edge), Size(size.width - 2 * edge, size.height - 2 * edge), corner, style = Stroke(line))
    }
}

/** The row on its own surface while it is off the list by [lift]: rows below must not show through. */
@Composable
fun Modifier.liftedRow(lift: () -> Float, metrics: NookRowMetrics): Modifier {
    val colors = LocalNookastColors.current
    val fill = colors.surface.compositeOver(colors.background)
    val ink = if (colors.isDark) Color.Black else colors.textPrimary
    // The depths of [floatingShadow], growing with the lift.
    val wide = if (colors.isDark) 0.42f else 0.12f
    val close = if (colors.isDark) 0.30f else 0.06f
    return drawBehind {
        val height = lift()
        if (height <= 0f) return@drawBehind
        val corner = NookShapes.lRadius.toPx() * metrics.scale
        drawCssShadow(ink.copy(alpha = wide * height), 40.dp, corner, dy = 14.dp)
        drawCssShadow(ink.copy(alpha = close * height), 6.dp, corner, dy = 1.dp)
        // Solid until it nearly lies in its place.
        drawRoundRect(fill, cornerRadius = CornerRadius(corner), alpha = (height * 4f).coerceAtMost(1f))
    }
}

/**
 * Two texts of a row: the title in up to two even lines, under it one quiet line. The block is centred,
 * so a short title leaves no hole.
 */
@Composable
fun NookRowText(
    title: String,
    metrics: NookRowMetrics,
    modifier: Modifier = Modifier,
    current: Boolean = false,
    dimmed: Boolean = false,
    titleColor: Color = Color.Unspecified,
    titleScale: Float = 1f,
    meta: @Composable () -> Unit,
) {
    val colors = LocalNookastColors.current
    Column(modifier) {
        Text(
            title,
            style = NookType.rowTitle.scaled(metrics.scale * titleScale),
            fontWeight = if (current) FontWeight.Bold else null,
            color = if (titleColor != Color.Unspecified) titleColor else if (dimmed) colors.textSecondary else colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Box(Modifier.padding(top = ROW_TEXT_GAP)) { meta() }
    }
}

/** A screen's own title: from the warm light of Play to the lilac of the night, plain ink by day (DEC-098). */
@Composable
fun NookScreenTitle(text: String, modifier: Modifier = Modifier, scale: Float = 1f) {
    Text(
        text,
        modifier.semantics { heading() },
        style = NookType.display.scaled(scale).copy(brush = nookTitleBrush()),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The warm to lilac light of a screen's name. */
@Composable
fun nookTitleBrush(): Brush {
    val colors = LocalNookastColors.current
    return remember(colors) {
        if (colors.isDark) {
            Brush.linearGradient(
                0.05f to lerp(colors.accent, Color.White, 0.7f), 0.4f to colors.textPrimary, 1f to lerp(colors.stripStart, colors.textPrimary, 0.15f),
            )
        } else {
            Brush.linearGradient(0f to colors.accent, 0.6f to colors.textPrimary)
        }
    }
}

/** One quiet line under a row's title. */
@Immutable
data class NookRowMeta(
    /** The length, or what is left: it always stays. */
    val lead: AnnotatedString,
    val name: String? = null,
    val date: String? = null,
)

/**
 * The line under the title. When it does not fit, the date goes first, then the podcast's name ends in an
 * ellipsis; the time is never cut for them. TalkBack reads all of it either way.
 */
@Composable
fun NookRowMetaLine(
    meta: NookRowMeta,
    metrics: NookRowMetrics,
    modifier: Modifier = Modifier,
    leadColor: Color = Color.Unspecified,
    leadStrong: Boolean = false,
    /** Dots of the user's labels after the text. */
    trailing: @Composable () -> Unit = {},
    /** The mark before the text: downloaded, played, loading. */
    mark: @Composable () -> Unit = {},
) {
    val quiet = LocalNookastColors.current.textSecondary
    val style = NookType.rowMeta.scaled(metrics.scale)
    val name = meta.name?.takeIf(String::isNotBlank)
    val date = meta.date?.takeIf(String::isNotBlank)
    val whole = AnnotatedString(listOfNotNull(meta.lead.text.takeIf(String::isNotBlank), name, date).joinToString(ROW_SEPARATOR))

    // The first text speaks for the line, so a date that did not fit is still read out.
    @Composable
    fun part(text: AnnotatedString, first: Boolean, color: Color = quiet, weight: FontWeight? = null, shrinks: Boolean = false) = Text(
        if (first) text else buildAnnotatedString { append(ROW_SEPARATOR); append(text) },
        Modifier.clearAndSetSemantics { if (first) this.text = whole },
        style = style,
        color = color,
        fontWeight = weight,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        // At a large type the current row, whose text is narrower, keeps the whole time by a smaller size.
        autoSize = if (shrinks) {
            androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = style.fontSize * 0.6f, maxFontSize = style.fontSize, stepSize = 0.5.sp)
        } else {
            null
        },
    )
    Layout(
        contents = listOf(
            mark,
            { if (meta.lead.isNotEmpty()) part(meta.lead, true, if (leadColor != Color.Unspecified) leadColor else quiet, if (leadStrong) FontWeight.SemiBold else null, shrinks = leadStrong) },
            { if (name != null) part(AnnotatedString(name), meta.lead.isEmpty()) },
            { if (date != null) part(AnnotatedString(date), meta.lead.isEmpty() && name == null) },
            trailing,
        ),
        modifier = modifier,
    ) { (marks, leads, names, dates, trailings), constraints ->
        val gap = MARK_GAP.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val markPlaced = marks.map { it.measure(loose) }
        val marksWidth = markPlaced.sumOf { it.width + gap }
        val room = (constraints.maxWidth - marksWidth).coerceAtLeast(0)
        // The time is measured first: neither the dots nor the name may cut it.
        val lead = leads.firstOrNull()?.measure(loose.copy(maxWidth = room))
        val afterLead = room - (lead?.width ?: 0)
        val trailingPlaced = trailings.map { it.measure(loose.copy(maxWidth = afterLead)) }
        val trailingWidth = trailingPlaced.sumOf { if (it.width > 0) it.width + gap else 0 }
        val aside = marksWidth + trailingWidth
        val fit = rowMetaWidths(
            room = (afterLead - trailingWidth).coerceAtLeast(0),
            name = names.firstOrNull()?.maxIntrinsicWidth(Constraints.Infinity),
            date = dates.firstOrNull()?.maxIntrinsicWidth(Constraints.Infinity),
        )
        val texts = listOfNotNull(
            lead,
            fit.name?.let { names.first().measure(loose.copy(maxWidth = it)) },
            if (fit.date) dates.first().measure(loose) else null,
        )
        val height = (markPlaced + texts + trailingPlaced).maxOfOrNull { it.height } ?: 0
        layout(constraints.constrainWidth(aside + texts.sumOf { it.width }), constraints.constrainHeight(height)) {
            var x = 0
            fun put(item: Placeable, after: Int = 0) {
                item.placeRelative(x, (height - item.height) / 2)
                x += item.width + after
            }
            markPlaced.forEach { put(it, gap) }
            texts.forEach { put(it) }
            if (trailingWidth > 0) x += gap
            trailingPlaced.forEach { put(it) }
        }
    }
}

/** What fits after the time: the width given to the name, null for none, and whether the date stays. */
internal data class RowMetaWidths(val name: Int?, val date: Boolean)

internal fun rowMetaWidths(room: Int, name: Int?, date: Int?): RowMetaWidths = when {
    (name ?: 0) + (date ?: 0) <= room -> RowMetaWidths(name, date != null)
    name == null -> RowMetaWidths(null, false)
    else -> RowMetaWidths(minOf(name, room).takeIf { it > 0 }, false)
}

/** «25 мин» with the number carrying the weight and a quieter unit, as every length of the app reads. [number] is its colour where the number leads. */
fun quietUnits(text: String, number: Color = Color.Unspecified): AnnotatedString = buildAnnotatedString {
    var at = 0
    NUMBER.findAll(text).forEach { found ->
        withStyle(SpanStyle(fontSize = UNIT_SIZE)) { append(text.substring(at, found.range.first)) }
        withStyle(SpanStyle(number, fontWeight = FontWeight.Bold)) { append(found.value) }
        at = found.range.last + 1
    }
    withStyle(SpanStyle(fontSize = UNIT_SIZE)) { append(text.substring(at)) }
}

/** A line whose first [number] carries the weight; other numbers in it, such as a clock time, stay quiet. */
fun strongNumber(text: String, number: Int): AnnotatedString = buildAnnotatedString {
    append(text)
    val digits = number.toString()
    val at = text.indexOf(digits)
    if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Bold), at, at + digits.length)
}

private val NUMBER = Regex("\\d[\\d:]*")
private val UNIT_SIZE = 0.88.em
private const val ROW_SEPARATOR = " • "
private val MARK_GAP = 5.dp
