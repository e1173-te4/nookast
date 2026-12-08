package ru.e1173.nookast.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * R-06: one episode with its own cover (distinct from its podcast's) must look the same in the
 * podcast's episode list, the queue before and after sync, the mini-player, Now Playing and the
 * card. Each screen decodes at its own size; the memory cache is keyed by URL and size.
 */
class ArtworkFallbacksTest {
    private var now = 0L
    private val fallbacks = ArtworkFallbacks(clock = { now }, retryAfterMs = 600_000L)

    /** Decoded covers in memory, "url@px" like ArtworkImages.memoryKey. */
    private val memory = mutableMapOf<String, String>()

    /** Covers the disk cache or the network can give; offline drops the network ones. */
    private val reachable = mutableSetOf(EPISODE, PODCAST)

    private fun peek(sources: List<String>, px: Int) = fallbacks.peek(sources) { memory["$it@$px"] }

    private suspend fun load(sources: List<String>, px: Int) = fallbacks.load(sources) { url ->
        url.takeIf { it in reachable }?.also { memory["$it@$px"] = it }
    }

    /** What a screen ends up showing: the memory hit at once, else the load. */
    private suspend fun shown(sources: List<String>, px: Int) = peek(sources, px) ?: load(sources, px)

    private val episodeSources = listOf(EPISODE, PODCAST)

    @Test
    fun warmPodcastCoverAtRowSizeDoesNotHideTheEpisodeCover() = runBlocking {
        // The podcast list (and sibling episodes that reuse the podcast cover) decoded it at row size.
        memory["$PODCAST@$ROW"] = PODCAST

        // List row: before R-06 the memory peek returned the podcast cover here and never loaded more.
        assertNull(peek(episodeSources, ROW))
        assertEquals(EPISODE, shown(episodeSources, ROW))

        // Queue right after adding (the list entry's URL), then after sync (the server returns the
        // same URL for the list and the queue), mini-player, Now Playing and card: all the episode's.
        listOf(QUEUE_ROW, QUEUE_ROW, MINI_PLAYER, NOW_PLAYING, CARD).forEach { px ->
            assertEquals("px $px", EPISODE, shown(episodeSources, px))
        }
        // Back to the list: still the episode's own cover, now straight from memory.
        assertEquals(EPISODE, peek(episodeSources, ROW))
    }

    @Test
    fun blankEpisodeUrlShowsThePodcastCoverEverywhere() = runBlocking {
        val sources = listOf(PODCAST) // the blank own URL is filtered out by the caller
        listOf(ROW, QUEUE_ROW, MINI_PLAYER, NOW_PLAYING, CARD).forEach { px ->
            assertEquals("px $px", PODCAST, shown(sources, px))
        }
    }

    @Test
    fun offlineWithTheEpisodeCoverOnDiskStillShowsIt() = runBlocking {
        reachable.clear()
        reachable += EPISODE // in the disk cache from an earlier visit
        memory["$PODCAST@$ROW"] = PODCAST

        assertEquals(EPISODE, shown(episodeSources, ROW))
        assertEquals(EPISODE, shown(episodeSources, CARD))
    }

    @Test
    fun deadEpisodeCoverFallsBackAndTheFallbackThenShowsAtOnce() = runBlocking {
        reachable -= EPISODE // dead URL, or offline with a cold cache
        memory["$PODCAST@$ROW"] = PODCAST

        assertNull(peek(episodeSources, ROW)) // first sight: no proof yet that the own cover is dead
        assertEquals(PODCAST, load(episodeSources, ROW))
        // Every other screen now shows the podcast cover without a placeholder flash.
        assertEquals(PODCAST, peek(episodeSources, ROW))
        assertEquals(PODCAST, shown(episodeSources, CARD))

        // After the retry window the own cover is tried again and wins once it loads.
        now += 600_000L
        reachable += EPISODE
        assertNull(peek(episodeSources, ROW))
        assertEquals(EPISODE, load(episodeSources, ROW))
        assertEquals(EPISODE, peek(episodeSources, ROW))
    }

    @Test
    fun chapterImageHoldsTheEpisodeCoverWhileItLoads() = runBlocking {
        // ChapterCover: the chapter image first, the episode cover (on screen already) second.
        val chapterSources = listOf(CHAPTER, EPISODE)
        memory["$EPISODE@$NOW_PLAYING"] = EPISODE
        reachable += CHAPTER

        assertNull(peek(chapterSources, NOW_PLAYING)) // not final: the chapter image must load
        assertEquals(EPISODE, fallbacks.interim(chapterSources) { memory["$it@$NOW_PLAYING"] })
        assertEquals(CHAPTER, load(chapterSources, NOW_PLAYING))
    }

    @Test
    fun bothCoversUnavailableLeavesThePlaceholder() = runBlocking {
        reachable.clear()
        assertNull(shown(episodeSources, ROW))
        assertNull(shown(emptyList(), ROW))
    }

    @Test
    fun aFailingLoadFallsThroughButCancellationIsNotSwallowed() = runBlocking {
        val loaded = fallbacks.load(episodeSources) { url ->
            if (url == EPISODE) throw IllegalStateException("decode failed") else url
        }
        assertEquals(PODCAST, loaded)

        try {
            fallbacks.load(episodeSources) { throw CancellationException("left the screen") }
            fail("cancellation must propagate")
        } catch (_: CancellationException) {
        }
    }

    private companion object {
        const val EPISODE = "https://cdn.example/episode-42-own.jpg"
        const val PODCAST = "https://cdn.example/podcast-7.jpg"
        const val CHAPTER = "https://cdn.example/episode-42-chapter-3.jpg"
        const val ROW = 147
        const val QUEUE_ROW = 126
        const val MINI_PLAYER = 132
        const val NOW_PLAYING = 900
        const val CARD = 420
    }
}
