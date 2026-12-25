package ru.e1173.nookast.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.core.sync.EpisodeLabel
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.ui.theme.NookastTheme

/** Labels as dots in a row and as capsules on the card (BL-081, DEC-094). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w420dp-h900dp-440dpi", application = android.app.Application::class)
class EpisodeLabelsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var labels by mutableStateOf(emptyList<EpisodeLabel>())
    private var fontScale by mutableStateOf(1f)
    private var width by mutableStateOf(346)

    private val four = listOf("А", "Б", "В", "Г").zip(listOf("blue", "green", "red", "teal")) { name, color -> EpisodeLabel(name, color) }

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("ru")) }
        val context = LocalContext.current.createConfigurationContext(configuration)
        CompositionLocalProvider(
            LocalConfiguration provides configuration,
            LocalContext provides context,
            androidx.compose.ui.platform.LocalResources provides context.resources,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            NookastTheme { Box(Modifier.width(width.dp).testTag("box")) { content() } }
        }
    }

    @Composable
    private fun Stack() = EpisodeRowMetaLine(
        durationSeconds = 7_500,
        listenedSeconds = 1_200.0,
        completed = false,
        downloaded = true,
        downloading = false,
        downloadProgress = null,
        current = false,
        name = null,
        date = null,
        labels = labels,
        metrics = ru.e1173.nookast.designsystem.rememberNookRowMetrics(false),
    )

    private fun timeWidth() = compose.onNodeWithText("Осталось 1 ч 45 мин", useUnmergedTree = true).getUnclippedBoundsInRoot().let { (it.right - it.left).value }

    @Test
    fun `dots add no height and leave the time its place`() {
        show { Stack() }
        for (font in listOf(1f, 1.3f, 2f)) for (screen in listOf(110, 160, 346)) {
            fontScale = font
            width = screen
            labels = emptyList()
            compose.waitForIdle()
            val before = compose.onNodeWithTag("box").getUnclippedBoundsInRoot()
            val time = timeWidth()
            labels = four
            compose.waitForIdle()
            val after = compose.onNodeWithTag("box").getUnclippedBoundsInRoot()
            assertEquals("$font $screen", (before.bottom - before.top).value, (after.bottom - after.top).value, 0.01f)
            assertEquals("the time, $font $screen", time, timeWidth(), 0.01f)
            val dots = compose.onNodeWithContentDescription("Метки: А, Б, В, Г", useUnmergedTree = true).getUnclippedBoundsInRoot()
            // Three dots of 7 dp, each after a gap of 3 dp; fewer where the time needs the room.
            val width = (dots.right - dots.left).value
            if (screen == 346) assertEquals("$font $screen", 30f, width, 0.6f) else assertTrue("$font $screen", width <= 30.6f)
            assertTrue("$font $screen", dots.right <= after.right)
        }
    }

    @Test
    fun `dots add no height to a tile`() {
        show {
            EpisodeTile(
                title = "Выпуск", subtitle = "13 декабря", artworkUrl = "", podcastName = null, durationSeconds = 5400, listenedSeconds = 1200.0,
                completed = false, downloaded = true, downloading = false, downloadProgress = null, playing = false, largeControls = false,
                onOpen = {}, onPlay = {}, menu = listOf(EpisodeMenuItem("menu", NookIcons.Trash, {})), labels = labels,
            )
        }
        width = 160
        for (font in listOf(1f, 1.3f)) {
            fontScale = font
            labels = emptyList()
            compose.waitForIdle()
            val before = compose.onNodeWithTag("box").getUnclippedBoundsInRoot()
            labels = four
            compose.waitForIdle()
            val after = compose.onNodeWithTag("box").getUnclippedBoundsInRoot()
            assertEquals("$font", (before.bottom - before.top).value, (after.bottom - after.top).value, 0.01f)
        }
    }

    @Test
    fun `without labels nothing is drawn or read out`() {
        show { Stack() }
        compose.onAllNodesWithContentDescription("Метки", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `capsules name every label and wrap`() {
        width = 160
        labels = four + EpisodeLabel("Очень длинное название метки, которое не помещается", "purple")
        show { EpisodeLabelCapsules(labels, 1f) }
        labels.forEach { compose.onNodeWithText(it.name).assertIsDisplayed() }
        val box = compose.onNodeWithTag("box").getUnclippedBoundsInRoot()
        val rows = labels.map { compose.onNodeWithText(it.name).getUnclippedBoundsInRoot().top }.distinct()
        assertTrue("$rows", rows.size > 1)
        assertTrue(compose.onNodeWithText(labels.last().name).getUnclippedBoundsInRoot().right <= box.right)
    }

    /** For the eyes only: build/agent-renders/labels, no baseline (DEC-012). */
    @Test
    @Config(qualifiers = "w420dp-h1900dp-440dpi")
    fun `render the row, the tile, the header and the card`() {
        var mode by mutableStateOf(AppThemeMode.LIGHT)
        labels = four
        val entry = QueueListEntry(
            episodeId = 1, queuePosition = 1, episodeTitle = "Как устроены подводные кабели", podcastName = "Запуск завтра",
            artworkUrl = null, mediaUrl = "", durationSeconds = 5400, listenDurationSeconds = 1200.0, completed = false,
            description = null, publishedAt = "2026-12-20", downloaded = null, refreshedAtEpochMs = null,
        )
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("ru")) }
            val context = LocalContext.current.createConfigurationContext(configuration)
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalContext provides context,
                androidx.compose.ui.platform.LocalResources provides context.resources,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalEpisodeLabels provides mapOf(1 to labels + EpisodeLabel("Послушать в дороге", "purple")),
            ) {
                NookastTheme(themeMode = mode) {
                    Column(
                        Modifier.fillMaxSize().background(LocalNookastColors.current.background).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PodcastHero(
                            name = "Запуск завтра", artworkUrl = "", artworkRevision = null, author = "Libo/Libo", episodeCount = 544,
                            episodesPlayed = 12, showBack = false, actionInProgress = false, largeControls = false, continueEnabled = true,
                            onBack = {}, onContinue = {}, onSettings = {}, categories = listOf("Технологии", "Наука", "Общество и культура"),
                        )
                        for (count in listOf(4, 1, 0)) {
                            EpisodeRow(
                                title = entry.episodeTitle.orEmpty(), date = "20 дек", name = "Запуск завтра", artworkUrl = "", podcastName = null, current = count == 1, showArtwork = count == 4,
                                durationSeconds = 5400, listenedSeconds = 1200.0, completed = false, downloaded = count != 1, downloading = false,
                                downloadProgress = null, playing = false, largeControls = false, onOpen = {}, onPlay = {},
                                menu = listOf(EpisodeMenuItem("menu", NookIcons.Trash, {})), labels = four.take(count),
                            )
                        }
                        Box(Modifier.width(180.dp)) {
                            EpisodeTile(
                                title = entry.episodeTitle.orEmpty(), subtitle = "20 декабря", artworkUrl = "", podcastName = null,
                                durationSeconds = 5400, listenedSeconds = 1200.0, completed = false, downloaded = true, downloading = false,
                                downloadProgress = null, playing = false, largeControls = false, onOpen = {}, onPlay = {},
                                menu = listOf(EpisodeMenuItem("menu", NookIcons.Trash, {})), labels = four,
                            )
                        }
                        EpisodeInformation(entry, downloaded = true, scale = 1f, onOpenPodcast = {})
                    }
                }
            }
        }
        for (theme in listOf(AppThemeMode.LIGHT, AppThemeMode.DARK)) for (font in listOf(1f, 1.5f)) {
            mode = theme
            fontScale = font
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()
            val dir = File("build/agent-renders/labels").apply { mkdirs() }
            File(dir, "$theme-$font.png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}
