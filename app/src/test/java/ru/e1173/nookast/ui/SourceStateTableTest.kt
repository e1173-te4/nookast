package ru.e1173.nookast.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.graphics.Color
import ru.e1173.nookast.core.network.ServerHealth
import ru.e1173.nookast.designsystem.connection.LinkState
import ru.e1173.nookast.designsystem.connection.SceneColors
import ru.e1173.nookast.designsystem.connection.SceneEnv
import ru.e1173.nookast.player.ConnectionProbes
import ru.e1173.nookast.player.NodeProbe
import ru.e1173.nookast.player.PlaybackUiState
import ru.e1173.nookast.player.ProbeStatus
import ru.e1173.nookast.player.StreamReachability

/** The pill's state and the scheme for the moments the curators walked through (pill-schemes, cache-fallback). */
class SourceStateTableTest {
    private val ok = NodeProbe(status = ProbeStatus.OK, latencyMs = 40)
    private val fail = NodeProbe(status = ProbeStatus.FAIL)
    private val colors = Color.Gray.let { g -> SceneColors(g, g, g, g, g, g, g, g, g, g, g, g, g, dark = false) }
    private val playing = PlaybackUiState(currentEpisodeId = 1, isPlaying = true, bufferedAheadMs = 30_000, durationMs = 600_000)

    private fun state(s: PlaybackUiState, reach: StreamReachability = StreamReachability.AVAILABLE) = sourceState(s, reach)

    @Test
    fun hostThatPlaysIsDirect() {
        val s = playing.copy(sourceAnswered = true, probes = ConnectionProbes(internet = ok, server = ok, origin = ok))
        assertEquals(SourceState.OK, state(s))
        assertEquals(LinkState.OK, sceneModel(s, SourceState.OK, null).host)
    }

    @Test
    fun oneFailedProbeDoesNotBlockAHostThatPlays() {
        // (г): a probe timing out on a redirect chain while sound comes from the host.
        val s = playing.copy(sourceAnswered = true, probes = ConnectionProbes(internet = ok, server = ok, origin = fail))
        assertEquals(SourceState.OK, state(s, StreamReachability.UNAVAILABLE))
        val scene = sceneModel(s, SourceState.OK, null)
        assertEquals(LinkState.OK, scene.host)
        assertTrue(scene.flow > 0f)
    }

    @Test
    fun aPausedHostThatPlayedStaysDirectAfterAFailedProbe() {
        val s = playing.copy(isPlaying = false, sourceAnswered = true, probes = ConnectionProbes(internet = ok, server = ok, origin = fail))
        assertEquals(SourceState.OK, state(s, StreamReachability.UNAVAILABLE))
    }

    @Test
    fun aHostThatNeverAnsweredIsBlocked() {
        val s = playing.copy(isPlaying = true, bufferedAheadMs = 0, probes = ConnectionProbes(internet = ok, server = ok, origin = fail))
        assertEquals(SourceState.BLOCKED, state(s, StreamReachability.UNAVAILABLE))
    }

    @Test
    fun aDeletedFileOffersNoDownloadToTheServer() {
        fun offer(origin: NodeProbe) = playing.copy(isPlaying = false, bufferedAheadMs = 0, probes = ConnectionProbes(internet = ok, server = ok, origin = origin)).let { s ->
            assertEquals(SourceState.BLOCKED, state(s, StreamReachability.UNAVAILABLE))
            sceneModel(s, SourceState.BLOCKED, null).offer
        }
        val missing = NodeProbe().answered(ok = false, latencyMs = 40, missing = true)
        assertFalse(offer(missing))
        assertTrue(offer(fail))
        // The mark goes with the next answer.
        assertFalse(missing.answered(ok = true, latencyMs = 40).missing)
    }

    @Test
    fun aStalledHostIsBlockedEvenAfterItPlayed() {
        val s = playing.copy(sourceAnswered = true, originStalled = true, bufferedAheadMs = 0)
        assertEquals(SourceState.BLOCKED, state(s))
    }

