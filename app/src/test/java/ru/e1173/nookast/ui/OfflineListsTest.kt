package ru.e1173.nookast.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.data.local.PodcastSubscriptionEntity
import ru.e1173.nookast.data.remote.PodcastCountDisplay
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.preferences.PodcastSortMode
import ru.e1173.nookast.preferences.PodcastViewMode
import ru.e1173.nookast.ui.theme.NookastTheme

/** The offline label, the row's quiet line and the empty lists (section 5 of the 1.2.8 plan). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w420dp-h900dp-440dpi", application = android.app.Application::class)
class OfflineListsTest {
    @get:Rule
    val compose = createComposeRule()

    private var offline by mutableStateOf(false)
    private var fontScale by mutableStateOf(1f)
    private var screenWidth by mutableStateOf(346)
    private var opened = 0

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("ru")) }
        val context = LocalContext.current.createConfigurationContext(configuration)
        CompositionLocalProvider(
            LocalConfiguration provides configuration,
            LocalContext provides context,
            androidx.compose.ui.platform.LocalResources provides context.resources,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
            LocalOffline provides offline,
        ) {
            // The screen's own insets: 12 dp on both sides.
            NookastTheme { Box(Modifier.width(screenWidth.dp).padding(horizontal = 12.dp)) { content() } }
        }
    }

    private fun ellipsized(text: String): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        return layouts.single().isLineEllipsized(0)
    }

    @Test
    fun `without room the date goes first, then the podcast name is cut, the length never`() {
        show {
            EpisodeRow(
                title = "3-D Printed Textures",
                date = "13 дек 2025",
                name = "My Brother, My Brother And Me",
                artworkUrl = "",
                podcastName = null,
                durationSeconds = 3_600,
                listenedSeconds = 0.0,
                completed = false,
                downloaded = false,
                downloading = false,
                downloadProgress = null,
                playing = false,
                largeControls = false,
                onOpen = {},
                onPlay = {},
                menu = listOf(EpisodeMenuItem("menu", NookIcons.Trash, {})),
            )
        }
        for (font in listOf(1f, 1.3f)) for (width in listOf(346, 360, 412)) {
            fontScale = font
            screenWidth = width
            compose.waitForIdle()

            // TalkBack hears the whole line, whatever is drawn.
            compose.onNodeWithText("My Brother, My Brother And Me" + META_SEPARATOR + "13 дек 2025", substring = true, useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun `the offline label takes the line's place without moving the header`() {
        show {
            OfflineSlot(NookType.meta, Modifier.testTag("slot")) { Text("544 выпуска", style = NookType.meta) }
        }
        val before = compose.onNodeWithTag("slot").fetchSemanticsNode().size
        offline = true
        compose.waitForIdle()
        compose.onNodeWithText("Нет интернета").assertIsDisplayed()
        assertEquals(before.height, compose.onNodeWithTag("slot").fetchSemanticsNode().size.height)
        offline = false
        compose.waitForIdle()
        compose.onNodeWithText("544 выпуска").assertIsDisplayed()
        compose.onNodeWithText("Нет интернета").assertDoesNotExist()
    }

    @Composable
    private fun EmptyLibrary(searchEnabled: Boolean = true) = Library(searchEnabled = searchEnabled)

    @Composable
    private fun Library(
        podcasts: List<PodcastSubscriptionEntity> = emptyList(),
        viewMode: PodcastViewMode = PodcastViewMode.entries.first(),
        searchEnabled: Boolean = true,
        countDisplay: PodcastCountDisplay? = null,
    ) = PodcastLibraryPanel(
        countDisplay = countDisplay,
        searchEnabled = searchEnabled,
        onOpenSearch = { opened++ },
        podcasts = podcasts,
        freshness = emptyMap(),
        selectedPodcastId = null,
        sortMode = PodcastSortMode.entries.first(),
        viewMode = viewMode,
        forceCompactList = false,
        refreshing = false,
        hasError = false,
        largeControls = false,
        touchTarget = 48.dp,
        onRefresh = {},
        onSortModeChanged = {},
        onViewModeChanged = {},
        onOpenPodcast = {},
        showViewToggle = true,
        framed = false,
    )

    @Test
    fun `an empty library says so and leads to the search`() {
        show { EmptyLibrary() }
        compose.onNodeWithText("Подписок пока нет").assertIsDisplayed()
        compose.onNodeWithText("Найти подкаст").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `with the search off on the server an empty library leads to adding by link`() {
        show { EmptyLibrary(searchEnabled = false) }
        compose.onNodeWithText("Найти подкаст").assertDoesNotExist()
        compose.onNodeWithContentDescription("Найти и добавить подкаст").assertDoesNotExist()
        compose.onNodeWithText("Добавить ленту по ссылке").assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `a tile shows only the unplayed count when it is chosen on the server, and both otherwise`() {
        val podcast = PodcastSubscriptionEntity(
            podcastId = 1, name = "План Б", artworkUrl = "", description = "", episodeCount = 21, episodesPlayed = 16, feedUrl = "", author = "",
            latestEpisodeId = null, lastUpdatedAt = "", refreshedAtEpochMs = 0,
        )
        var display by mutableStateOf<PodcastCountDisplay?>(null)
        var mode by mutableStateOf(PodcastViewMode.LIST)
        show { Library(listOf(podcast), mode, countDisplay = display) }
        for (view in PodcastViewMode.entries) {
            mode = view

            for ((choice, line) in listOf(
                null to "Осталось 5 из 21",
                PodcastCountDisplay.TOTAL to "Осталось 5 из 21",
                PodcastCountDisplay.UNPLAYED to "Осталось 5",
            )) {
                display = choice
                compose.waitForIdle()
                compose.onNodeWithText(line, useUnmergedTree = true).assertExists("$view $choice")
            }
        }
    }

    @Test
    fun `an empty queue says how to fill it`() {
        show {
            UpNextPanel(
                entries = emptyList(), downloadStates = emptyMap(), downloadProgress = emptyMap(), currentEpisodeId = null, followingEpisodeId = null,
                largeControls = false, showTitle = false,
                onPlayEpisode = {}, onMoveEpisode = { _, _ -> }, onRemoveEpisode = {}, onDownloadEpisode = {},
                onDeleteDownloadEpisode = {}, onMarkEpisodePlayed = {},
                swipeStartAction = QueueSwipeAction.entries.first(), swipeEndAction = QueueSwipeAction.entries.first(),
            )
        }
        compose.onNodeWithText("Очередь пуста").assertIsDisplayed()
    }

    @Test
    fun `a refresh that failed offline runs once when the internet returns`() {
        var refreshes = 0
        var failed by mutableStateOf(true)
        show { RefreshWhenOnlineAgain(failed) { refreshes++ } }
        compose.waitForIdle()
        assertEquals("online from the start", 0, refreshes)
        failed = false
        offline = true
        compose.waitForIdle()
        offline = false
        compose.waitForIdle()
        assertEquals("nothing failed yet", 0, refreshes)
        // The request begun offline gives up only now.
        failed = true
        compose.waitForIdle()
        assertEquals(1, refreshes)
        failed = false
        compose.waitForIdle()
        failed = true
        compose.waitForIdle()
        assertEquals("a server that fails later is not retried in a loop", 1, refreshes)
    }
}
