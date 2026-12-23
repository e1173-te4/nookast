package ru.e1173.nookast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.data.remote.DashboardAnalytics
import ru.e1173.nookast.data.remote.DashboardDay
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.focusRing
import ru.e1173.nookast.designsystem.nookCard
import ru.e1173.nookast.designsystem.nookSkeleton
import ru.e1173.nookast.designsystem.snowDusted

/**
 * «Your week» (BL-072, DEC-090): the week's time and the daily average, a bar per day, one line of
 * totals and the podcast of the week.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DashboardWeekCard(
    analytics: DashboardAnalytics,
    loading: Boolean,
    large: Boolean,
    onOpenPodcast: (() -> Unit)?,
) {
    val colors = LocalNookastColors.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ru.e1173.nookast.designsystem.NookSectionTitle(
            stringResource(R.string.dashboard_week_title),
            Modifier.padding(start = 4.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .snowDusted(ru.e1173.nookast.designsystem.NookShapes.lRadius, seed = 7)
                .nookCard(radius = ru.e1173.nookast.designsystem.NookShapes.lRadius)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val days = analytics.recentDays
            if (loading && days.isEmpty()) {
                Box(Modifier.fillMaxWidth(0.55f).height(40.dp).nookSkeleton())
                ru.e1173.nookast.designsystem.NookSkeletonBlock(120.dp)
                return@Column
            }
            val weekSeconds = if (days.isEmpty()) analytics.weeklyListenSeconds else days.sumOf { it.listenSeconds }
            val shownWeekSeconds by androidx.compose.animation.core.animateIntAsState(
                weekSeconds.toInt(),
                ru.e1173.nookast.designsystem.NookMotion.slow(),
                label = "weekTotal",
            )
            // The average stands beside the total and goes under it when the text is large.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    // Counts on from the previous total over Slow, in table figures (design audit 5.5).
                    listeningTime(shownWeekSeconds.toLong()),
                    style = ru.e1173.nookast.designsystem.NookType.display.scaled(if (large) 1.2f else 1f).copy(fontFeatureSettings = "tnum"),
                    color = colors.textPrimary,
                )
                Text(
                    stringResource(R.string.dashboard_week_average, listeningTime(weekSeconds / 7)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
            if (days.size == 7) DashboardWeekChart(days, large)
            HorizontalDivider(color = colors.cardOutline)
            val finished = pluralStringResource(
                R.plurals.dashboard_week_finished,
                analytics.weeklyCompletedEpisodes,
                analytics.weeklyCompletedEpisodes,
            )
            val activeDays = days.count { it.listenSeconds > 0 }
            Text(
                if (days.isEmpty()) {
                    finished
                } else {
                    stringResource(
                        R.string.dashboard_week_summary,
                        finished,
                        pluralStringResource(R.plurals.dashboard_week_active_days, activeDays, activeDays),
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary,
            )
            if (analytics.weekPodcastName.isNotBlank()) {
                WeekPodcastRow(
                    name = analytics.weekPodcastName,
                    seconds = analytics.weekPodcastSeconds,
                    artworkUrl = analytics.weekPodcastArtworkUrl.takeIf(String::isNotBlank),
                    onClick = onOpenPodcast,
                )
            }
        }
    }
}

/**
 * Seven bars without tracks or guides. A day without listening is a dash; the figure stands over
 * the chosen bar, today's at first. A tap or a slide chooses a day, a second tap returns to today.
 */
