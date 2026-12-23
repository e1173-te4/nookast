package ru.e1173.nookast.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.player.PodcastSkip

/** When each episode of the queue begins (redesign 1.2.10, DEC-098). */
class QueueTimesTest {
    private val minute = 60_000L

    private fun entry(id: Int, minutes: Int?, heard: Int = 0, completed: Boolean = false, podcast: String = "P") = QueueListEntry(
        episodeId = id, queuePosition = id, episodeTitle = "Episode $id", podcastName = podcast, artworkUrl = null, mediaUrl = "",
        durationSeconds = minutes?.times(60), listenDurationSeconds = heard * 60.0, completed = completed, description = null,
        publishedAt = null, downloaded = null, refreshedAtEpochMs = null,
    )

    private fun minutes(schedule: QueueSchedule) = schedule.startsInMs.mapValues { it.value / minute }

    @Test
    fun `each waits for what is left of those before it`() {
        val schedule = queueSchedule(listOf(entry(1, 60), entry(2, 30, heard = 10), entry(3, 20)), 1, 2, 25 * minute)
        assertEquals(mapOf(2 to 25L, 3 to 45L), minutes(schedule))
        assertEquals(65 * minute, schedule.endsInMs)
    }

    @Test
    fun `the queue goes on from the top after its last row`() {
        val schedule = queueSchedule(listOf(entry(1, 10), entry(2, 30), entry(3, 20)), 2, 3, 5 * minute)
        assertEquals(mapOf(3 to 5L, 1 to 25L), minutes(schedule))
        assertEquals(35 * minute, schedule.endsInMs)
    }

    @Test
    fun `a played row has no time and takes none`() {
        val schedule = queueSchedule(listOf(entry(1, 10), entry(2, 30, completed = true), entry(3, 20)), 1, 3, 10 * minute)
        assertEquals(mapOf(3 to 10L), minutes(schedule))
        assertEquals(30 * minute, schedule.endsInMs)
    }

    @Test
    fun `an episode outside the queue is followed by the player's next one`() {
        val rows = listOf(entry(1, 10), entry(2, 30), entry(3, 20))
        assertEquals(mapOf(2 to 7L, 3 to 37L, 1 to 57L), minutes(queueSchedule(rows, 99, 2, 7 * minute)))
        assertEquals("no answer from the player yet", 7L, minutes(queueSchedule(rows, 99, null, 7 * minute))[1])
    }

    @Test
    fun `nothing in the player means from the top and now`() =
        assertEquals(mapOf(1 to 0L, 2 to 10L), minutes(queueSchedule(listOf(entry(1, 10), entry(2, 30)), null, null, null)))

    @Test
    fun `after an unknown length nothing is promised`() {
        val schedule = queueSchedule(listOf(entry(1, 10), entry(2, null), entry(3, 20)), 1, 2, 10 * minute)
        assertEquals(mapOf(2 to 10L), minutes(schedule))
        assertNull(schedule.endsInMs)
        assertEquals(emptyMap<Int, Long>(), queueSchedule(listOf(entry(1, null), entry(2, 5)), 1, 2, null).startsInMs)
    }

    @Test
    fun `skipped ends take no time, heard intros are not counted twice`() {
        val rows = listOf(entry(1, 10), entry(2, 30, podcast = "S"), entry(3, 30, heard = 10, podcast = "S"), entry(4, 5))
        val skip = PodcastSkip(120, 60)
        val schedule = queueSchedule(rows, 1, 2, 0L) { if (it.podcastName == "S") skip else PodcastSkip() }
        assertEquals(mapOf(2 to 0L, 3 to 27L, 4 to 46L), minutes(schedule))
    }

    @Test
    fun `an empty queue ends never`() = assertNull(queueSchedule(emptyList(), 1, null, 5 * minute).endsInMs)

    @Test
    fun `position ticks do not move the clock, a seek does`() {
        val time = SteadyTime()
        assertEquals(100_000L, time.settle(100_000))
        assertEquals(100_000L, time.settle(100_900))
        assertEquals(100_000L, time.settle(98_500))
        assertEquals(130_000L, time.settle(130_000))
    }
}
