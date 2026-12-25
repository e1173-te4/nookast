package ru.e1173.nookast.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.asImage
import coil3.memory.MemoryCache
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.player.ArtworkImages

/** A row whose cover is already decoded builds no letter placeholder (BL-102). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "mdpi")
class ArtworkPlaceholderTest {
    @get:Rule val compose = createComposeRule()

    private fun cache(url: String) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ArtworkImages.loader(context).memoryCache!![ArtworkImages.memoryKey(url, SIDE)] =
            MemoryCache.Value(Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).asImage())
    }

    @Test
    fun `a cover in memory shows without a placeholder`() {
        cache("https://cdn.example/ready.png")
        compose.setContent {
            Artwork("https://cdn.example/ready.png", "Zebra", downloaded = false, badgeSize = 0.dp, decodeSize = SIDE.dp)
        }
        compose.onNodeWithText("Z").assertDoesNotExist()
    }

    @Test
    fun `the placeholder is gone once the cover has faded in`() {
        cache("https://cdn.example/late.png")
        var url by mutableStateOf("")
        compose.setContent {
            Artwork(url, "Zebra", downloaded = false, badgeSize = 0.dp, decodeSize = SIDE.dp)
        }
        compose.onNodeWithText("Z").assertExists()

        url = "https://cdn.example/late.png"

        compose.onNodeWithText("Z").assertDoesNotExist()
    }

    private companion object {
        const val SIDE = 60
    }
}
