package ru.e1173.nookast.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.remote.DashboardPlaylist
import ru.e1173.nookast.ui.theme.NookastTheme

/** The playlist tiles of Home keep the words of their names whole at larger type (BL-096). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-w345dp-h782dp-480dpi", application = android.app.Application::class)
class PlaylistTilesTest {
    @get:Rule
    val compose = createComposeRule()

    /** The playlists every PinePods account starts with. */
    private val usual = listOf("Quick Listens", "Longform", "Currently Listening", "Fresh Releases", "Weekend Marathon", "Commuter Mix")

    private fun show(render: String, names: List<String> = usual, width: Dp = 323.dp, large: Boolean = false, episodes: Int = 1000) {
        compose.setContent {
            NookastTheme {
                Box(Modifier.wrapContentSize(Alignment.TopStart).width(width).background(MaterialTheme.colorScheme.background)) {
                    DashboardSmartPlaylists(names.mapIndexed { index, name -> playlist(index, name, episodes) }, loading = false, large = large, onOpen = {})
                }
            }
        }
        val dir = File("build/agent-renders/playlist-tiles").apply { mkdirs() }
        File(dir, "$render.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun playlist(index: Int, name: String, episodes: Int) = DashboardPlaylist(
        playlistId = index + 1, name = name, description = "", iconName = "ph-playlist", episodeCount = episodes, includeUnplayed = true,
        includePartiallyPlayed = true, includePlayed = false, timeFilterHours = null, minDurationSeconds = null, maxDurationSeconds = null,
    )

    private fun columns(names: List<String> = usual) = names.map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().left }.distinct().size

    private fun assertWordsWhole(names: List<String> = usual) = names.forEach { name ->
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(name).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            assertTrue("«$name» breaks inside a word at $end", name[end - 1].isWhitespace() || name[end].isWhitespace())
        }
    }

    @Test
    fun `usual type keeps two in a row`() {
        show("phone-1.0")
        assertEquals(2, columns())
        assertWordsWhole()
    }

    @Test
    @Config(fontScale = 1.15f)
    fun `slightly larger type keeps the words whole`() {
        show("phone-1.15")
        assertWordsWhole()
    }

    @Test
    @Config(fontScale = 1.5f)
    fun `large type gives a tile the whole row`() {
        show("phone-1.5")
        assertEquals(1, columns())
        assertWordsWhole()
    }

    @Test
    @Config(fontScale = 1.2f)
    fun `short names stay two in a row at larger type`() {
        val names = listOf("News", "Mix", "Jazz", "Kids")
        show("phone-1.2-short", names, episodes = 7)
        assertEquals(2, columns(names))
        assertWordsWhole(names)
    }

    @Test
    @Config(fontScale = 1.5f)
    fun `a count without room takes the second column away`() {
        val names = listOf("News", "Mix", "Jazz", "Kids")
        show("phone-1.5-count", names)
        assertEquals(1, columns(names))
    }

    /** 440 dpi: the paddings are not whole pixels, and the room is one pixel less than the dp say. */
    @Test
    @Config(qualifiers = "ru-w392dp-h800dp-440dpi", fontScale = 1.2f)
    fun `every width keeps the words whole on a fractional density`() {
        var width by mutableStateOf(300.dp)
        val names = listOf("Commuter", "Entertainment")
        compose.setContent {
            NookastTheme {
                Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).width(width)) {
                    DashboardSmartPlaylists(names.mapIndexed { index, name -> playlist(index, name, 7) }, loading = false, large = false, onOpen = {})
                }
            }
        }
        val seen = (0..160).map { step ->
            width = 300.dp + (step / 2.75f).dp * 2
            compose.waitForIdle()
            assertWordsWhole(names)
            columns(names)
        }
        assertEquals("both layouts were met", setOf(1, 2), seen.toSet())
    }

    @Test
    fun `a long word leaves the grid of usual type alone`() {
        val names = listOf("Достопримечательности", "Mix", "Jazz")
        show("phone-1.0-long", names)
        assertEquals(2, columns(names))
    }

    @Test
    @Config(qualifiers = "ru-w960dp-h1280dp-240dpi", fontScale = 1.5f)
    fun `a wide screen gives up only the columns it has to`() {
        val names = usual + "Entertainment"
        show("wide-1.5", names, width = 780.dp)
        assertEquals(3, columns(names))
        assertWordsWhole(names)
    }

    @Test
    @Config(qualifiers = "ru-w960dp-h1280dp-240dpi", fontScale = 1.25f)
    fun `large controls keep two in a row`() {
        show("large-1.25", width = 460.dp, large = true)
        assertEquals(2, columns())
        assertWordsWhole()
    }
}