@Composable
private fun DashboardWeekChart(days: List<DashboardDay>, large: Boolean) {
    val colors = LocalNookastColors.current
    val locale = LocalConfiguration.current.locales[0]
    val today = days.lastIndex
    var selected by remember(days.last().label) { mutableIntStateOf(today) }
    val peak = days.maxOf { it.listenSeconds }.coerceAtLeast(1L).toFloat()
    val plotHeight = if (large) 120.dp else 80.dp
    val haptics = ru.e1173.nookast.designsystem.rememberNookHaptics()
    // Bars rise from zero left to right, 30 ms apart, each over Emphasized; once per visit (design audit 5.5).
    val grow = remember { androidx.compose.animation.core.Animatable(0f) }
    val reducedMotion = ru.e1173.nookast.designsystem.rememberReducedMotion()
    LaunchedEffect(Unit) {
        if (reducedMotion) grow.snapTo(1f) else grow.animateTo(1f, androidx.compose.animation.core.tween(WEEK_GROW_MS, easing = androidx.compose.animation.core.LinearEasing))
    }
    fun choose(index: Int) {
        if (index != selected) haptics.tick()
        selected = index
    }

    // The height of a day's bar; the shortest listening still stands above the dash.
    fun barHeight(seconds: Long) = if (seconds <= 0L) WEEK_DASH else (plotHeight * (seconds / peak)).coerceAtLeast(WEEK_MIN_BAR)

    Layout(
        // Keyed like the choice: a new day makes a new state for the slide to write to.
        modifier = Modifier.fillMaxWidth().pointerInput(days.last().label) {
            detectHorizontalDragGestures { change, _ ->
                choose((change.position.x / size.width * days.size).toInt().coerceIn(0, today))
            }
        },
        content = {
            Text(
                listeningTime(days[selected].listenSeconds),
                style = ru.e1173.nookast.designsystem.NookType.meta,
                color = colors.accentText,
                fontWeight = ru.e1173.nookast.designsystem.NookType.highlightWeight(true),
                maxLines = 1,
                softWrap = false,
                // The chosen day says its figure itself.
                modifier = Modifier.semantics { hideFromAccessibility() },
            )
            days.forEachIndexed { index, day ->
                val date = runCatching { java.time.LocalDate.parse(day.label) }.getOrNull()
                fun weekday(style: java.time.format.TextStyle) = date?.dayOfWeek?.getDisplayName(style, locale)
                    ?.replaceFirstChar { it.titlecase(locale) }.orEmpty()
                val spoken = stringResource(
                    R.string.dashboard_day_minutes,
                    weekday(java.time.format.TextStyle.FULL_STANDALONE),
                    listeningTime(day.listenSeconds),
                )
                val chosen = index == selected
                val interaction = remember { MutableInteractionSource() }
                Column(
                    Modifier
                        .focusRing(ru.e1173.nookast.designsystem.NookShapes.s)
                        .selectable(
                            selected = chosen,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                            onClick = { choose(if (chosen) today else index) },
                        )
                        .semantics { contentDescription = spoken },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.fillMaxWidth().height(plotHeight), contentAlignment = Alignment.BottomCenter) {
                        val silent = day.listenSeconds <= 0L
                        val elapsed = grow.value * WEEK_GROW_MS - index * WEEK_STAGGER_MS
                        val rise = if (silent) 1f else androidx.compose.animation.core.FastOutSlowInEasing.transform(
                            (elapsed / ru.e1173.nookast.designsystem.NookMotion.EMPHASIZED_MS).coerceIn(0f, 1f),
                        )
                        val height = barHeight(day.listenSeconds) * rise
                        Box(
                            Modifier
                                .width(WEEK_BAR)
                                .height(height)
                                .background(
                                    when {
                                        silent && !chosen -> colors.textSecondary.copy(alpha = 0.45f)
                                        chosen -> colors.accent
                                        else -> colors.accent.copy(alpha = 0.45f)
                                    },
                                    RoundedCornerShape(minOf(WEEK_BAR, height) / 2),
                                ),
                        )
                    }
                    Text(
                        weekday(java.time.format.TextStyle.SHORT_STANDALONE),
                        style = ru.e1173.nookast.designsystem.NookType.meta,
                        color = if (chosen) colors.accentText else colors.textSecondary,
                        fontWeight = ru.e1173.nookast.designsystem.NookType.highlightWeight(chosen),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val slot = width / days.size
        val figure = measurables.first().measure(Constraints(maxWidth = width))
        val columns = measurables.drop(1).map { it.measure(Constraints.fixedWidth(slot)) }
        // Room for the figure over the tallest bar.
        val headroom = figure.height + 4.dp.roundToPx()
        val height = headroom + columns.maxOf { it.height }
        val left = (width - slot * days.size) / 2
        layout(width, height) {
            columns.forEachIndexed { index, column -> column.place(left + slot * index, headroom) }
            val center = left + slot * selected + slot / 2
            val x = (center - figure.width / 2).coerceIn(0, (width - figure.width).coerceAtLeast(0))
            // A figure wider than its column clears the neighbours' bars too.
            val bar = WEEK_BAR.roundToPx()
            val tallest = days.indices.filter { index ->
                val barLeft = left + slot * index + (slot - bar) / 2
                index == selected || (barLeft < x + figure.width && barLeft + bar > x)
            }.maxOf { barHeight(days[it].listenSeconds).roundToPx() }
            figure.place(x, plotHeight.roundToPx() - tallest)
        }
    }
}

@Composable
private fun WeekPodcastRow(name: String, seconds: Long, artworkUrl: String?, onClick: (() -> Unit)?) {
    val colors = LocalNookastColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(ru.e1173.nookast.designsystem.NookShapes.m)
            // A podcast the library no longer has is named, not opened.
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Artwork(
            url = artworkUrl ?: podcastArtworkFallback(name).orEmpty(),
            title = name,
            fallbackUrl = podcastArtworkFallback(name),
            downloaded = false,
            badgeSize = 0.dp,
            cornerRadius = ru.e1173.nookast.designsystem.NookShapes.coverSmallRadius,
            modifier = Modifier.size(32.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.dashboard_week_podcast), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
            Text(name, style = ru.e1173.nookast.designsystem.NookType.rowTitle, color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(listeningTime(seconds), style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
        if (onClick != null) {
            Icon(
                ru.e1173.nookast.designsystem.NookIcons.ChevronDown,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = -90f },
            )
        }
    }
}

@Composable
private fun listeningTime(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val hours = safe / 3_600L
    val minutes = safe % 3_600L / 60L
    return when {
        hours > 0L -> stringResource(R.string.dashboard_hours_minutes, hours, minutes)
        // Under a minute is still listening: «0 min» over a bar would deny it.
        safe > 0L && minutes == 0L -> stringResource(R.string.dashboard_minutes, 1L)
        else -> stringResource(R.string.dashboard_minutes, minutes)
    }
}

private val WEEK_BAR = 18.dp
private val WEEK_DASH = 2.dp
private val WEEK_MIN_BAR = 6.dp
private const val WEEK_STAGGER_MS = 30f
private const val WEEK_GROW_MS = ru.e1173.nookast.designsystem.NookMotion.EMPHASIZED_MS + 6 * 30
