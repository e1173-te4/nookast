package ru.e1173.nookast.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.core.sync.EpisodeLabel
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookThemeWave
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.focusRing
import ru.e1173.nookast.designsystem.nookCard
import ru.e1173.nookast.designsystem.nookPressable
import ru.e1173.nookast.designsystem.quietUnits

/**
 * An episode on Home (redesign 1.2.10, DEC-098): these lists are short and each card is about one thing,
 * how much is left. So the progress is the theme's own wave, without a thumb — there is nothing to
 * drag here — and the time stands large at its end. The cover names the podcast; TalkBack says it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DashboardEpisodeCard(
    title: String,
    artworkUrl: String,
    podcastName: String?,
    durationSeconds: Int?,
    listenedSeconds: Double?,
    completed: Boolean,
    downloaded: Boolean,
    downloading: Boolean,
    downloadProgress: Float?,
    largeControls: Boolean,
    onOpen: () -> Unit,
    menu: List<EpisodeMenuItem>,
    modifier: Modifier = Modifier,
    labels: List<EpisodeLabel> = emptyList(),
) {
    val colors = LocalNookastColors.current
    val scale = if (largeControls) CAR_SCALE else 1f
    val timing = episodeTiming(durationSeconds, listenedSeconds, completed)
    val press = remember { MutableInteractionSource() }
    var menuOpen by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .nookPressable(press)
                .nookCard(radius = NookShapes.lRadius * scale)
                .focusRing(NookShapes.scaled(NookShapes.lRadius, scale))
                .combinedClickable(
                    interactionSource = press,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onOpen,
                    onLongClick = { menuOpen = true },
                )
                .heightIn(min = 84.dp * scale)
                .padding(start = 11.dp * scale, end = 14.dp * scale, top = 8.dp * scale, bottom = 8.dp * scale),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp * scale),
        ) {
            Artwork(
                url = artworkUrl,
                title = title,
                fallbackUrl = podcastArtworkFallback(podcastName),
                downloaded = false,
                badgeSize = 0.dp,
                cornerRadius = NookShapes.coverSmallRadius,
                decodeSize = 60.dp * scale,
                modifier = Modifier.size(60.dp * scale),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp * scale)) {
                Text(
                    cleanEpisodeTitle(title).composed(),
                    style = NookType.rowTitle.scaled(scale),
                    color = if (completed) colors.textSecondary else colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                    NookThemeWave(timing.progress.takeUnless { completed } ?: 1f, Modifier.weight(1f), scale)
                    // As wide as the longest usual time, so the tracks of all cards end on one line.
                    Row(
                        Modifier.widthIn(min = timeWidth(scale)),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp * scale, Alignment.End),
                    ) {
                        EpisodeDownloadMark(downloaded, downloading, downloadProgress, 13.dp * scale)
                        EpisodeLabelDots(labels, scale)
                        val time = timing.text.orEmpty()
                        val spoken = listOfNotNull(time.ifBlank { null }, podcastName?.ifBlank { null }).joinToString()
                        Text(
                            if (completed) quietUnits(time) else quietUnits(time, colors.textPrimary),
                            Modifier.semantics { contentDescription = spoken },
                            style = NookType.rowMeta.scaled(scale),
                            color = if (completed) colors.success else colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        EpisodeMenu(menu, menuOpen, onDismiss = { menuOpen = false })
    }
}

@Composable
private fun timeWidth(scale: Float): Dp {
    val measurer = rememberTextMeasurer()
    val longest = quietUnits(minutesLeftLabel(LONGEST_USUAL))
    val style = NookType.rowMeta.scaled(scale)
    val width = remember(longest, style, measurer) { measurer.measure(longest, style, maxLines = 1).size.width }
    return minOf(with(LocalDensity.current) { width.toDp() }, MAX_TIME * scale)
}

/** 1 h 58 min. */
private const val LONGEST_USUAL = 118
private val MAX_TIME = 132.dp
private const val CAR_SCALE = 1.2f
