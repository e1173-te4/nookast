package ru.e1173.nookast.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** docs/SYNC.md §5.10 (S45, S46, S47). */
class StartControlReadTest {
    @Test
    fun `a resume after this device's own pause only offers the server position`() {
        assertEquals(
            StartReadAction.Offer(300_000),
            decideStartRead(2_400_000, 300_000, false, false, elapsedSinceStartMs = 1_000, durationMs = 3_600_000, resumedHere = true),
        )
    }

    @Test
    fun serverAheadWithinTheWindowJumps() {
        assertEquals(
            StartReadAction.Jump(toMs = 2_480_000, fromMs = 603_000),
            decideStartRead(600_000, 2_480_000, false, false, elapsedSinceStartMs = 3_000, durationMs = 3_600_000),
        )
    }

    @Test
    fun serverBehindAfterARewindElsewhereAlsoJumps() {
        assertEquals(
            StartReadAction.Jump(toMs = 300_000, fromMs = 2_401_000),
            decideStartRead(2_400_000, 300_000, false, false, elapsedSinceStartMs = 1_000, durationMs = 3_600_000),
        )
    }

    @Test
    fun aLateAnswerOnlyOffers() {
        assertEquals(
            StartReadAction.Offer(2_480_000),
            decideStartRead(600_000, 2_480_000, false, false, elapsedSinceStartMs = 25_000, durationMs = 3_600_000),
        )
    }

    @Test
    fun smallDifferencesUndeliveredLocalIntentsAndPlayedAreLeftAlone() {
        assertEquals(StartReadAction.None, decideStartRead(600_000, 610_000, false, false, 2_000, 3_600_000))
        assertEquals(StartReadAction.None, decideStartRead(600_000, 2_480_000, false, true, 2_000, 3_600_000))
        assertEquals(StartReadAction.None, decideStartRead(600_000, 3_600_000, true, false, 2_000, 3_600_000))
        assertEquals(StartReadAction.None, decideStartRead(600_000, 0, false, false, 2_000, 3_600_000))
    }

    @Test
    fun `a place chosen before the answer is never left for the server's`() {
        val jump = StartReadAction.Jump(toMs = 1_170_000, fromMs = 603_000, serverMs = 1_200_000)
        assertEquals(StartReadAction.Offer(1_200_000), afterPlaceChosen(jump))
        assertEquals(StartReadAction.None, afterPlaceChosen(StartReadAction.Rewind(toMs = 570_000, byMs = 30_000)))
        assertEquals(StartReadAction.Offer(300_000), afterPlaceChosen(StartReadAction.Offer(300_000)))
        assertEquals(StartReadAction.None, afterPlaceChosen(StartReadAction.None))
    }
}
