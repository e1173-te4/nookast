package ru.e1173.nookast.core.sync

import org.junit.After
import org.junit.Assert.assertEquals

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackSessionsTest {
    @After
    fun tearDown() = PlaybackSessions.close()

    @Test
    fun aPauseKeepsTheSessionButStopsVouchingForIt() {
        val session = PlaybackSessions.engage(1)
        PlaybackSessions.sound()
        val run = requireNotNull(PlaybackSessions.soundRun)
        PlaybackSessions.sound()
        assertEquals("the same sound goes on", run, PlaybackSessions.soundRun)

        PlaybackSessions.silence()

        assertNull(PlaybackSessions.soundRun)
        assertEquals("a short pause goes on in the same session", session, PlaybackSessions.engage(1))
        assertNull(PlaybackSessions.currentFor(2))
        PlaybackSessions.sound()
        assertNotEquals("sound after a pause is another run", run, PlaybackSessions.soundRun)
    }

    @Test
    fun aClosedSessionIsSilentUntilSoundStartsAgain() {
        val session = PlaybackSessions.engage(1)
        PlaybackSessions.sound()

        PlaybackSessions.close()

        assertNull(PlaybackSessions.soundRun)
        assertNotEquals(session, PlaybackSessions.engage(1))
        assertNull(PlaybackSessions.soundRun)
    }

    @Test
    fun aSeekIsMarkedOnlyWhileSilent() {
        val session = PlaybackSessions.engage(1)
        PlaybackSessions.sound()
        assertEquals(session, PlaybackSessions.forSeek())

        PlaybackSessions.silence()
        assertEquals(PlaybackSessions.seekOf(session), PlaybackSessions.forSeek())

        PlaybackSessions.close()
        assertNull(PlaybackSessions.forSeek())
    }

    @Test
    fun anEpisodeOutsidePinePodsEndsTheSession() {
        PlaybackSessions.engage(1)
        PlaybackSessions.sound()

        PlaybackSessions.playing(mediaId = "-5")

        assertNull(PlaybackSessions.currentFor(1))

        PlaybackSessions.playing(mediaId = "1")
        assertEquals(PlaybackSessions.current, PlaybackSessions.currentFor(1))
        assertNotNull(PlaybackSessions.soundRun)
    }
}
