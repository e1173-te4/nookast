package ru.e1173.nookast.ui

import ru.e1173.nookast.designsystem.lightEmitter
import ru.e1173.nookast.designsystem.nookPressable
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.nookCard
import ru.e1173.nookast.designsystem.focusRing
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.NookRowMeta
import ru.e1173.nookast.designsystem.NookRowMetaLine
import ru.e1173.nookast.designsystem.NookRowMetrics
import ru.e1173.nookast.designsystem.NookRowText
import ru.e1173.nookast.designsystem.currentRowCard
import ru.e1173.nookast.designsystem.listenedShare
import ru.e1173.nookast.designsystem.listenedStrip
import ru.e1173.nookast.designsystem.quietUnits
import ru.e1173.nookast.designsystem.rememberNookRowMetrics
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookMiniPlayButton

/** One item of an episode row's or a list's "⋯" menu; [checked] makes it a switch. */
internal data class EpisodeMenuItem(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val destructive: Boolean = false,
    val checked: Boolean? = null,
)

/**
 * The one episode row of every list (redesign 1.2.10, DEC-098), straight on the background: the strip
 * with the heard part, the cover where the list shows it ([showArtwork]), the title first and one quiet
 * line under it, then Play and "⋯". Only the episode in the player stands on a lit card with a filled
 * Play. All rows of a list have one height ([rememberNookRowMetrics]). In selection mode the controls
 * become a check mark.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeRow(
    title: String,
    date: String?,
    artworkUrl: String,
    podcastName: String?,
    durationSeconds: Int?,
    listenedSeconds: Double?,
    completed: Boolean,
    downloaded: Boolean,
    downloading: Boolean,
    downloadProgress: Float?,
    playing: Boolean,
    largeControls: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    menu: List<EpisodeMenuItem>,
    modifier: Modifier = Modifier,
    /** The podcast in the quiet line, where the list mixes podcasts and shows no covers. */
    name: String? = null,
    showArtwork: Boolean = false,
    /** The episode that is loaded in the player, playing or paused. */
    current: Boolean = false,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    /** «Not listening», in a list that shows its hidden episodes. */
    hidden: Boolean = false,
    /** The user's server labels as dots after the time (BL-081). */
    labels: List<ru.e1173.nookast.core.sync.EpisodeLabel> = emptyList(),
) {
    val colors = LocalNookastColors.current
    val metrics = rememberNookRowMetrics(largeControls)
    val shape = RoundedCornerShape(metrics.cardRadius)
    val press = remember { MutableInteractionSource() }
    val playSlot = maxOf(metrics.play, 44.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(metrics.height)
            .nookPressable(press)
            .then(hiddenLook(hidden))
            .then(
                when {
                    selected -> Modifier.clip(shape).background(colors.tintContainer)
                    current -> Modifier.currentRowCard(
                        metrics,
                        playing,
                        lightX = if (showArtwork) metrics.contentStart + metrics.cover / 2 else metrics.moreWidth + playSlot / 2,
                        fromEnd = !showArtwork,
                    )
                    else -> Modifier.clip(shape)
                },
            )
            .listenedStrip({ listenedShare(durationSeconds, listenedSeconds, completed) }, metrics, current)
            .focusRing(shape)
            .combinedClickable(
                interactionSource = press,
                indication = androidx.compose.foundation.LocalIndication.current,
                role = Role.Button,
                onClick = onOpen,
                onLongClick = onLongPress,
            )
            .padding(start = metrics.contentStart),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showArtwork) {
            Artwork(
                url = artworkUrl,
                title = title,
                fallbackUrl = podcastArtworkFallback(podcastName),
                downloaded = false,
                badgeSize = 0.dp,
                cornerRadius = metrics.coverRadius,
                decodeSize = metrics.cover,
                modifier = Modifier.size(metrics.cover),
            )
            Spacer(Modifier.width(metrics.coverGap))
        }
        NookRowText(cleanEpisodeTitle(title).composed(), metrics, Modifier.weight(1f), current = current, dimmed = completed) {
            EpisodeRowMetaLine(durationSeconds, listenedSeconds, completed, downloaded, downloading, downloadProgress, current, name, date, labels, metrics)
        }
        Spacer(Modifier.width(4.dp))
        if (selectionMode) {
            EpisodeSelectionMark(selected, metrics.scale, onOpen)
        } else {
            NookMiniPlayButton(
                playing = playing,
                contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                onClick = onPlay,
                size = metrics.play,
                filled = current,
            )
            EpisodeMoreButton(menu, metrics.scale, width = metrics.moreWidth / metrics.scale)
        }
    }
}

