package ru.e1173.nookast.ui

import android.text.format.DateFormat
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import ru.e1173.nookast.R
import ru.e1173.nookast.data.stats.DayFind
import ru.e1173.nookast.data.stats.HomeStats
import ru.e1173.nookast.data.stats.ProgrammeDay
import ru.e1173.nookast.data.stats.findOfDay
import ru.e1173.nookast.data.stats.programme
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookMiniPlayButton
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.focusRing

/** Between the texts of two days, whatever stands in them. Two podcasts of a day in one line each still get 48 dp of touch apiece. */
private val DAY_GAP = 42.dp

/** Between two podcasts of one day. */
private val PAIR_GAP = 16.dp

/**
 * «Programme» (BL-119): a row per weekday with the podcast it usually belongs to. Today's row stands
 * out and is the only one with Play; the others open their podcast. The find of the day closes the card.
 */
@Composable
internal fun HomeProgramme(
    stats: HomeStats,
    today: LocalDate,
    offer: TodayOffer?,
    large: Boolean,
    currentEpisodeId: Int?,
    isPlaying: Boolean,
    podcastIdOf: (String) -> Int?,
    onOpenPodcast: (Int) -> Unit,
    actions: EpisodeListActions,
) {
    val days = remember(stats) { stats.programme() }
    if (days.isEmpty()) return
    val scale = homeStatsScale(large)
    val locale = LocalConfiguration.current.locales[0]
    val labelWidth = weekdayWidth(locale, scale)
    HomeStatsSection(
        title = stringResource(R.string.programme_title),
        subtitle = stringResource(R.string.programme_subtitle),
        large = large,
        snow = 7,
        // The rows keep the other half of the card's margin inside, where today's tint needs it, and the whole of it above and below.
        padding = PaddingValues(horizontal = NookSpacing.s),
    ) {
        days.forEach { day ->
            val isToday = day.day == today.dayOfWeek
            val row = ProgrammeRowStyle(day.day, isToday, labelWidth, scale, locale)
            Box {
                if (isToday) {
                    Box(Modifier.matchParentSize().padding(vertical = NookSpacing.s).background(LocalNookastColors.current.tintContainer, NookShapes.m))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (day.main == null) FreeDay(day, row, offer, onOpenPodcast) else PodcastDay(day, row, offer, podcastIdOf, onOpenPodcast)
                    }
                    if (isToday && offer != null) ProgrammePlay(offer, scale, currentEpisodeId, isPlaying, actions)
                }
            }
        }
        val find = remember(stats, today, podcastIdOf) { stats.findOfDay(today) { podcastIdOf(it) != null } }
        if (find != null) {
            HorizontalDivider(Modifier.padding(start = NookSpacing.s, end = NookSpacing.s, bottom = NookSpacing.m), color = LocalNookastColors.current.cardOutline)
            FindOfDay(find, today, scale, locale)
        }
    }
}

private data class ProgrammeRowStyle(val day: DayOfWeek, val today: Boolean, val labelWidth: Dp, val scale: Float, val locale: Locale)

@Composable
private fun PodcastDay(
    day: ProgrammeDay,
    style: ProgrammeRowStyle,
    offer: TodayOffer?,
    podcastIdOf: (String) -> Int?,
    onOpenPodcast: (Int) -> Unit,
) {
    val main = day.main ?: return
    fun open(name: String): (() -> Unit)? = podcastIdOf(name)?.let { id -> { onOpenPodcast(id) } }
    ProgrammeRow(style, if (day.second != null) RowPlace.FIRST_OF_TWO else RowPlace.ALONE, onClick = open(main.name)) {
        ProgrammeName(main.name, style.scale)
        when {
            day.explained -> ProgrammeNote(
                pluralStringResource(
                    R.plurals.programme_habit,
                    main.days,
                    day.mainDays,
                    main.days,
                    stringArrayResource(R.array.programme_on_weekday)[day.day.value - 1],
                ),
                style.scale,
            )
            // Play starts something: today's row says what.
            style.today && offer != null -> ProgrammeNote(cleanEpisodeTitle(offer.entry.episodeTitle.orEmpty()), style.scale, maxLines = 1)
        }
    }
    day.second?.let { second ->
        ProgrammeRow(style, RowPlace.SECOND_OF_TWO, onClick = open(second.name)) { ProgrammeName(second.name, style.scale) }
    }
}

@Composable
private fun FreeDay(
    day: ProgrammeDay,
    style: ProgrammeRowStyle,
    offer: TodayOffer?,
    onOpenPodcast: (Int) -> Unit,
) {
    val trial = offer?.takeIf { style.today }
    ProgrammeRow(style, RowPlace.ALONE, onClick = trial?.let { { onOpenPodcast(it.podcast.podcastId) } }) {
        if (style.today) {
            ProgrammeName(stringResource(if (day.quiet) R.string.programme_quiet_today else R.string.programme_free_today), style.scale)
            if (trial != null) ProgrammeNote(if (trial.started) trial.podcast.name else stringResource(R.string.programme_trial, trial.podcast.name), style.scale)
        } else {
            ProgrammeNote(stringResource(if (day.quiet) R.string.programme_quiet else R.string.programme_free), style.scale)
        }
    }
}

private enum class RowPlace(val align: Alignment.Vertical) { ALONE(Alignment.CenterVertically), FIRST_OF_TWO(Alignment.Bottom), SECOND_OF_TWO(Alignment.Top) }