    @Test
    fun aFullyCachedEpisodeOfAnUnreachableHostPlaysCalmly() {
        // Curator observation 3: the cache plays, the remembered host is not an error now.
        val s = playing.copy(streamFullyCached = true, probes = ConnectionProbes(internet = ok, server = ok, origin = fail))
        assertEquals(SourceState.CACHED, state(s, StreamReachability.UNAVAILABLE))
        // No probe runs for it, so the start's CHECKING never settles: it must not show.
        assertEquals(SourceState.CACHED, state(s.copy(probes = ConnectionProbes()), StreamReachability.CHECKING))
        // It plays without the network too (Q-30).
        assertEquals(SourceState.CACHED, state(s.copy(probes = ConnectionProbes(internet = fail))))
        val scene = sceneModel(s, SourceState.CACHED, null)
        assertTrue(scene.cached)
        assertEquals(LinkState.OK, scene.host)
        assertEquals(0f, scene.flow)
    }

    @Test
    fun aCachedEpisodeWithoutTheInternetKeepsItsSceneCalm() {
        // Curator round 2, remark 3: no dust over an episode that needs no network.
        val s = playing.copy(streamFullyCached = true, probes = ConnectionProbes(internet = fail, server = ok, origin = ok))
        val scene = sceneModel(s, SourceState.CACHED, null)
        assertEquals(LinkState.FAIL, scene.net)
        assertFalse(SceneEnv(scene, 0f, colors).offline)
        val off = sceneModel(playing.copy(probes = ConnectionProbes(internet = fail)), SourceState.OFFLINE, null)
        assertTrue(SceneEnv(off, 0f, colors).offline)
    }

    @Test
    fun onlyAPlayingRescueWithNothingBufferedWaitsForTheServer() {
        val s = playing.copy(isUsingPinePodsFallback = true, bufferedAheadMs = 0)
        assertTrue(serverFetching(s, SourceState.RESCUE))
        assertFalse(serverFetching(s.copy(isPlaying = false), SourceState.RESCUE))
        assertFalse(serverFetching(s, SourceState.SERVER_COPY))
    }

    @Test
    fun offlineWinsOverTheRescue() {
        // Curator observation 4: no network after the fallback failed.
        val s = playing.copy(isUsingPinePodsFallback = true, probes = ConnectionProbes(internet = fail, server = fail))
        assertEquals(SourceState.OFFLINE, state(s, StreamReachability.UNAVAILABLE))
    }

    @Test
    fun theRescueWaitsWhileTheServerFetches() {
        // (д): PinePods answers only once it has the whole file from the host.
        val waiting = playing.copy(isUsingPinePodsFallback = true, bufferedAheadMs = 0, probes = ConnectionProbes(internet = ok, server = ok))
        assertEquals(SourceState.RESCUE, state(waiting))
        val scene = sceneModel(waiting, SourceState.RESCUE, null)
        assertTrue(scene.serverFetching)
        assertEquals(0f, scene.flow)
        assertTrue(scene.fromServer)
        val flowing = sceneModel(waiting.copy(bufferedAheadMs = 20_000), SourceState.RESCUE, null)
        assertFalse(flowing.serverFetching)
        assertTrue(flowing.flow > 0f)
    }

    @Test
    fun aRescueFromMemoryShowsTheServerFromTheFirstFrame() {
        val s = playing.copy(isUsingPinePodsFallback = true, fallbackByMemory = true, bufferedAheadMs = 0)
        assertEquals(SourceState.RESCUE, state(s, StreamReachability.CHECKING))
        val scene = sceneModel(s, SourceState.RESCUE, null)
        assertTrue(scene.fromServer)
        assertEquals(LinkState.FAIL, scene.host)
    }

    @Test
    fun theSwitchFromHostToRescueGoesStraightToTheServer() {
        // The moment after the switch: the origin probe was reset, the stream check is running.
        val s = playing.copy(isUsingPinePodsFallback = true, bufferedAheadMs = 0, probes = ConnectionProbes(internet = ok, server = ok))
        assertEquals(SourceState.RESCUE, state(s, StreamReachability.CHECKING))
    }