/** The quiet line of an episode: its mark, the length or what is left, the podcast and the date. */
@Composable
internal fun EpisodeRowMetaLine(
    durationSeconds: Int?,
    listenedSeconds: Double?,
    completed: Boolean,
    downloaded: Boolean,
    downloading: Boolean,
    downloadProgress: Float?,
    current: Boolean,
    name: String?,
    date: String?,
    labels: List<ru.e1173.nookast.core.sync.EpisodeLabel>,
    metrics: NookRowMetrics,
) {
    val colors = LocalNookastColors.current
    val timing = episodeTiming(durationSeconds, listenedSeconds, completed)
    val text = timing.text.orEmpty()
    NookRowMetaLine(
        NookRowMeta(
            lead = if (completed || timing.started) androidx.compose.ui.text.AnnotatedString(text) else remember(text) { quietUnits(text) },
            name = name,
            date = date,
        ),
        metrics,
        leadColor = when {
            completed -> colors.success
            current -> colors.accentText
            else -> Color.Unspecified
        },
        leadStrong = current && !completed,
        trailing = { EpisodeLabelDots(labels, metrics.scale) },
        mark = {
            val size = 13.dp * metrics.scale
            if (completed) Icon(NookIcons.CheckBold, null, tint = colors.success, modifier = Modifier.size(size))
            EpisodeDownloadMark(downloaded, downloading, downloadProgress, size)
        },
    )
}

@Composable
private fun EpisodeSelectionMark(selected: Boolean, scale: Float, onToggle: () -> Unit) {
    val colors = LocalNookastColors.current
    Box(
        Modifier
            .size(48.dp * scale)
            .clip(CircleShape)
            .combinedClickable(role = Role.Checkbox, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(22.dp * scale)
                .background(if (selected) colors.accent else Color.Transparent, CircleShape)
                .border(1.5.dp, if (selected) colors.accent else colors.textSecondary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(NookIcons.CheckBold, null, tint = colors.onAccent, modifier = Modifier.size(12.dp * scale))
        }
    }
}

/**
 * The text column of an episode row. Every line is always laid out — an empty subtitle, no time
 * and no progress keep their space — so all rows of a list have one height (user, 27.10.2026).
 */
@Composable
internal fun EpisodeRowText(
    title: String,
    subtitle: String?,
    timeText: String?,
    started: Boolean,
    completed: Boolean,
    progress: Float,
    downloaded: Boolean,
    downloading: Boolean,
    downloadProgress: Float?,
    textScale: Float,
    modifier: Modifier = Modifier,
    titleLines: Int = 1,
    /** Beside the title; the time under them has the whole width. */
    trailing: @Composable () -> Unit = {},
    /** The user's server labels as dots after the time (BL-081). */
    labels: List<ru.e1173.nookast.core.sync.EpisodeLabel> = emptyList(),
) {
    val colors = LocalNookastColors.current
    // Car (user, 28.10.2026): the whole title should fit, so the large profile gives it two lines
    // and shrinks the type down to 12 sp before an ellipsis; the row height stays the same.
    val fitTitle = textScale > 1f
    Column(modifier) {
        Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
        Text(
            cleanEpisodeTitle(title).composed(),
            style = ru.e1173.nookast.designsystem.NookType.rowTitle.scaled(textScale),
            color = if (completed) colors.textSecondary else colors.textPrimary,
            minLines = titleLines,
            maxLines = titleLines,
            overflow = TextOverflow.Ellipsis,
            autoSize = if (fitTitle) {
                androidx.compose.foundation.text.TextAutoSize.StepBased(
                    minFontSize = 12.sp * textScale,
                    maxFontSize = 14.5.sp * textScale,
                    stepSize = 0.5.sp,
                )
            } else {
                null
            },
        )
        Text(
            subtitle.orEmpty(),
            style = ru.e1173.nookast.designsystem.NookType.bodySmall.scaled(textScale),
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        }
        trailing()
        }
        // The marks come first: a long time ends in an ellipsis instead of pushing them out.
        Row(
            Modifier.padding(top = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            EpisodeDownloadMark(downloaded, downloading, downloadProgress, 12.dp * textScale)
            Text(
                timeText.orEmpty(),
                Modifier.weight(1f, fill = false),
                style = ru.e1173.nookast.designsystem.NookType.meta.scaled(textScale),
                color = if (started) colors.accentText else colors.textSecondary,
                fontWeight = ru.e1173.nookast.designsystem.NookType.markedWeight(started),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            EpisodeLabelDots(labels, textScale)
        }
        // The progress hairline's slot exists for every row; only started episodes fill it.
        Box(
            Modifier
                .padding(top = 4.dp)
                .fillMaxWidth()
                .height(3.dp)
                .background(if (started && progress > 0f) colors.track else Color.Transparent, CircleShape),
        ) {
            if (started && progress > 0f) {
                Box(Modifier.fillMaxWidth(progress).height(3.dp).background(colors.trackFill, CircleShape))
            }
        }
    }
}

/** What an episode row or tile says about time: progress, whether started, the compact label. */
internal data class EpisodeTiming(val progress: Float, val started: Boolean, val text: String?)

@Composable
internal fun episodeTiming(durationSeconds: Int?, listenedSeconds: Double?, completed: Boolean): EpisodeTiming {
    val duration = durationSeconds?.takeIf { it > 0 }
    val listened = listenedSeconds?.takeIf { it > 0 } ?: 0.0
    val progress = if (duration != null) (listened / duration).toFloat().coerceIn(0f, 1f) else 0f
    val started = listened > 0 && !completed
    val text = when {
        completed -> stringResource(R.string.played)
        duration == null -> null
        started -> minutesLeftLabel(kotlin.math.ceil((duration - listened).coerceAtLeast(0.0) / 60.0).toInt().coerceAtLeast(1))
        else -> minutesLabel((duration / 60).coerceAtLeast(1))
    }
    return EpisodeTiming(progress, started, text)
}

/** The "⋯" button of an episode row or tile with its menu. */
@Composable
internal fun EpisodeMoreButton(
    menu: List<EpisodeMenuItem>,
    scale: Float,
    label: String = stringResource(R.string.episode_more_actions),
    width: Dp = 48.dp,
) {
    val colors = LocalNookastColors.current
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier
                // 48 × 48 dp: the smallest comfortable target (plan 5.5, audit 3.6).
                .size(width * scale, 48.dp * scale)
                .clip(CircleShape)
                .combinedClickable(role = Role.Button, onClick = { menuOpen = true })
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
                repeat(3) { Box(Modifier.size(3.5.dp * scale).background(colors.textSecondary, CircleShape)) }
            }
        }
        EpisodeMenu(menu, menuOpen, onDismiss = { menuOpen = false })
    }
}

