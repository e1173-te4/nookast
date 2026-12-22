package ru.e1173.nookast.core.sync

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.e1173.nookast.data.local.QueueListEntry

/** What the inbox shows between two answers of the server (BL-070, docs/SYNC.md). */
class InboxTest {
    private val ticket = 100L
    private val snapshot = InboxSnapshot(ticket, listOf(episode(3), episode(2), episode(1, podcastId = 7)))

    private fun episode(id: Int, podcastId: Int = 1, publishedAt: String = "2026-12-%02dT08:00:00".format(id)) = InboxEpisode(
        podcastId,
        QueueListEntry(id, 0, "Episode $id", "Podcast $podcastId", null, null, 3_600, null, false, null, publishedAt, false, null),
    )

    private fun ids(local: InboxLocalState, of: InboxSnapshot = snapshot) = visibleInbox(of, local).map { it.episodeId }

    private fun progress(positionMs: Long, dirty: Boolean = false, confirmed: Long = 0, server: Long = 0, completed: Boolean = false) =
        mapOf(3 to ProgressState(3, positionMs, null, completed, dirty = dirty, confirmedCounter = confirmed, serverTicket = server))

    private fun choice(value: Boolean, confirmed: Long?) = InboxChoice(value, confirmed)

    @Test
    fun `without local news the server's list is shown, newest first and numbered`() {
        val shown = visibleInbox(InboxSnapshot(ticket, snapshot.episodes.reversed()), InboxLocalState())
        assertEquals(listOf(3, 2, 1), shown.map { it.episodeId })
        assertEquals(listOf(0, 1, 2), shown.map { it.entry.queuePosition })
    }

    @Test
    fun `a dismissed episode is gone while the choice waits and after an older answer`() {
        assertEquals(listOf(2, 1), ids(InboxLocalState(dismissals = mapOf(3 to choice(true, null)))))
        assertEquals(listOf(2, 1), ids(InboxLocalState(dismissals = mapOf(3 to choice(true, 101)))))
    }

    @Test
    fun `an episode another device put back is shown again by a newer answer`() {
        assertEquals(listOf(3, 2, 1), ids(InboxLocalState(dismissals = mapOf(3 to choice(true, 99)))))
    }

    @Test
    fun `an episode put back is shown at once even when the last answer lacks it`() {
        val back = InboxLocalState(dismissals = mapOf(9 to choice(false, null)), kept = listOf(episode(9, publishedAt = "2026-12-02T09:00:00")))
        assertEquals("in its place by date", listOf(3, 9, 2, 1), ids(back))
        assertEquals(listOf(3, 9, 2, 1), ids(back.copy(dismissals = mapOf(9 to choice(false, 101)))))
        assertEquals("a newer answer knows better", listOf(3, 2, 1), ids(back.copy(dismissals = mapOf(9 to choice(false, 99)))))
        assertEquals("kept metadata alone shows nothing", listOf(3, 2, 1), ids(back.copy(dismissals = emptyMap())))
    }

    @Test
    fun `an episode put back is not shown while something else keeps it out`() {
        val back = InboxLocalState(dismissals = mapOf(9 to choice(false, null)), kept = listOf(episode(9)), queued = setOf(9))
        assertEquals(listOf(3, 2, 1), ids(back))
    }

    @Test
    fun `an episode put back that the list still has is shown once`() {
        assertEquals(listOf(3, 2, 1), ids(InboxLocalState(dismissals = mapOf(3 to choice(false, null)), kept = listOf(episode(3)))))
    }

    @Test
    fun `queued and hidden episodes leave the list`() {
        assertEquals(listOf(1), ids(InboxLocalState(queued = setOf(3), hidden = mapOf(2 to choice(true, 99)))))
    }

    @Test
    fun `a saved episode leaves the list until a newer answer decides`() {
        assertEquals(listOf(2, 1), ids(InboxLocalState(saves = mapOf(3 to choice(true, null)))))
        assertEquals(listOf(2, 1), ids(InboxLocalState(saves = mapOf(3 to choice(true, 101)))))
        assertEquals(listOf(3, 2, 1), ids(InboxLocalState(saves = mapOf(3 to choice(true, 99)))))
        assertEquals(listOf(3, 2, 1), ids(InboxLocalState(saves = mapOf(3 to choice(false, null)))))
    }

    @Test
    fun `a started or finished episode leaves the list`() {
        assertEquals(listOf(2, 1), ids(InboxLocalState(progress = progress(5_000, dirty = true))))
        assertEquals(listOf(2, 1), ids(InboxLocalState(progress = progress(5_000, confirmed = 101))))
        assertEquals(listOf(2, 1), ids(InboxLocalState(progress = progress(5_000, server = 101))))
        assertEquals(listOf(2, 1), ids(InboxLocalState(progress = progress(0, dirty = true, completed = true))))
    }

    @Test
    fun `an old position the server no longer has does not hide the episode`() {
        assertEquals(listOf(3, 2, 1), ids(InboxLocalState(progress = progress(5_000, confirmed = 99, server = 98))))
        assertEquals("opened but not listened to", listOf(3, 2, 1), ids(InboxLocalState(progress = progress(400, dirty = true))))
    }

    @Test
    fun `a podcast kept out or being removed takes its episodes along`() {
        assertEquals(listOf(3, 2), ids(InboxLocalState(podcasts = mapOf(7 to choice(false, null)))))
        assertEquals(listOf(3, 2), ids(InboxLocalState(podcasts = mapOf(7 to choice(false, 101)))))
        assertEquals("switched on again in the web app", listOf(3, 2, 1), ids(InboxLocalState(podcasts = mapOf(7 to choice(false, 99)))))
        assertEquals(listOf(3, 2), ids(InboxLocalState(removedPodcasts = setOf(7))))
    }
}
