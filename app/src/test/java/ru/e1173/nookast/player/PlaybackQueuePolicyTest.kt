package ru.e1173.nookast.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Queue scenarios from Q-31 (docs/plan/DECISIONS.md): the queue plays top to bottom, "next" is
 * the episode right below the playing one, and after the bottom the top plays while any remain.
 */
class PlaybackQueuePolicyTest {
    @Test
    fun followsServerOrderWhenCurrentEpisodeIsStillQueued() {
        assertEquals(
            listOf(30, 20, 10),
            desiredPlaybackOrder(currentEpisodeId = 20, queueEpisodeIds = listOf(30, 20, 10), playlistEpisodeIds = listOf(20)),
        )
    }

    @Test
    fun episodeLeavingTheQueueKeepsItsPlaceSoTheOneBelowStaysNext() {
        // Played from the middle, then finished early, removed here or on another device.
        val order = desiredPlaybackOrder(
            currentEpisodeId = 20,
            queueEpisodeIds = listOf(30, 10),
            playlistEpisodeIds = listOf(30, 20, 10),
        )
        assertEquals(listOf(30, 20, 10), order)
        assertEquals(10, nextEpisodeId(20, order))
    }

    @Test
    fun episodeLeavingTheQueueFollowsTheNearestSurvivorAbove() {
        // 40 directly above the playing episode was removed as well: 30 is the anchor.
        assertEquals(
            listOf(30, 20, 10, 50),
            desiredPlaybackOrder(
                currentEpisodeId = 20,
                queueEpisodeIds = listOf(30, 10, 50),
                playlistEpisodeIds = listOf(30, 40, 20, 10, 50),
            ),
        )
    }

    @Test
    fun topEpisodeLeavingTheQueueStaysOnTop() {
        assertEquals(
            listOf(20, 30, 10),
            desiredPlaybackOrder(currentEpisodeId = 20, queueEpisodeIds = listOf(30, 10), playlistEpisodeIds = listOf(20, 30, 10)),
        )
    }

    @Test
    fun episodeStartedOutsideTheQueueIsFollowedByTheTopOfTheQueue() {
        val order = desiredPlaybackOrder(
            currentEpisodeId = 99,
            queueEpisodeIds = listOf(30, 20, 10),
            playlistEpisodeIds = listOf(99),
        )
        assertEquals(listOf(99, 30, 20, 10), order)
        assertEquals(30, nextEpisodeId(99, order))
    }

    @Test
    fun draggingThePlayingEpisodeMakesTheEpisodeNowBelowItNext() {
        val order = desiredPlaybackOrder(
            currentEpisodeId = 20,
            queueEpisodeIds = listOf(30, 10, 20, 40),
            playlistEpisodeIds = listOf(30, 20, 10, 40),
        )
        assertEquals(listOf(30, 10, 20, 40), order)
        assertEquals(40, nextEpisodeId(20, order))
    }

    @Test
    fun draggingOtherEpisodesBelowThePlayingOneChangesNext() {
        val order = desiredPlaybackOrder(
            currentEpisodeId = 20,
            queueEpisodeIds = listOf(30, 20, 40, 10),
            playlistEpisodeIds = listOf(30, 20, 10, 40),
        )
        assertEquals(40, nextEpisodeId(20, order))
    }

    @Test
    fun removingTheNextEpisodeMakesTheOneBelowItNext() {
        val order = desiredPlaybackOrder(
            currentEpisodeId = 20,
            queueEpisodeIds = listOf(30, 20, 40),
            playlistEpisodeIds = listOf(30, 20, 10, 40),
        )
        assertEquals(40, nextEpisodeId(20, order))
    }

    @Test
    fun afterTheBottomTheTopPlays() {
        assertEquals(30, nextEpisodeId(10, listOf(30, 20, 10)))
        assertEquals(Player.REPEAT_MODE_ALL, queueRepeatMode(listOf(30, 20, 10)))
    }

    @Test
    fun aLoneEpisodeEndsThePlayback() {
        assertNull(nextEpisodeId(20, listOf(20)))
        assertEquals(Player.REPEAT_MODE_OFF, queueRepeatMode(listOf(20)))
        assertEquals(Player.REPEAT_MODE_OFF, queueRepeatMode(emptyList()))
    }

    @Test
    fun emptyRemoteQueueStillAllowsCurrentEpisodeToFinish() {
        assertEquals(
            listOf(20),
            desiredPlaybackOrder(currentEpisodeId = 20, queueEpisodeIds = emptyList(), playlistEpisodeIds = listOf(30, 20, 10)),
        )
    }

    @Test
    fun normalizesDuplicateOrInvalidServerItems() {
        assertEquals(
            listOf(20, 30, 10),
            desiredPlaybackOrder(
                currentEpisodeId = 20,
                queueEpisodeIds = listOf(30, 0, 30, -1, 10),
                playlistEpisodeIds = listOf(20),
            ),
        )
    }

    @Test
    fun markedPlayedFromTheMiddleOpensTheEpisodeBelowIt() {
        assertEquals(10, episodeAfterMarkedPlayed(20, listOf(30, 20, 10), listOf(30, 20, 10)))
        // Already removed from the queue by the time the screen asks.
        assertEquals(10, episodeAfterMarkedPlayed(20, listOf(30, 10), listOf(30, 20, 10)))
        // At the bottom: the top.
        assertEquals(30, episodeAfterMarkedPlayed(10, listOf(30, 20, 10), listOf(30, 20, 10)))
        assertNull(episodeAfterMarkedPlayed(10, listOf(10), listOf(10)))
        assertNull(episodeAfterMarkedPlayed(10, emptyList(), listOf(10)))
    }

    @Test
    fun anEpisodeAlreadyPlayedIsSkippedWhenTheBottomWrapsToTheTop() {
        // The server keeps played episodes queued; X was finished on the web client.
        val queue = queueIdsForPlayback(currentEpisodeId = 30, queueEpisodeIds = listOf(99, 10, 30), completedEpisodeIds = setOf(99))
        assertEquals(listOf(10, 30), queue)
        val order = desiredPlaybackOrder(currentEpisodeId = 30, queueEpisodeIds = queue, playlistEpisodeIds = listOf(99, 10, 30))
        assertEquals(10, nextEpisodeId(30, order))
    }

    @Test
    fun thePlayingEpisodeStaysEvenWhenMarkedPlayedElsewhere() {
        assertEquals(
            listOf(10, 30),
            queueIdsForPlayback(currentEpisodeId = 30, queueEpisodeIds = listOf(10, 30), completedEpisodeIds = setOf(30)),
        )
    }

    @Test
    fun onlyPlayedEpisodesLeftEndThePlaybackAfterTheCurrentOne() {
        val queue = queueIdsForPlayback(currentEpisodeId = 30, queueEpisodeIds = listOf(99, 30), completedEpisodeIds = setOf(99))
        assertEquals(Player.REPEAT_MODE_OFF, queueRepeatMode(desiredPlaybackOrder(30, queue, listOf(99, 30))))
    }
}
