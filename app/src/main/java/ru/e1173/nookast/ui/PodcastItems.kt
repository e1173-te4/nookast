package ru.e1173.nookast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.data.PodcastFreshness
import ru.e1173.nookast.data.local.PodcastSubscriptionEntity
import ru.e1173.nookast.data.remote.PodcastCountDisplay
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookRowMeta
import ru.e1173.nookast.designsystem.NookRowMetaLine
import ru.e1173.nookast.designsystem.NookRowText
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.coverGlow
import ru.e1173.nookast.designsystem.currentRowCard
import ru.e1173.nookast.designsystem.listenedStrip
import ru.e1173.nookast.designsystem.rememberNookRowMetrics
import ru.e1173.nookast.designsystem.selectedGround

/** The podcast whose episode is in the player: lists of podcasts light it up (DEC-098). */
internal data class PlayingPodcast(val name: String = "", val isPlaying: Boolean = false) {
    fun isFrom(podcast: PodcastSubscriptionEntity) = name.isNotBlank() && podcast.name.trim().equals(name.trim(), ignoreCase = true)
}

internal val LocalPlayingPodcast = compositionLocalOf { PlayingPodcast() }

/** A cover of the grid without a frame; the playing podcast stands in soft light and has a coloured name. */
@Composable
internal fun PodcastGridItem(
    podcast: PodcastSubscriptionEntity,
    countDisplay: PodcastCountDisplay?,
    coverSize: Dp,
    freshness: PodcastFreshness?,
    /** Open in the pane beside the grid. */
    selected: Boolean,
    pressed: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalNookastColors.current
    val player = LocalPlayingPodcast.current
    val current = player.isFrom(podcast)
    val spoken = if (current) stringResource(R.string.current_episode) else null
    Column(
        Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.selectedGround(NookShapes.coverRadius, outset = 5.dp) else Modifier)
            .background(if (pressed) colors.tintContainer else androidx.compose.ui.graphics.Color.Transparent, NookShapes.m)
            .podcastClickable(onClick = onClick)
            .semantics {
                if (selected) this.selected = true
                if (spoken != null) stateDescription = spoken
            }
            .padding(bottom = 3.dp),
    ) {
        Box(Modifier.coverGlow(current, player.isPlaying, NookShapes.coverRadius)) {
            Artwork(
                url = podcast.artworkUrl,
                title = podcast.name,
                downloaded = false,
                badgeSize = 0.dp,
                cornerRadius = NookShapes.coverRadius,
                reloadKey = podcast.refreshedAtEpochMs,
                decodeSize = coverSize,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            )
            freshness?.let { FreshnessPill(it, Modifier.align(Alignment.BottomStart).padding(6.dp)) }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            podcast.name.ifBlank { stringResource(R.string.unknown_podcast) },
            style = NookType.rowTitle,
            color = if (current) colors.accentText else colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        // Large type wraps the line rather than hiding the total.
        Text(podcastCountLine(podcast, countDisplay), style = NookType.meta, color = colors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** The list row of a podcast: its strip is the share of played episodes. */
@Composable
internal fun PodcastListItem(
    podcast: PodcastSubscriptionEntity,
    countDisplay: PodcastCountDisplay?,
    freshness: PodcastFreshness?,
    /** Open in the pane beside the list: a quiet ground, no light. */
    selected: Boolean,
    largeControls: Boolean,
    pressed: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalNookastColors.current
    val metrics = rememberNookRowMetrics(largeControls)
    val player = LocalPlayingPodcast.current
    val current = player.isFrom(podcast)
    val shape = NookShapes.scaled(NookShapes.lRadius, metrics.scale)
    val cover = metrics.cover + 2.dp
    val spoken = if (current) stringResource(R.string.current_episode) else null
    val total = podcast.episodeCount ?: 0
    Row(
        Modifier
            .fillMaxWidth()
            .height(metrics.height)
            .then(if (current) Modifier.currentRowCard(metrics, player.isPlaying, metrics.contentStart + cover / 2) else Modifier.clip(shape))
            .then(if (pressed) Modifier.background(colors.tintContainer) else Modifier)
            .then(if (selected) Modifier.selectedGround(NookShapes.lRadius * metrics.scale, filled = !current) else Modifier)
            .listenedStrip({ if (total > 0) (podcast.episodesPlayed.toFloat() / total).coerceIn(0f, 1f) else 0f }, metrics, current)
            .podcastClickable(onClick = onClick)
            .semantics {
                if (selected) this.selected = true
                if (spoken != null) stateDescription = spoken
            }
            .padding(start = metrics.contentStart, end = 12.dp * metrics.scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(
            url = podcast.artworkUrl,
            title = podcast.name,
            downloaded = false,
            badgeSize = 0.dp,
            cornerRadius = metrics.coverRadius,
            reloadKey = podcast.refreshedAtEpochMs,
            decodeSize = cover,
            modifier = Modifier.size(cover),
        )
        Spacer(Modifier.width(metrics.coverGap))
        NookRowText(podcast.name.ifBlank { stringResource(R.string.unknown_podcast) }, metrics, Modifier.weight(1f), current = current) {
            // Beside the feed's state the short count leaves both of them room.
            val state = freshness?.let { freshnessText(it) }
            NookRowMetaLine(NookRowMeta(podcastCountLine(podcast, if (state != null) PodcastCountDisplay.UNPLAYED else countDisplay), name = state), metrics)
        }
        Icon(
            NookIcons.ChevronRight,
            contentDescription = null,
            tint = colors.textSecondary.copy(alpha = 0.75f),
            modifier = Modifier.padding(start = 8.dp).size(16.dp * metrics.scale),
        )
    }
}

/**
 * «549 of 552 left», the number itself brighter. The unplayed count alone only when the account chose it:
 * «total» is the server default and may not be a choice (DEC-095). A finished podcast tells its size.
 */
@Composable
private fun podcastCountLine(podcast: PodcastSubscriptionEntity, display: PodcastCountDisplay?): AnnotatedString {
    val total = podcast.episodeCount ?: 0
    val unplayed = (total - podcast.episodesPlayed).coerceAtLeast(0)
    if (unplayed == 0) return AnnotatedString(pluralStringResource(R.plurals.podcast_total_episodes, total, total))
    val line = if (display == PodcastCountDisplay.UNPLAYED) {
        stringResource(R.string.podcast_left, unplayed)
    } else {
        stringResource(R.string.podcast_left_of, unplayed, total)
    }
    val number = unplayed.toString()
    val at = line.indexOf(number)
    if (at < 0) return AnnotatedString(line)
    return buildAnnotatedString {
        append(line.take(at))
        withStyle(SpanStyle(color = LocalNookastColors.current.textPrimary, fontWeight = NookType.selectedWeight(true))) { append(number) }
        append(line.drop(at + number.length))
    }
}

/** What a feed's state is called; null for a living one. */
@Composable
internal fun freshnessText(freshness: PodcastFreshness): String? = when (freshness) {
    PodcastFreshness.QUIET_HALF_YEAR -> R.string.freshness_half_year
    PodcastFreshness.QUIET_YEAR -> R.string.freshness_year
    PodcastFreshness.ABANDONED -> R.string.freshness_abandoned
    PodcastFreshness.FEED_UNAVAILABLE -> R.string.freshness_feed_unavailable
    PodcastFreshness.SERVER_CANNOT_UPDATE -> R.string.freshness_server_cannot_update
    PodcastFreshness.ACTIVE -> null
}?.let { stringResource(it) }