/** The menu of an episode row, from its "⋯" button or a long press. */
@Composable
internal fun EpisodeMenu(menu: List<EpisodeMenuItem>, expanded: Boolean, onDismiss: () -> Unit) {
    ru.e1173.nookast.designsystem.NookMenu(expanded, onDismiss, minWidth = 230.dp) {
        menu.forEach { item ->
            ru.e1173.nookast.designsystem.NookMenuItem(
                item.label,
                onClick = {
                    onDismiss()
                    item.onClick()
                },
                icon = item.icon,
                destructive = item.destructive,
                checked = item.checked,
            )
        }
    }
}

/** The download mark of every list: a green arrow when the episode is on the device, a ring while loading. */
@Composable
internal fun EpisodeDownloadMark(
    downloaded: Boolean,
    downloading: Boolean,
    progress: Float?,
    size: androidx.compose.ui.unit.Dp,
) {
    val colors = LocalNookastColors.current
    when {
        downloaded -> Icon(NookIcons.Download, stringResource(R.string.episode_downloaded_state), Modifier.size(size), tint = colors.success)
        downloading -> CircularProgressIndicator(
            progress = { progress?.coerceIn(0f, 1f) ?: 0f },
            modifier = Modifier.size(size),
            strokeWidth = 1.5.dp,
            color = colors.success,
            trackColor = colors.divider,
        )
    }
}

/**
 * «Not going to listen» or «Return to the list», shared by the rows and the episode card.
 * It returns the item and never adds it to a list itself: a composable without a result can be paused
 * and run again on its own, after `buildList` has closed its list, and that crashed 1.2.8 (BL-090).
 */
@Composable
internal fun hiddenMenuItem(onHide: (() -> Unit)?, onRestore: (() -> Unit)?): EpisodeMenuItem? = when {
    onRestore != null -> EpisodeMenuItem(stringResource(R.string.episode_unhide), NookIcons.TurnBackLine, onRestore)
    onHide != null -> EpisodeMenuItem(stringResource(R.string.episode_hide), NookIcons.Shelf, onHide)
    else -> null
}

