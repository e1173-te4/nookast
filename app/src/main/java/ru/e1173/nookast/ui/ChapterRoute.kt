package ru.e1173.nookast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookPlayerType
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.RoutePart
import ru.e1173.nookast.designsystem.chapterRoute
import ru.e1173.nookast.designsystem.currentChapterCard

/** The chapter that plays, or -1 before the first and for an episode that does not play. */
internal fun currentChapterIndex(chapters: List<DescriptionTimestamp>, positionMs: Long): Int = chapters.indexOfLast { it.positionMs <= positionMs }

/** What the short list shows: two chapters behind the current one and three ahead, always the same number while there are enough. */
internal fun chapterWindow(count: Int, current: Int): IntRange {
    if (count <= SHORT_LIST + 1) return 0 until count
    val from = (current.coerceAtLeast(0) - CHAPTERS_BEHIND).coerceIn(0, count - SHORT_LIST)
    return from until from + SHORT_LIST
}

/**
 * The chapters as a way (DEC-102): a station for every chapter, full behind, a ring at the current one, open
 * ahead. Behind is dimmed, the current one lies on the lit glass card. A tap plays from there. Also in the
 * episode card, where nothing is current unless the episode plays.
 */
@Composable
internal fun ChapterList(
    chapters: List<DescriptionTimestamp>,
    positionMs: Long,
    largeControls: Boolean,
    onSelect: (Long) -> Unit,
    durationMs: Long = 0L,
    playing: Boolean = false,
    /** What the card leaves at its sides and below the list: the line above «All chapters» runs across the whole card, and that row takes the place below. */
    cardSide: Dp = 0.dp,
    cardBottom: Dp = 0.dp,
) {
    val colors = LocalNookastColors.current
    val currentLabel = stringResource(R.string.current_chapter)
    val current = currentChapterIndex(chapters, positionMs)
    var expanded by rememberSaveable(chapters.size, chapters.firstOrNull()?.label) { mutableStateOf(false) }
    val shown = if (expanded) chapters.indices else chapterWindow(chapters.size, current)
    val scale = if (largeControls) 1.2f else 1f
    val textStyle = if (largeControls) MaterialTheme.typography.bodyLarge.merge(NookPlayerType.chaptersLarge) else MaterialTheme.typography.bodyMedium.merge(NookPlayerType.chapters)
    // The middle of a title's first line, where its station stands.
    val stationY = 8.dp * scale + with(LocalDensity.current) { textStyle.lineHeight.toDp() } / 2
    Column {
        for (index in shown) {
            val chapter = chapters[index]
            val isCurrent = index == current
            val part = when {
                index < current -> RoutePart.BEHIND
                isCurrent -> RoutePart.CURRENT
                else -> RoutePart.AHEAD
            }
            if (index > shown.first && !isCurrent && index != current + 1) {
                Box(Modifier.padding(start = TEXT_START * scale).fillMaxWidth().height(1.dp).drawBehind { drawRect(colors.divider, alpha = 0.6f) })
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (isCurrent) {
                            // Its glass reaches past the text on both sides, so all the times keep one edge.
                            Modifier.outset(OUTSET)
                                .currentChapterCard(playing, lightX = ROUTE_X * scale + OUTSET, scale)
                                .chapterRoute(part, ROUTE_X * scale + OUTSET, stationY, scale, first = index == shown.first, last = index == shown.last, more = if (index == shown.first) index > 0 else index < chapters.lastIndex)
                        } else {
                            // Outside the clip: the way runs on over the line between two rows.
                            Modifier.chapterRoute(part, ROUTE_X * scale, stationY, scale, first = index == shown.first, last = index == shown.last, more = if (index == shown.first) index > 0 else index < chapters.lastIndex).clip(NookShapes.s)
                        },
                    )
                    .clickable(role = Role.Button) { onSelect(chapter.positionMs) }
                    .semantics { if (isCurrent) stateDescription = currentLabel }
                    .heightIn(min = 48.dp * scale)
                    .padding(horizontal = if (isCurrent) OUTSET else 0.dp)
                    .padding(start = TEXT_START * scale, top = 8.dp * scale, bottom = 8.dp * scale),
                verticalAlignment = if (isCurrent) Alignment.Top else Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        chapter.label,
                        style = textStyle,
                        color = if (index < current) colors.textSecondary else colors.textPrimary,
                        fontWeight = NookPlayerType.chapterWeight(isCurrent),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val end = chapters.getOrNull(index + 1)?.positionMs ?: durationMs
                    if (isCurrent && end > positionMs) {
                        Text(
                            minutesLeftLabel((((end - positionMs) + 59_999L) / 60_000L).toInt()),
                            style = MaterialTheme.typography.bodyMedium.merge(if (largeControls) NookPlayerType.cardLabelLarge else NookPlayerType.cardLabel),
                            color = colors.accentText,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    formatPlaybackTime(chapter.positionMs),
                    style = textStyle.merge(NookPlayerType.chapterTimeQuiet),
                    textAlign = TextAlign.End,
                    color = colors.textSecondary,
                )
            }
        }
        if (shown.count() < chapters.size || expanded) {
            // The glass of the current chapter does not touch the line.
            if (current == shown.last) Spacer(Modifier.height(4.dp))
            Box(Modifier.outset(cardSide).fillMaxWidth().height(1.dp).drawBehind { drawRect(colors.divider, alpha = 0.6f) })
            Row(
                Modifier.outset(cardSide).fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }.heightIn(min = 48.dp * scale),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (expanded) stringResource(R.string.chapters_fewer) else pluralStringResource(R.plurals.chapters_all, chapters.size, chapters.size),
                    style = if (largeControls) NookPlayerType.chaptersFoldLarge else NookPlayerType.chaptersFold,
                    color = colors.accentText,
                )
                Icon(if (expanded) NookIcons.ChevronUp else NookIcons.ChevronDown, null, Modifier.size(14.dp * scale), tint = colors.accentText)
            }
        } else {
            Spacer(Modifier.height(cardBottom))
        }
    }
}

private const val CHAPTERS_BEHIND = 2
private const val SHORT_LIST = 6
private val ROUTE_X = 15.dp
private val OUTSET = 6.dp

/** Wider than its place by [by] on each side. */
private fun Modifier.outset(by: Dp): Modifier = layout { measurable, constraints ->
    val more = by.roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * more, maxWidth = constraints.maxWidth + 2 * more))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-more, 0) }
}
private val TEXT_START = 38.dp
