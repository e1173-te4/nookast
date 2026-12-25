package ru.e1173.nookast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import ru.e1173.nookast.R
import ru.e1173.nookast.data.remote.DashboardAnalytics
import ru.e1173.nookast.data.stats.Airtime
import ru.e1173.nookast.data.stats.HomeStats
import ru.e1173.nookast.data.stats.airtime
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled

/** «Total airtime» (BL-119): the account's whole listening, what of it was imported, the week, a comparison. */
@Composable
internal fun HomeAirtime(stats: HomeStats, week: DashboardAnalytics?, comparisonSeed: Int, large: Boolean) {
    val airtime = remember(stats) { stats.airtime() } ?: return
    val scale = homeStatsScale(large)
    val colors = LocalNookastColors.current
    val locale = LocalConfiguration.current.locales[0]
    val quiet = NookType.meta.scaled(scale)
    HomeStatsSection(title = stringResource(R.string.airtime_title), subtitle = null, large = large, snow = 13) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(
                pluralStringResource(R.plurals.airtime_hours, airtime.hours.forPlural(), airtime.hours.figures(locale)),
                style = NookType.display.scaled(scale),
                color = colors.textPrimary,
            )
            nonstop(airtime.hours)?.let { Text(it, style = quiet, color = colors.textSecondary) }
        }
        airtime.own?.let { AirtimeShares(airtime, it, scale, locale) }
        val weekSeconds = week?.let { if (it.recentDays.isEmpty()) it.weeklyListenSeconds else it.recentDays.sumOf { day -> day.listenSeconds } } ?: 0L
        if (weekSeconds > 0) {
            Text(stringResource(R.string.airtime_week, listeningTime(weekSeconds)), Modifier.padding(top = NookSpacing.m), style = quiet, color = colors.textSecondary)
        }
        airComparison(airtime.hours, comparisonSeed)?.let { comparison ->
            val count = comparison.count(airtime.hours)
            HorizontalDivider(Modifier.padding(vertical = NookSpacing.m), color = colors.cardOutline)
            Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.airtime_meanwhile), style = quiet, color = colors.textSecondary)
                Text(pluralStringResource(comparison.phrase, count.forPlural(), count.figures(locale)), style = NookType.barTitle.scaled(scale), color = colors.textPrimary)
            }
        }
    }
}

/** What was brought from another app and what was listened to in PinePods, as one bar in two parts. */
@Composable
private fun AirtimeShares(airtime: Airtime, own: Long, scale: Float, locale: Locale) {
    val colors = LocalNookastColors.current
    val share = (own.toFloat() / airtime.hours).coerceIn(AIRTIME_MIN_SHARE, 1f - AIRTIME_MIN_SHARE)
    Row(Modifier.fillMaxWidth().padding(top = NookSpacing.l, bottom = NookSpacing.s), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(Modifier.weight(1f - share).height(AIRTIME_BAR).background(colors.accent.copy(alpha = AIRTIME_QUIET), NookShapes.full))
        Box(Modifier.weight(share).height(AIRTIME_BAR).background(colors.accent, NookShapes.full))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(NookSpacing.m)) {
        AirtimeShare(airtime.imported, stringResource(R.string.airtime_imported), colors.textPrimary, TextAlign.Start, scale, locale, Modifier.weight(1f))
        AirtimeShare(
            own,
            airtime.since?.let { stringResource(R.string.airtime_own_since, it.month(locale)) } ?: stringResource(R.string.airtime_own),
            colors.accentText,
            TextAlign.End,
            scale,
            locale,
            Modifier.weight(1f),
        )
    }
}

@Composable
private fun AirtimeShare(hours: Long, words: String, color: Color, align: TextAlign, scale: Float, locale: Locale, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = if (align == TextAlign.End) Alignment.End else Alignment.Start) {
        Text(stringResource(R.string.airtime_hours_short, hours.figures(locale)), style = NookType.barTitle.scaled(scale), color = color, textAlign = align)
        Text(words, style = NookType.meta.scaled(scale), color = LocalNookastColors.current.textSecondary, textAlign = align)
    }
}

/** «That is 66 days and 15 hours nonstop»; nothing under a day, where the hours say it already. */
@Composable
private fun nonstop(hours: Long): String? {
    val days = hours / 24
    if (days == 0L) return null
    val rest = (hours % 24).toInt()
    val dayWords = pluralStringResource(R.plurals.airtime_days, days.forPlural(), days.figures(LocalConfiguration.current.locales[0]))
    return if (rest == 0) stringResource(R.string.airtime_nonstop, dayWords)
    else stringResource(R.string.airtime_nonstop_hours, dayWords, pluralStringResource(R.plurals.airtime_hours, rest, rest.toString()))
}

/** «2 h 48 min». */
@Composable
internal fun listeningTime(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val hours = safe / 3_600L
    val minutes = safe % 3_600L / 60L
    return when {
        hours > 0L -> stringResource(R.string.dashboard_hours_minutes, hours, minutes)
        // Under a minute is still listening: «0 min» would deny it.
        safe > 0L && minutes == 0L -> stringResource(R.string.dashboard_minutes, 1L)
        else -> stringResource(R.string.dashboard_minutes, minutes)
    }
}

/** «since October 2025»: the month in the case the phrase needs. */
private fun LocalDate.month(locale: Locale): String = format(DateTimeFormatter.ofPattern("MMMM y", locale))

/** 1599, but 23 000: four figures read whole. */
internal fun Long.figures(locale: Locale): String =
    if (this < 10_000) toString() else NumberFormat.getIntegerInstance(locale).format(this)

/** The plural form hangs on the last figures alone, so a count over Int keeps it. */
internal fun Long.forPlural(): Int = if (this <= Int.MAX_VALUE) toInt() else (this % 1_000_000 + 1_000_000).toInt()

private val AIRTIME_BAR = 8.dp
private const val AIRTIME_MIN_SHARE = 0.03f
private const val AIRTIME_QUIET = 0.45f
