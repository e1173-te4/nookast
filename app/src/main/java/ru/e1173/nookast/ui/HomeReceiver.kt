package ru.e1173.nookast.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToInt
import ru.e1173.nookast.R
import ru.e1173.nookast.data.stats.HomeStats
import ru.e1173.nookast.data.stats.OldShare
import ru.e1173.nookast.data.stats.Receiver
import ru.e1173.nookast.data.stats.receiver
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookMotion
import ru.e1173.nookast.designsystem.NookSlider
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.rememberNookHaptics
import ru.e1173.nookast.designsystem.rememberReducedMotion

/**
 * «Time receiver» (BL-119): a bar per release year of what was listened to in the last twelve months.
 * The slider, or a finger along the bars, tunes to a year.
 */
@Composable
internal fun HomeReceiver(
    stats: HomeStats,
    today: LocalDate,
    large: Boolean,
    /** Opens the sky of finished episodes (BL-122); no button until that screen exists. */
    onOpenSky: (() -> Unit)? = null,
) {
    val receiver = remember(stats, today) { stats.receiver(today) } ?: return
    val scale = homeStatsScale(large)
    val colors = LocalNookastColors.current
    val columns = receiver.columns
    // The year itself is kept: tomorrow's statistics may begin with another one. 0: not chosen yet.
    var kept by rememberSaveable { mutableIntStateOf(0) }
    val index = (if (columns.any { it.year == kept }) kept else receiver.start) - columns.first().year
    val chosen = columns[index]
    val choose = { next: Int -> kept = columns[next.coerceIn(0, columns.lastIndex)].year }
    val year = stringResource(R.string.receiver_year, chosen.year)
    val count = pluralStringResource(R.plurals.receiver_episodes, chosen.episodes, chosen.episodes)
    val podcasts = chosen.podcasts.joinToString(", ")
    HomeStatsSection(
        title = stringResource(R.string.receiver_title),
        subtitle = stringResource(R.string.receiver_subtitle),
        large = large,
        snow = 11,
    ) {
        val label = stringResource(R.string.receiver_choose)
        val spoken = listOf(year, count, podcasts).filter(String::isNotEmpty).joinToString(", ")
        // One control for TalkBack: it says what the year holds, volume keys go to the next one.
        Column(
            Modifier.clearAndSetSemantics {
                contentDescription = label
                stateDescription = spoken
                progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..columns.lastIndex.toFloat(), (columns.size - 2).coerceAtLeast(0))
                setProgress { target ->
                    val next = target.roundToInt().coerceIn(0, columns.lastIndex)
                    (next != index).also { choose(next) }
                }
            },
        ) {
            ReceiverBars(receiver, index, scale, choose)
            NookSlider(
                value = index.toFloat(),
                onValueChange = { choose(it.roundToInt()) },
                valueRange = 0f..columns.lastIndex.toFloat(),
                steps = columns.size - 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                // The middle year stands under its own bar only when there is a middle one.
                listOfNotNull(columns.first(), columns[columns.lastIndex / 2].takeIf { columns.size % 2 == 1 }, columns.last()).forEach {
                    Text(it.year.toString(), style = NookType.meta.scaled(scale).copy(fontFeatureSettings = "tnum"), color = colors.textSecondary, maxLines = 1, softWrap = false)
                }
            }
        }
        Column(Modifier.padding(top = NookSpacing.m).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(year, style = NookType.sectionTitle.scaled(scale), color = colors.textPrimary)
            Text(count, style = NookType.barTitle.scaled(scale), color = colors.textPrimary)
            // An empty year keeps the line, so the card does not jump under the finger.
            Text(podcasts, style = NookType.meta.scaled(scale), color = colors.textSecondary, minLines = 2, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        receiver.oldShare?.let {
            HorizontalDivider(Modifier.padding(vertical = NookSpacing.m), color = colors.cardOutline)
            Text(stringResource(it.phrase, receiver.currentYear), style = NookType.meta.scaled(scale), color = colors.textSecondary)
        }
        onOpenSky?.let {
            NookButton(stringResource(R.string.receiver_sky), it, Modifier.padding(top = NookSpacing.m), variant = NookButtonVariant.Outline, scale = scale)
        }
    }
}

@Composable
private fun ReceiverBars(receiver: Receiver, chosen: Int, scale: Float, onChoose: (Int) -> Unit) {
    val colors = LocalNookastColors.current
    val haptics = rememberNookHaptics()
    val columns = receiver.columns
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    val peak = columns.maxOf { it.episodes }.coerceAtLeast(1).toFloat()
    val choose by rememberUpdatedState { index: Int ->
        if (index != chosen) {
            haptics.tick()
            onChoose(index)
        }
    }
    // The bars rise once per visit.
    val rise = remember { Animatable(0f) }
    val still = rememberReducedMotion()
    LaunchedEffect(Unit) { if (still) rise.snapTo(1f) else rise.animateTo(1f, NookMotion.emphasized()) }
    fun at(x: Float, width: Int): Int {
        val index = (x / width * columns.size).toInt().coerceIn(0, columns.lastIndex)
        return if (mirrored) columns.lastIndex - index else index
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(RECEIVER_BARS * scale)
            .pointerInput(columns.size, mirrored) { detectTapGestures { choose(at(it.x, size.width)) } }
            .pointerInput(columns.size, mirrored) {
                detectHorizontalDragGestures(onDragStart = { choose(at(it.x, size.width)) }) { change, _ -> choose(at(change.position.x, size.width)) }
            },
    ) {
        val slot = size.width / columns.size
        // Many years: the gaps give way first.
        val bar = (slot - RECEIVER_GAP.toPx()).coerceAtLeast(slot * 0.6f).coerceAtMost(RECEIVER_BAR_MAX.toPx())
        val round = CornerRadius(minOf(bar / 2f, RECEIVER_ROUND.toPx()))
        columns.forEachIndexed { index, column ->
            if (column.episodes == 0 && index != chosen) return@forEachIndexed
            val full = (size.height * column.episodes / peak).coerceAtLeast(RECEIVER_DASH.toPx())
            val height = full * rise.value
            val place = if (mirrored) columns.lastIndex - index else index
            drawRoundRect(
                color = if (index == chosen) colors.accent else colors.accent.copy(alpha = RECEIVER_QUIET),
                topLeft = Offset(slot * place + (slot - bar) / 2, size.height - height),
                size = Size(bar, height),
                cornerRadius = round,
            )
        }
    }
}

private val OldShare.phrase: Int
    get() = when (this) {
        OldShare.ALMOST_ALL -> R.string.receiver_almost_all
        OldShare.MOST -> R.string.receiver_most
        OldShare.TWO_THIRDS -> R.string.receiver_two_thirds
        OldShare.OVER_HALF -> R.string.receiver_over_half
        OldShare.HALF -> R.string.receiver_half
        OldShare.ALMOST_HALF -> R.string.receiver_almost_half
        OldShare.THIRD -> R.string.receiver_third
        OldShare.QUARTER -> R.string.receiver_quarter
    }

private val RECEIVER_BARS = 120.dp
private val RECEIVER_GAP = 4.dp
private val RECEIVER_BAR_MAX = 28.dp
private val RECEIVER_ROUND = 4.dp
private val RECEIVER_DASH = 3.dp
private const val RECEIVER_QUIET = 0.45f
