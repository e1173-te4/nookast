package ru.e1173.nookast.designsystem

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewYearTest {
    @Test
    fun `season is 25 December to 7 January inclusive`() {
        assertFalse(isNewYearSeason(LocalDate.of(2026, 12, 24)))
        assertTrue(isNewYearSeason(LocalDate.of(2026, 12, 25)))
        assertTrue(isNewYearSeason(LocalDate.of(2027, 1, 1)))
        assertTrue(isNewYearSeason(LocalDate.of(2027, 1, 7)))
        assertFalse(isNewYearSeason(LocalDate.of(2027, 1, 8)))
    }

    @Test
    fun `mode overrides the dates`() {
        val summer = LocalDate.of(2027, 7, 1)
        assertTrue(newYearActive(NewYearMode.ALWAYS, summer))
        assertFalse(newYearActive(NewYearMode.DATES, summer))
        assertFalse(newYearActive(NewYearMode.OFF, LocalDate.of(2027, 1, 1)))
    }

    @Test
    fun `by dates the mood belongs to the winter theme`() {
        val newYear = LocalDate.of(2027, 1, 1)
        assertTrue(newYearActive(NewYearMode.DATES, newYear, winterTheme = true))
        assertFalse(newYearActive(NewYearMode.DATES, newYear, winterTheme = false))
        assertTrue(newYearActive(NewYearMode.ALWAYS, newYear, winterTheme = false))
    }

    @Test
    fun `an unknown stored mode falls back to the dates`() {
        assertEquals(NewYearMode.DATES, NewYearMode.fromStoredValue(null))
        assertEquals(NewYearMode.DATES, NewYearMode.fromStoredValue("GONE"))
        assertEquals(NewYearMode.OFF, NewYearMode.fromStoredValue("OFF"))
    }
}