/** The standard "⋯" menu of an episode: add to the queue, mark played, download or delete. */
@Composable
internal fun standardEpisodeMenu(
    downloaded: Boolean,
    completed: Boolean,
    onAddToQueue: () -> Unit,
    onMarkPlayed: () -> Unit,
    onMarkUnplayed: (() -> Unit)?,
    onDownload: () -> Unit,
    onDeleteDownload: (() -> Unit)?,
    /** «Not going to listen» and its return, where they have a place ([HiddenEpisodesUi]). */
    onHide: (() -> Unit)? = null,
    onRestore: (() -> Unit)? = null,
): List<EpisodeMenuItem> = buildList {
    add(EpisodeMenuItem(stringResource(R.string.add_to_queue), NookIcons.ListPlus, onAddToQueue))
    if (completed && onMarkUnplayed != null) {
        add(EpisodeMenuItem(stringResource(R.string.mark_unplayed), NookIcons.CircleDot, onMarkUnplayed))
    } else {
        add(EpisodeMenuItem(stringResource(R.string.mark_played_action), NookIcons.CheckLine, onMarkPlayed))
    }
    hiddenMenuItem(onHide, onRestore)?.let(::add)
    if (downloaded && onDeleteDownload != null) {
        add(EpisodeMenuItem(stringResource(R.string.delete_download), NookIcons.Trash, onDeleteDownload, destructive = true))
    } else if (!downloaded) {
        add(EpisodeMenuItem(stringResource(R.string.download_episode), NookIcons.DownloadLine, onDownload))
    }
}

/**
 * The tile form of [EpisodeRow] for the Feed and smart playlists (user, 27.10.2026), in the spirit
 * of the podcast grid: the cover on top with the shared Play disc on its corner, then the same
 * text column with a two-line title. Every slot is reserved, so all tiles of a grid match.
 */
@Composable
internal fun EpisodeTile(
    title: String,
    subtitle: String?,
    artworkUrl: String,
    podcastName: String?,
    durationSeconds: Int?,
    listenedSeconds: Double?,
    completed: Boolean,
    downloaded: Boolean,
    downloading: Boolean,
    downloadProgress: Float?,
    playing: Boolean,
    largeControls: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    menu: List<EpisodeMenuItem>,
    modifier: Modifier = Modifier,
    /** Loaded in the player: its Play lights the tile (4.12). */
    current: Boolean = false,
    hidden: Boolean = false,
    /** The user's server labels as dots after the time (BL-081). */
    labels: List<ru.e1173.nookast.core.sync.EpisodeLabel> = emptyList(),
) {
    val colors = LocalNookastColors.current
    val scale = if (largeControls) 4f / 3f else 1f
    val textScale = if (largeControls) 1.12f else 1f
    val timing = episodeTiming(durationSeconds, listenedSeconds, completed)
    val tilePress = remember { MutableInteractionSource() }
    val tileLight = ru.e1173.nookast.designsystem.rememberLightSource()
    val shape = RoundedCornerShape(ru.e1173.nookast.designsystem.NookShapes.lRadius * scale)
    Column(
        modifier
            .fillMaxWidth()
            .nookPressable(tilePress)
            .then(hiddenLook(hidden))
            .nookCard(
                radius = ru.e1173.nookast.designsystem.NookShapes.lRadius * scale,
                light = tileLight.takeIf { current },
                lightPlaying = playing,
            )
            .combinedClickable(
                interactionSource = tilePress,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = onOpen,
            )
            .padding(8.dp * scale),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            Artwork(
                url = artworkUrl,
                title = title,
                fallbackUrl = podcastArtworkFallback(podcastName),
                downloaded = false,
                badgeSize = 0.dp,
                cornerRadius = ru.e1173.nookast.designsystem.NookShapes.coverRadius,
                modifier = Modifier.fillMaxSize(),
            )
            NookMiniPlayButton(
                playing = playing,
                contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                onClick = onPlay,
                size = 40.dp * scale,
                modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp).then(if (current) Modifier.lightEmitter(tileLight) else Modifier),
            )
        }
            EpisodeRowText(
                title = title,
                subtitle = subtitle,
                timeText = timing.text,
                started = timing.started,
                completed = completed,
                progress = timing.progress,
                downloaded = downloaded,
                downloading = downloading,
                downloadProgress = downloadProgress,
                textScale = textScale,
                titleLines = 2,
                labels = labels,
                trailing = { EpisodeMoreButton(menu, scale, width = 40.dp) },
                modifier = Modifier.padding(start = 2.dp, top = 8.dp * scale),
            )
    }
}

/**
 * Feeds sometimes send «й» as «и» + a combining breve; Manrope has no mark positioning, so the
 * breve drifted beside the letter (user, 28.10.2026: «про̆йти»). NFC composes it into one glyph.
 */
internal fun String.composed(): String =
    if (java.text.Normalizer.isNormalized(this, java.text.Normalizer.Form.NFC)) this
    else java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFC)
