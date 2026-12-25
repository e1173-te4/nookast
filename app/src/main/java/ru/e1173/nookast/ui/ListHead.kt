package ru.e1173.nookast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.data.remote.MAX_FEED_EPISODE_COUNT
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookHeaderDisc
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookScreenTitle
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.nookTitleBrush
import ru.e1173.nookast.designsystem.quietUnits
import ru.e1173.nookast.designsystem.NookType.scaled

/**
 * The top of the Feed (redesign 1.2.10): the name with its count and the switch at its end, then Play and the
 * list's own controls; a wide screen has it all in one row. What fits is measured rather than guessed from the
 * screen's width. Only large type, which would cut the name or the count under it, gives the switch a row of its
 * own. The count shown is not measured: it changes with the switch, and the switch must not move. A full Feed's is.
 */
@Composable
internal fun FeedHead(
    title: String,
    count: @Composable () -> Unit,
    glyph: @Composable () -> Unit,
    switch: (@Composable () -> Unit)?,
    play: @Composable () -> Unit,
    /** They fill their place and stand at its end. */
    controls: @Composable RowScope.() -> Unit,
    scale: Float,
) {
    val measurer = rememberTextMeasurer()
    val style = NookType.display.scaled(scale)
    val countStyle = NookType.meta.scaled(scale)
    val fullCount = quietUnits(pluralStringResource(R.plurals.dashboard_episode_count, MAX_FEED_EPISODE_COUNT, MAX_FEED_EPISODE_COUNT))
    SubcomposeLayout(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp)) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val whole = constraints.maxWidth
        val gap = HEAD_GAP.roundToPx()
        val rows = ROWS_GAP.roundToPx()
        fun part(slot: String, limits: Constraints, content: @Composable () -> Unit) = subcompose(slot) { Box { content() } }.first().measure(limits)

        val icon = part("tile", loose) { FeedTile(glyph, scale) }
        val room = (whole - icon.width - gap).coerceAtLeast(0)
        // Slightly larger type: the switch keeps to the place beside the smallest name, its words give way first.
        val smallestName = measurer.measure(title, NookType.display.scaled(scale * TITLE_SIZES.last()), maxLines = 1).size.width
        val countWidth = measurer.measure(fullCount, countStyle, maxLines = 1).size.width
        val switchRoom = room - NAME_TO_SWITCH.roundToPx() - maxOf(smallestName, countWidth)
        val mayStandBeside = fontScale < LARGE_TYPE && switchRoom >= MIN_SWITCH.roundToPx()
        val pill = switch?.let { part("switch", if (mayStandBeside) loose.copy(maxWidth = switchRoom) else loose, it) }
        val button = part("play", loose, play)
        val pillWidth = pill?.let { it.width + gap } ?: 0
        val titleWidth = measurer.measure(title, style, maxLines = 1).size.width
        val ends = subcompose("controls") { Row(verticalAlignment = Alignment.CenterVertically) { controls() } }.first()
        val endsWidth = ends.maxIntrinsicWidth(Constraints.Infinity)
        val afterName = pillWidth + button.width + endsWidth + gap * 2
        val oneRow = titleWidth + afterName <= room
        val besideName = pill?.let { it.width + NAME_TO_SWITCH.roundToPx() } ?: 0
        // On a narrow phone the name gives way a little, as in the frame, before the switch leaves its side.
        // Each size is measured: a text's width does not follow its size exactly, and one pixel costs two letters.
        val titleFit = if (oneRow) {
            1f
        } else {
            TITLE_SIZES.firstOrNull { measurer.measure(title, NookType.display.scaled(scale * it), maxLines = 1).size.width <= room - besideName }
        }
        val beside = titleFit != null && (oneRow || pill == null || mayStandBeside)
        val nameRoom = room - if (oneRow) afterName else if (beside) besideName else 0
        val name = part("name", loose.copy(maxWidth = nameRoom)) {
            Column {
                NookScreenTitle(title, scale = if (beside) scale * (titleFit ?: 1f) else scale)
                count()
            }
        }
        val end = ends.measure(Constraints.fixedWidth(if (oneRow) endsWidth else (whole - button.width).coerceAtLeast(0)))
        val first = maxOf(icon.height, name.height, maxOf(if (beside) pill?.height ?: 0 else 0, if (oneRow) maxOf(button.height, end.height) else 0))
        val own = if (beside || pill == null) 0 else pill.height + rows
        val last = if (oneRow) 0 else maxOf(button.height, end.height) + rows
        layout(whole, first + own + last) {
            fun Placeable.middle(x: Int, top: Int, height: Int) = placeRelative(x, top + (height - this.height) / 2)
            icon.middle(0, 0, first)
            name.middle(icon.width + gap, 0, first)
            if (oneRow) {
                pill?.middle(whole - end.width - button.width - gap * 2 - pill.width, 0, first)
                button.middle(whole - end.width - gap - button.width, 0, first)
                end.middle(whole - end.width, 0, first)
            } else {
                if (beside) pill?.middle(whole - pill.width, 0, first) else pill?.placeRelative(0, first + rows)
                val top = first + own + rows
                button.middle(0, top, last - rows)
                end.middle(button.width, top, last - rows)
            }
        }
    }
}

