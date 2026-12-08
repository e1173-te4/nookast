package ru.e1173.nookast.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Where each open podcast page was in its episode list, by episode id (audit DP-4.3, 8.12.2026).
 *
 * A wide window shows the page as the Podcasts split pane, a narrow one as its own route, and each
 * keeps its own list state: after a fold changed width the narrow page started at the top and the
 * wide one went back to where it had been before. The page records the first episode on screen
 * here and a newly composed page scrolls back to it, so the same episode stays in view even though
 * its pixel position changes. Only podcasts still on a back stack keep their anchor ([retain]),
 * so a podcast opened again from the library starts at the top as before.
 */
internal class PodcastScrollAnchors {
    /** The first row on screen: an episode by id, or a row above the episodes by its index. */
    data class Anchor(val episodeId: Int?, val index: Int, val offset: Int)

    private val anchors = mutableMapOf<Int, Anchor>()
    private var open: Set<Int>? = null

    operator fun get(podcastId: Int): Anchor? = anchors[podcastId]

    /** Ignored for a podcast no longer open: its page may still be fading out after a pop. */
    fun record(podcastId: Int, anchor: Anchor) {
        if (open?.contains(podcastId) != false) anchors[podcastId] = anchor
    }

    /** The podcasts open in any tab: the others lose their anchor and record nothing. */
    fun retain(openPodcastIds: Set<Int>) {
        open = openPodcastIds
        anchors.keys.retainAll(openPodcastIds)
    }

    companion object {
        /**
         * A width change recreates the activity (the manifest handles no configuration changes),
         * so the anchors are saved with it: per podcast its id, whether an episode is the anchor,
         * the episode id, index and offset. RSS-only episodes have negative ids (ADR-0012), so no
         * id value can stand for "none".
         */
        val Saver: androidx.compose.runtime.saveable.Saver<PodcastScrollAnchors, List<Int>> =
            androidx.compose.runtime.saveable.Saver(
                save = { store ->
                    store.anchors.flatMap { (podcastId, a) ->
                        listOf(podcastId, if (a.episodeId != null) 1 else 0, a.episodeId ?: 0, a.index, a.offset)
                    }
                },
                restore = { values ->
                    PodcastScrollAnchors().apply {
                        values.chunked(5).filter { it.size == 5 }.forEach { (podcastId, hasEpisode, episodeId, index, offset) ->
                            anchors[podcastId] = Anchor(episodeId.takeIf { hasEpisode == 1 }, index, offset)
                        }
                    }
                },
            )

        /**
         * The first row on screen and how far it is scrolled. Episode rows are the ones keyed by
         * an Int id; the rows above them (hero, notices) are the same in both layouts, so they
         * are kept by index.
         */
        fun firstOnScreen(state: LazyListState): Anchor {
            val index = state.firstVisibleItemIndex
            val key = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
            return Anchor(key as? Int, index, state.firstVisibleItemScrollOffset)
        }

        /**
         * The list index of [episodeId], found from an episode row on screen and the order of
         * [episodeIds], or null when no episode row is on screen or the episode is gone.
         */
        fun indexOf(state: LazyListState, episodeIds: List<Int>, episodeId: Int): Int? {
            val target = episodeIds.indexOf(episodeId).takeIf { it >= 0 } ?: return null
            val seen = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key is Int } ?: return null
            val seenPosition = episodeIds.indexOf(seen.key as Int).takeIf { it >= 0 } ?: return null
            return seen.index + (target - seenPosition)
        }
    }
}

internal val LocalPodcastScrollAnchors = staticCompositionLocalOf { PodcastScrollAnchors() }
