package ru.e1173.nookast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.designsystem.DockReturn
import ru.e1173.nookast.designsystem.DockShelf
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookBottomCard
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.player.PlaybackUiState
import ru.e1173.nookast.player.SET_ASIDE_MS
import ru.e1173.nookast.player.SetAsideEpisode

/** The shelf of the player's dock: what it hides, or for eight seconds the way back. Null without the mark on the server. */
@Composable
internal fun playerShelf(
    preview: QueueListEntry?,
    current: QueueListEntry?,
    aside: SetAsideEpisode?,
    saved: Boolean,
    available: Boolean,
    onHidePreview: (QueueListEntry) -> Unit,
    onSetAside: (QueueListEntry) -> Unit,
    onReturn: () -> Unit,
): DockShelf? {
    if (!available) return null
    val shown = preview ?: current
    return DockShelf(
        label = stringResource(R.string.episode_hide),
        // A favourite is not hidden anywhere in the app; an episode the server does not know cannot be.
        enabled = shown != null && shown.episodeId > 0 && !saved,
        onClick = { if (preview != null) onHidePreview(preview) else current?.let(onSetAside) },
        returning = aside?.takeIf { preview == null }?.let { DockReturn(stringResource(R.string.undo_action), it.untilMs, it.offerMs, onReturn) },
    )
}

/** «More» of the player (DEC-098): the rare things about this episode, under half the screen high. */
@Composable
internal fun PlayerMoreCard(
    state: PlaybackUiState,
    entry: QueueListEntry?,
    largeControls: Boolean,
    onDismiss: () -> Unit,
    onStartOver: (() -> Unit)?,
    onRemoveFromQueue: (() -> Unit)?,
    onPodcastSettings: (() -> Unit)?,
) {
    val scale = if (largeControls) 1.2f else 1f
    val title = state.title.ifBlank { entry?.episodeTitle.orEmpty() }
    val podcast = state.podcastName.ifBlank { entry?.podcastName.orEmpty() }
    val facts = listOfNotNull(podcast.takeIf(String::isNotBlank), episodeDateLabel(entry?.publishedAt), resources().sizeText(state))
    NookBottomCard(
        title = cleanEpisodeTitle(title),
        subtitle = facts.joinToString(META_SEPARATOR),
        onDismiss = onDismiss,
        scale = scale,
        leading = {
            Artwork(
                url = entry?.artworkUrl.orEmpty().ifBlank { state.artworkUrl },
                title = title,
                fallbackUrl = podcastArtworkFallback(podcast),
                downloaded = false,
                badgeSize = 0.dp,
                cornerRadius = 8.dp,
                decodeSize = COVER * scale,
                modifier = Modifier.size(COVER * scale),
            )
        },
    ) { close -> PlayerMoreRows(state.currentEpisodeId, podcast, scale, { close(it) }, onStartOver, onRemoveFromQueue, onPodcastSettings) }
}

/** One card of rows, each with what it holds now on the right. */
@Composable
internal fun PlayerMoreRows(
    episodeId: Int?,
    podcast: String,
    scale: Float,
    close: (() -> Unit) -> Unit,
    onStartOver: (() -> Unit)?,
    onRemoveFromQueue: (() -> Unit)?,
    onPodcastSettings: (() -> Unit)?,
) {
    val colors = LocalNookastColors.current
    val labels = LocalEpisodeLabels.current[episodeId].orEmpty()
    val skip = LocalPodcastSkips.current(podcast)
    val skipText = if (skip.startSeconds == 0 && skip.endSeconds == 0) skipLabel(0) else "${skipLabel(skip.startSeconds)} · ${skipLabel(skip.endSeconds)}"
    val rows = buildList<@Composable () -> Unit> {
        onStartOver?.let { action -> add { MoreRow(NookIcons.StartOver, stringResource(R.string.player_start_over), null, scale) { close(action) } } }
        onRemoveFromQueue?.let { action -> add { MoreRow(NookIcons.QueueRemove, stringResource(R.string.episode_card_remove_from_queue), null, scale) { close(action) } } }
        // The labels are only shown (DEC-094): without any there is nothing to say.
        if (labels.isNotEmpty()) add { MoreRow(NookIcons.Tag, stringResource(R.string.player_labels), labels.joinToString { it.name }, scale, null) }
        onPodcastSettings?.let { action -> add { MoreRow(NookIcons.SkipEnds, stringResource(R.string.player_skip_ends), skipText, scale) { close(action) } } }
    }
    Column(Modifier.fillMaxWidth().clip(NookShapes.l).background(colors.tintContainer.copy(alpha = if (colors.isDark) 0.12f else 0.6f))) {
        rows.forEachIndexed { index, row ->
            if (index > 0) Box(Modifier.padding(start = 52.dp * scale).fillMaxWidth().height(1.dp).background(colors.divider.copy(alpha = colors.divider.alpha * 0.6f)))
            row()
        }
    }
}

@Composable
private fun MoreRow(icon: ImageVector, text: String, value: String?, scale: Float, onClick: (() -> Unit)?) {
    val colors = LocalNookastColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.semantics(mergeDescendants = true) {})
            .heightIn(min = 52.dp * scale)
            .padding(horizontal = 16.dp * scale),
        horizontalArrangement = Arrangement.spacedBy(16.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp * scale), tint = if (colors.isDark) colors.textPrimary else colors.accentText)
        Text(text, Modifier.weight(1f).padding(vertical = 6.dp), style = NookType.rowTitle.scaled(scale), color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (value != null) Text(value, style = NookType.bodySmall.scaled(scale), color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val COVER = 54.dp
