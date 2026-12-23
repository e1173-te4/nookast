package ru.e1173.nookast.player

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.e1173.nookast.data.local.QueueListEntry

class SetAsideEpisodeTest {
    private fun entry(id: Int) = QueueListEntry(id, id, "t$id", null, null, null, null, null, null, null, null, null, null)

    private fun returned(queue: List<Int>, id: Int, index: Int?) = queue.map(::entry).withReturned(entry(id), index).map { it.episodeId }

    @Test
    fun itComesBackToItsPlace() {
        assertEquals(listOf(1, 2, 3), returned(listOf(1, 3), 2, 1))
        assertEquals(listOf(2, 1, 3), returned(listOf(1, 3), 2, 0))
    }

    @Test
    fun aShorterQueueTakesItAtTheEnd() = assertEquals(listOf(1, 5), returned(listOf(1), 5, 4))

    @Test
    fun aQueueThatAlreadyHasItGetsItOnce() = assertEquals(listOf(1, 2, 3), returned(listOf(1, 3, 2), 2, 1))

    @Test
    fun anEpisodeStillOpeningDoesNotTakeThePositionOfTheOneInThePlayer() {
        assertEquals(null, placeInPlayer(2, "1", 2_400_000))
        assertEquals(null, placeInPlayer(2, null, 0))
        assertEquals(2_400_000L, placeInPlayer(1, "1", 2_400_000))
    }

    @Test
    fun outsideTheQueueItPlaysAlone() = assertEquals(listOf(9), returned(listOf(1, 2), 9, null))
}
