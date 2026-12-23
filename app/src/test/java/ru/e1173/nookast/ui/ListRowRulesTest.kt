package ru.e1173.nookast.ui

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.e1173.nookast.designsystem.RowMetaWidths
import ru.e1173.nookast.designsystem.listenedShare
import ru.e1173.nookast.designsystem.quietUnits
import ru.e1173.nookast.designsystem.rowMetaWidths

/** The rules of the one list row and of the covers (redesign 1.2.10, DEC-098). */
class ListRowRulesTest {
    private val ru = Locale.forLanguageTag("ru")
    private val today = LocalDate.of(2026, 12, 23)

    @Test
    fun `this year's date has no year, any other has`() {
        assertEquals("20 дек", listDate("2026-12-20T10:00:00", ru, today))
        assertEquals("1 янв", listDate("2026-01-01", ru, today))
        assertEquals("9 дек 2025", listDate("2025-12-09", ru, today))
        assertEquals("9 Dec 2025", listDate("2025-12-09", Locale.ENGLISH, today))
        assertEquals("5 янв 2027", listDate("2027-01-05", ru, today))
    }

    @Test
    fun `in January last December shows its year`() {
        val january = LocalDate.of(2027, 1, 2)
        assertEquals("20 дек 2026", listDate("2026-12-20", ru, january))
        assertEquals("1 янв", listDate("2027-01-01", ru, january))
    }

    @Test
    fun `every month is three letters`() {
        for (locale in listOf(ru, Locale.ENGLISH)) for (month in 1..12) {
            val text = listDate("2026-%02d-10".format(month), locale, today)
            assertEquals(text, 3, text.substringAfter(' ').length)
        }
        assertEquals("10 мая", listDate("2026-05-10", ru, today))
    }

    @Test
    fun `an unreadable date stays as it came`() = assertEquals("soon", listDate("soon", ru, today))

    @Test
    fun `the strip shows the heard part`() {
        assertEquals(0f, listenedShare(3_600, null, false), 0f)
        assertEquals(0.25f, listenedShare(3_600, 900.0, false), 0.001f)
        assertEquals(1f, listenedShare(3_600, 9_000.0, false), 0f)
        assertEquals("played wins over the position", 1f, listenedShare(null, 0.0, true), 0f)
        assertEquals("unknown length", 0f, listenedShare(0, 900.0, false), 0f)
    }

    @Test
    fun `the date goes first, then the name is cut`() {
        assertEquals(RowMetaWidths(100, true), rowMetaWidths(150, 100, 50))
        assertEquals(RowMetaWidths(100, false), rowMetaWidths(149, 100, 50))
        assertEquals(RowMetaWidths(60, false), rowMetaWidths(60, 100, 50))
        assertEquals(RowMetaWidths(null, false), rowMetaWidths(0, 100, 50))
        assertEquals(RowMetaWidths(null, true), rowMetaWidths(50, null, 50))
        assertEquals(RowMetaWidths(null, false), rowMetaWidths(49, null, 50))
    }

    @Test
    fun `quiet units keep the words`() = assertEquals("Осталось 1 ч 20 мин", quietUnits("Осталось 1 ч 20 мин").text)

    @Test
    fun `only a cover that is not square gets a backdrop`() {
        assertTrue(isSquareCover(600, 600))
        assertTrue(isSquareCover(600, 590))
        assertFalse(isSquareCover(1280, 720))
        assertFalse(isSquareCover(600, 800))
    }
}