@Composable
private fun FeedTile(glyph: @Composable () -> Unit, scale: Float) {
    val colors = LocalNookastColors.current
    Box(
        Modifier
            .size(56.dp * scale)
            .clip(NookShapes.scaled(NookShapes.lRadius, scale))
            // The glyph is onAccent: at night a solid accent, so it reads (design audit 1.2).
            .background(if (colors.isDark) SolidColor(colors.accent) else Brush.linearGradient(listOf(colors.accent, colors.accentStrong))),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.graphicsLayer {
                scaleX = GLYPH_SCALE
                scaleY = GLYPH_SCALE
            },
        ) { glyph() }
    }
}

/** The bar of a playlist: Back, its name with the count, Play where the thumb is. It stays over the list. */
@Composable
internal fun PlaylistBar(title: String, count: @Composable () -> Unit, play: (@Composable () -> Unit)?, onBack: () -> Unit, scale: Float) {
    Row(
        Modifier.fillMaxSize().padding(start = 8.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp * scale),
    ) {
        NookHeaderDisc(NookIcons.ChevronLeft, stringResource(R.string.back), onBack)
        Column(Modifier.weight(1f)) {
            Text(
                title,
                Modifier.semantics { heading() },
                style = NookType.heroTitle.scaled(scale).copy(brush = nookTitleBrush()),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            count()
        }
        play?.invoke()
    }
}

/** The count under a list's name; its place also says there is no internet. The spinner stays in view. */
@Composable
internal fun ListCount(text: String, loading: Boolean, scale: Float) {
    val colors = LocalNookastColors.current
    val style = NookType.meta.scaled(scale)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OfflineSlot(style, Modifier.weight(1f, fill = false)) {
            // «100 выпусков» leads with its number; a sentence such as «Новых нет» keeps one size.
            Text(remember(text) { if (text.firstOrNull()?.isDigit() == true) quietUnits(text) else AnnotatedString(text) }, style = style, color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (loading) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = colors.accentText)
    }
}

private val HEAD_GAP = 12.dp
private val NAME_TO_SWITCH = 12.dp

/** Narrower than this its words are too small to read, and it takes a row of its own. */
private val MIN_SWITCH = 140.dp

/** The sizes of the name beside the switch against its own, the first that fits. */
private val TITLE_SIZES = listOf(1f, 0.96f, 0.92f, 0.88f, 0.84f, 0.8f, 0.76f)
private val ROWS_GAP = 8.dp

/** From this type size «23 episodes» has no room beside the switch on a phone. */
private const val LARGE_TYPE = 1.3f

/** The width at usual type from which Play has room beside a playlist's name. */
internal val PLAY_IN_BAR = 300.dp

/** Callers draw the glyph for a 96 dp tile. */
private const val GLYPH_SCALE = 0.62f
