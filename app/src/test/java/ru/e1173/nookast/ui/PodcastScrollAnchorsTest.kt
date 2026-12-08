package ru.e1173.nookast.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PodcastScrollAnchorsTest {
    @Test
    fun `an open podcast keeps its anchor and a closed one forgets it`() {
        val anchors = PodcastScrollAnchors()
        val wide = PodcastScrollAnchors.Anchor(episodeId = 9677, index = 14, offset = 40)
        anchors.record(7, wide)
        anchors.record(8, PodcastScrollAnchors.Anchor(episodeId = null, index = 0, offset = 0))

        // A width change keeps podcast 7 on the Podcasts stack: its anchor survives.
        anchors.retain(setOf(7))
        assertEquals(wide, anchors[7])
        // Podcast 8 was popped: opening it again starts at the top.
        assertNull(anchors[8])
    }

    @Test
    fun `anchors survive the activity being recreated by a width change`() {
        val anchors = PodcastScrollAnchors()
        anchors.record(70, PodcastScrollAnchors.Anchor(episodeId = 9677, index = 14, offset = 40))
        anchors.record(8, PodcastScrollAnchors.Anchor(episodeId = null, index = 1, offset = 12))
        // RSS-only episodes have negative ids (ADR-0012), -1 included.
        anchors.record(9, PodcastScrollAnchors.Anchor(episodeId = -1, index = 5, offset = 0))
        val saved = with(PodcastScrollAnchors.Saver) {
            androidx.compose.runtime.saveable.SaverScope { true }.save(anchors)
        }!!
        val restored = PodcastScrollAnchors.Saver.restore(saved)!!
        assertEquals(anchors[70], restored[70])
        assertEquals(anchors[8], restored[8])
        assertEquals(anchors[9], restored[9])
    }

    @Test
    fun `a page fading out after its podcast closed records nothing`() {
        val anchors = PodcastScrollAnchors()
        anchors.retain(setOf(7))
        anchors.record(8, PodcastScrollAnchors.Anchor(episodeId = 9701, index = 3, offset = 0))
        assertNull(anchors[8])
    }

    @Test
    fun `the latest position wins`() {
        val anchors = PodcastScrollAnchors()
        anchors.record(7, PodcastScrollAnchors.Anchor(9677, 14, 40))
        anchors.record(7, PodcastScrollAnchors.Anchor(9680, 20, 0))
        assertEquals(9680, anchors[7]?.episodeId)
    }
}