/** A row reaches to the middle of the gap on either side, so the touch areas meet and the texts stand evenly. */
@Composable
private fun ProgrammeRow(
    style: ProgrammeRowStyle,
    place: RowPlace,
    onClick: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalNookastColors.current
    val spokenDay = style.day.getDisplayName(TextStyle.FULL_STANDALONE, style.locale)
        .let { if (style.today) "${stringResource(R.string.date_today)}, $it" else it }
    val above = if (place == RowPlace.SECOND_OF_TWO) PAIR_GAP / 2 else DAY_GAP / 2
    val below = if (place == RowPlace.FIRST_OF_TWO) PAIR_GAP / 2 else DAY_GAP / 2
    // The press and the focus show inside today's tint, which is lower than the touch area.
    val aboveTint = if (place == RowPlace.SECOND_OF_TWO) 0.dp else NookSpacing.s
    val belowTint = if (place == RowPlace.FIRST_OF_TWO) 0.dp else NookSpacing.s
    val touches = remember { MutableInteractionSource() }
    Row(
        Modifier
            .then(
                if (onClick != null) {
                    Modifier.clickable(touches, indication = null, role = Role.Button, onClick = onClick)
                } else {
                    Modifier.semantics(mergeDescendants = true) {}
                },
            )
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(top = aboveTint, bottom = belowTint)
            .focusRing(touches, NookShapes.m)
            .clip(NookShapes.m)
            .indication(touches, LocalIndication.current)
            .wrapContentHeight(place.align)
            .padding(start = NookSpacing.s, end = NookSpacing.s, top = above - aboveTint, bottom = below - belowTint),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NookSpacing.m),
    ) {
        Text(
            if (place == RowPlace.SECOND_OF_TWO) "" else style.day.shortName(style.locale),
            Modifier.width(style.labelWidth).semantics { contentDescription = spokenDay },
            style = (if (style.today) NookType.label else NookType.meta).scaled(style.scale),
            color = if (style.today) colors.accentText else colors.textSecondary,
            maxLines = 1,
            softWrap = false,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@Composable
private fun ProgrammeName(name: String, scale: Float) = Text(
    name,
    style = NookType.rowTitle.scaled(scale),
    color = LocalNookastColors.current.textPrimary,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
)

@Composable
private fun ProgrammeNote(text: String, scale: Float, maxLines: Int = 3) = Text(
    text,
    style = NookType.meta.scaled(scale),
    color = LocalNookastColors.current.textSecondary,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

@Composable
private fun ProgrammePlay(offer: TodayOffer, scale: Float, currentEpisodeId: Int?, isPlaying: Boolean, actions: EpisodeListActions) {
    val current = offer.entry.episodeId == currentEpisodeId
    val playing = current && isPlaying
    NookMiniPlayButton(
        playing = playing,
        contentDescription = stringResource(
            R.string.programme_play,
            stringResource(if (playing) R.string.pause else R.string.play),
            cleanEpisodeTitle(offer.entry.episodeTitle.orEmpty()),
        ),
        onClick = { if (current) actions.onTogglePlayback() else actions.onPlay(listOf(offer.entry), 0) },
        size = 38.dp * scale,
        filled = current,
        modifier = Modifier.padding(end = NookSpacing.xs),
    )
}

@Composable
private fun FindOfDay(find: DayFind, today: LocalDate, scale: Float, locale: Locale) {
    val colors = LocalNookastColors.current
    val (phrase, note) = findTexts(find, today, locale)
    Column(
        Modifier.fillMaxWidth().padding(start = NookSpacing.s, end = NookSpacing.s, bottom = NookSpacing.l).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(stringResource(R.string.find_title), style = NookType.meta.scaled(scale), color = colors.textSecondary)
        Text(phrase, style = NookType.barTitle.scaled(scale), color = colors.textPrimary)
        if (note != null) Text(note, style = NookType.meta.scaled(scale), color = colors.textSecondary)
    }
}

@Composable
private fun findTexts(find: DayFind, today: LocalDate, locale: Locale): Pair<String, String?> = when (find) {
    is DayFind.EnoughUntil -> stringResource(R.string.find_enough, find.year) to stringResource(R.string.find_enough_note)
    is DayFind.LongUnheard -> stringResource(R.string.find_unheard, find.podcast) to
        stringResource(R.string.find_unheard_note, find.lastDay.spelled(today, locale))
    is DayFind.NeverOpened -> pluralStringResource(R.plurals.find_never_opened, find.podcasts, find.podcasts) to null
    is DayFind.Fresh -> stringResource(R.string.find_fresh, find.podcast) to stringResource(R.string.find_fresh_note)
    is DayFind.Waited -> pluralStringResource(R.plurals.find_waited, find.wait.years, find.wait.years) to
        stringResource(R.string.find_waited_note, cleanEpisodeTitle(find.wait.title), find.wait.podcast)
    is DayFind.Busiest -> stringResource(R.string.find_busiest, find.day.date.spelled(today, locale)) to
        pluralStringResource(R.plurals.find_busiest_note, find.day.podcasts, find.day.podcasts)
}

/** «14 August», with the year when it is not this one. */
private fun LocalDate.spelled(today: LocalDate, locale: Locale): String =
    format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (year == today.year) "dMMMM" else "dMMMMy"), locale))

private fun DayOfWeek.shortName(locale: Locale): String =
    getDisplayName(TextStyle.SHORT_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) }

/** The widest weekday at the current font scale: the names of the podcasts start in one line. */
@Composable
private fun weekdayWidth(locale: Locale, scale: Float): Dp {
    val measurer = rememberTextMeasurer()
    val style = NookType.label.scaled(scale)
    val density = LocalDensity.current
    return remember(measurer, locale, style, density) {
        with(density) { DayOfWeek.entries.maxOf { measurer.measure(it.shortName(locale), style, maxLines = 1).size.width }.toDp() + 1.dp }
    }
}
