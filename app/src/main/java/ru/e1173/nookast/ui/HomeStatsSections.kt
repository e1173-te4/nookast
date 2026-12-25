package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import ru.e1173.nookast.data.remote.DashboardAnalytics
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NookSectionTitle
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookSkeletonBlock
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.NookType.scaled
import ru.e1173.nookast.designsystem.nookCard
import ru.e1173.nookast.designsystem.snowDusted

/** Home's statistics (BL-119): «Programme» with the find of the day, «Time receiver», «Total airtime». */
@Composable
internal fun HomeStatsSections(
    state: HomeStatsUiState,
    week: DashboardAnalytics?,
    /** Chooses the comparison of this visit. */
    comparisonSeed: Int,
    large: Boolean,
    /** False where the total has a place of its own: the other column of a wide screen. */
    withAirtime: Boolean,
    currentEpisodeId: Int?,
    isPlaying: Boolean,
    podcastIdOf: (String) -> Int?,
    onOpenPodcast: (Int) -> Unit,
    actions: EpisodeListActions,
) {
    // Only the first pass of an account has nothing to show: the place is kept, so the lists below jump less.
    if (state.loading) NookSkeletonBlock(HOME_STATS_WAITING)
    val stats = state.stats ?: return
    HomeProgramme(stats, state.today, state.offer, large, currentEpisodeId, isPlaying, podcastIdOf, onOpenPodcast, actions)
    HomeReceiver(stats, state.today, large)
    if (withAirtime) HomeAirtime(stats, week, comparisonSeed, large)
}

/** A section of the statistics: its title, a quiet line under it and a card as tall as its content. */
@Composable
internal fun HomeStatsSection(
    title: String,
    subtitle: String?,
    large: Boolean,
    snow: Int,
    padding: PaddingValues = PaddingValues(NookSpacing.l),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalNookastColors.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.padding(horizontal = NookSpacing.xs), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            NookSectionTitle(title, maxLines = 2)
            if (subtitle != null) Text(subtitle, style = NookType.meta.scaled(homeStatsScale(large)), color = colors.textSecondary)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .snowDusted(NookShapes.lRadius, seed = snow)
                .nookCard(radius = NookShapes.lRadius)
                .padding(padding),
            content = content,
        )
    }
}

internal fun homeStatsScale(large: Boolean): Float = if (large) HOME_STATS_CAR_SCALE else 1f

/** Today's date, which turns while Home stays open. */
@Composable
internal fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleResumeEffect(Unit) {
        today = LocalDate.now()
        onPauseOrDispose { }
    }
    LaunchedEffect(today) {
        while (true) {
            delay(Duration.between(LocalDateTime.now(), LocalDate.now().plusDays(1).atStartOfDay()).toMillis() + 1_000)
            today = LocalDate.now()
        }
    }
    return today
}

private const val HOME_STATS_CAR_SCALE = 1.2f
private val HOME_STATS_WAITING = 320.dp