    @Test
    fun aServerCopyStillShowsItsHostDown() {
        // The listener left the host for the server: a failed host check stays on the scheme.
        val s = playing.copy(isServerCopySource = true, sourceAnswered = true, streamFullyCached = true, probes = ConnectionProbes(internet = ok, server = ok, origin = fail))
        assertEquals(SourceState.SERVER_COPY, state(s))
        assertEquals(LinkState.FAIL, sceneModel(s, SourceState.SERVER_COPY, null).host)
    }

    @Test
    fun aStoredCopyFallingBackToItsHostIsNotARescue() {
        // (а): the stored copy's fallback is the RSS host; the VM no longer flags it as PinePods.
        val s = playing.copy(isUsingPinePodsFallback = false, isServerCopySource = false, sourceAnswered = true, probes = ConnectionProbes(internet = ok, origin = ok))
        assertEquals(SourceState.OK, state(s))
        assertFalse(sceneModel(s, SourceState.OK, null).fromServer)
    }

    @Test
    fun aSickServerIsTheLastThingToSay() {
        // PP-04: sound from the host goes on; sync waits for the database.
        fun sick(health: ServerHealth) = playing.copy(sourceAnswered = true, probes = ConnectionProbes(internet = ok, server = ok.copy(health = health), origin = ok))
        listOf(ServerHealth.DATABASE_DOWN, ServerHealth.STUCK).forEach { health ->
            assertEquals(SourceState.SERVER_SICK, state(sick(health)))
            val scene = sceneModel(sick(health), SourceState.SERVER_SICK, null)
            assertEquals(LinkState.FAIL, scene.server)
            assertEquals(LinkState.OK, scene.host)
            assertTrue(scene.flow > 0f)
        }
        listOf(ServerHealth.HEALTHY, ServerHealth.CACHE_DOWN, ServerHealth.UNKNOWN).forEach { assertEquals(SourceState.OK, state(sick(it))) }
        // What plays, or what stops the sound, is said first.
        val s = sick(ServerHealth.DATABASE_DOWN)
        assertEquals(SourceState.RESCUE, state(s.copy(isUsingPinePodsFallback = true)))
        assertEquals(LinkState.OK, sceneModel(s.copy(isUsingPinePodsFallback = true), SourceState.RESCUE, null).server)
        val blocked = s.copy(originStalled = true, bufferedAheadMs = 0)
        assertEquals(SourceState.BLOCKED, state(blocked))
        // The way out stays: the offer to download to the server needs it alive on the scheme.
        assertEquals(LinkState.OK, sceneModel(blocked, SourceState.BLOCKED, null).server)
        assertEquals(LinkState.OK, sceneModel(s, SourceState.DOWNLOADING, null).server)
        assertEquals(SourceState.OFFLINE, state(s.copy(probes = s.probes.copy(internet = fail))))
    }

    @Test
    fun aSilentServerStaysOutWhileItIsAskedAgain() {
        val silent = NodeProbe().answered(false, 0)
        val s = playing.copy(sourceAnswered = true, probes = ConnectionProbes(internet = ok.answered(true, 20).running(), server = silent.running(), origin = ok))
        assertEquals(SourceState.SERVER_DOWN, state(s))
        assertEquals(LinkState.RUNNING, sceneModel(s, SourceState.SERVER_DOWN, null).server)
        assertEquals(SourceState.OK, state(s.copy(probes = s.probes.copy(server = silent.answered(true, 30)))))
        // It failed together with the internet: that says nothing of the server.
        assertEquals(SourceState.OK, state(s.copy(probes = s.probes.copy(internet = silent.running()))))
    }

    @Test
    fun healthLastsUntilTheServerStopsAnswering() {
        val sick = ok.copy(health = ServerHealth.DATABASE_DOWN)
        assertEquals(ServerHealth.DATABASE_DOWN, sick.answered(true, 30).health)
        assertEquals(ServerHealth.UNKNOWN, sick.answered(false, 30).health)
    }
}
