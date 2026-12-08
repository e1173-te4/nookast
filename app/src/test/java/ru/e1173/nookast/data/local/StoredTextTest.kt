package ru.e1173.nookast.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class StoredTextTest {
    @Test
    fun ordinaryNotesStayAsTheyAre() {
        val notes = "<p>Guests: Anna</p><p>00:12 Intro</p>"
        assertSame(notes, notes.boundedDescription())
    }

    @Test
    fun inlinePicturesGoAndTheTextAroundThemStays() {
        val notes = "<p>A</p><img src=\"data:image/png;base64,iVBORw0KGgo=\"/><p>B</p>"
        assertEquals("<p>A</p><img src=\"\"/><p>B</p>", notes.boundedDescription())
    }

    @Test
    fun wordsAfterAPictureInPlainTextNotesStay() {
        val notes = "See data:image/png;base64,iVBORw0KGgo= Guests Anna and Bob\nPart two. End"
        assertEquals("See  Guests Anna and Bob\nPart two. End", notes.boundedDescription())
    }

    @Test
    fun longNotesAreCutWithoutSplittingACharacter() {
        val emoji = "🎧"
        val notes = "a".repeat(MAX_STORED_DESCRIPTION_CHARS - 1) + emoji + "tail"
        val bounded = notes.boundedDescription()
        assertEquals(MAX_STORED_DESCRIPTION_CHARS - 1, bounded.length)
        assertEquals("a".repeat(MAX_STORED_DESCRIPTION_CHARS - 1), bounded)
    }
}
