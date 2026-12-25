package ru.e1173.nookast.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.e1173.nookast.R
import ru.e1173.nookast.core.sync.HiddenEpisodes
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.nookDimmed

/**
 * «Not listening» for the lists and menus (BL-071, DEC-090). An episode in Up Next or in the player
 * is wanted now, so it stays in sight even with the mark another device left on it.
 */
internal class HiddenEpisodesUi(
    private val hidden: HiddenEpisodes = HiddenEpisodes(),
    private val queued: Set<Int> = emptySet(),
    private val saved: Set<Int> = emptySet(),
    private val current: Int? = null,
    private val hide: (Int) -> Unit = {},
    private val restore: (Int) -> Unit = {},
    private val hideAll: (List<Int>) -> Unit = {},
) {
    /** What the lists leave out. */
    val ids: Set<Int> = hidden.ids.filterTo(mutableSetOf()) { it !in queued && it != current }

    /** Whether the server knows labels (0.9.3 and later). */
    val available: Boolean get() = hidden.available

    private fun canHide(episodeId: Int) =
        hidden.available && episodeId > 0 && episodeId !in ids && episodeId != current && episodeId !in saved

    /** The menu item «Not going to listen», null where it has no place. */
    fun onHide(episodeId: Int): (() -> Unit)? = if (canHide(episodeId)) ({ hide(episodeId) }) else null

    /** The same for a selection: takes those it may, null when there are none. */
    fun onHideAll(episodeIds: Collection<Int>): (() -> Unit)? =
        episodeIds.filter(::canHide).takeIf { it.isNotEmpty() }?.let { ({ hideAll(it) }) }

    fun onRestore(episodeId: Int): (() -> Unit)? = if (episodeId in ids) ({ restore(episodeId) }) else null
}

internal val LocalHiddenEpisodes = compositionLocalOf { HiddenEpisodesUi() }

@Composable
internal fun rememberHiddenEpisodesUi(state: QueueUiState, currentEpisodeId: Int?, viewModel: QueueViewModel): HiddenEpisodesUi {
    val queued = remember(state.entries) { state.entries.mapTo(mutableSetOf()) { it.episodeId } }
    val saved = remember(state.dashboard, state.savedEpisodeOverrides) {
        val server = state.dashboard?.savedEpisodeIds.orEmpty()
        server.filterTo(mutableSetOf()) { state.savedEpisodeOverrides[it] != false } +
            state.savedEpisodeOverrides.filterValues { it }.keys
    }
    return remember(state.hiddenEpisodes, queued, saved, currentEpisodeId, viewModel) {
        HiddenEpisodesUi(state.hiddenEpisodes, queued, saved, currentEpisodeId, viewModel::hideEpisode, viewModel::unhideEpisode, viewModel::hideEpisodes)
    }
}

/** The episodes to play from a list: without the hidden ones it may show dimmed, except the one picked. */
internal fun <T> List<T>.playable(hidden: Set<Int>, picked: Int? = null, id: (T) -> Int): List<T> =
    if (hidden.isEmpty()) this else filter { id(it) == picked || id(it) !in hidden }

/** The first [count] ordinary episodes with the hidden ones between them: the Feed keeps its length. */
internal fun <T> List<T>.takeOrdinary(count: Int, hidden: Set<Int>, id: (T) -> Int): List<T> {
    var left = count
    val taken = mutableListOf<T>()
    for (item in this) {
        if (id(item) !in hidden && --left < 0) break
        taken += item
    }
    return taken
}

/** Whether this list shows its hidden episodes: a passing look, so it is not a setting. */
@Composable
internal fun rememberShowHidden(key: Any?) = rememberSaveable(key) { mutableStateOf(false) }

/**
 * The «⋯» of a list: switches for what it leaves out (user, 24.12.2026), then [more]. [hidePlayed] is null where
 * the list has its own button for it. Takes no room when there is nothing to show.
 */
@Composable
internal fun ListMoreMenu(
    hasHidden: Boolean,
    showHidden: Boolean,
    scale: Float,
    width: Dp = 48.dp,
    hidePlayed: Boolean? = null,
    onHidePlayed: (Boolean) -> Unit = {},
    more: List<EpisodeMenuItem> = emptyList(),
    onShowHidden: (Boolean) -> Unit,
) {
    if (!hasHidden && hidePlayed == null && more.isEmpty()) return
    EpisodeMoreButton(
        buildList {
            hidePlayed?.let { on ->
                add(EpisodeMenuItem(stringResource(R.string.podcast_hide_played), NookIcons.ListChecks, { onHidePlayed(!on) }, checked = on))
            }
            if (hasHidden) {
                add(EpisodeMenuItem(stringResource(R.string.hidden_episodes_hide), NookIcons.Shelf, { onShowHidden(!showHidden) }, checked = !showHidden))
            }
            addAll(more)
        },
        scale,
        label = stringResource(R.string.list_more_actions),
        width = width,
    )
}

/** The dimmed look of a hidden episode, said aloud by TalkBack as well. */
@Composable
internal fun hiddenLook(hidden: Boolean): Modifier {
    if (!hidden) return Modifier
    val state = stringResource(R.string.episode_hidden_state)
    return Modifier.nookDimmed().semantics { stateDescription = state }
}
