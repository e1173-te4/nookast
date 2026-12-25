package ru.e1173.nookast.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.e1173.nookast.R
import ru.e1173.nookast.data.remote.ServerSettings
import ru.e1173.nookast.offline.RemovableDownloads
import ru.e1173.nookast.player.QueueInsertionPosition
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.preferences.DisplayPreferencesState
import ru.e1173.nookast.preferences.SkyPlaceMode

/** The settings sections of DEC-105: what each row shows and writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w400dp-h900dp", application = android.app.Application::class)
class SettingsSectionsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        Column(Modifier.verticalScroll(rememberScrollState())) { content() }
    }

    private fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()

    @Test
    fun `the seek steps by five and brings an odd value to the grid`() {
        assertEquals(20, nextSeek(17, up = true))
        assertEquals(15, nextSeek(17, up = false))
        assertEquals(35, nextSeek(30, up = true))
        assertEquals(25, nextSeek(30, up = false))
        assertEquals(5, nextSeek(5, up = false))
        assertEquals(55, nextSeek(55, up = true))
    }

    @Test
    fun `the feed count goes by one with a tap and by fives when held`() {
        assertEquals(24, nextFeedCount(23, up = true, held = false))
        assertEquals(22, nextFeedCount(23, up = false, held = false))
        assertEquals(25, nextFeedCount(23, up = true, held = true))
        assertEquals(20, nextFeedCount(23, up = false, held = true))
        assertEquals(5, nextFeedCount(5, up = false, held = true))
        assertEquals(100, nextFeedCount(100, up = true, held = false))
    }

    @Test
    fun `a time the menu does not have is shown and kept until one is chosen`() {
        val chosen = mutableListOf<Int>()
        show { PlaybackSettingsContent(10, 30, 30, ServerSettingsUiState(ServerSettings(45, "UTC")), {}, {}, {}, { chosen += it }, {}) }
        compose.onNodeWithText("45 s").assertExists()
        assertEquals(emptyList<Int>(), chosen)
        tap("45 s")
        compose.onNodeWithText("1 min").performClick()
        assertEquals(listOf(60), chosen)
    }

    @Test
    fun `the step back after a break is chosen from a menu`() {
        val chosen = mutableListOf<Int>()
        show { PlaybackSettingsContent(10, 30, 30, ServerSettingsUiState(loading = true), {}, {}, { chosen += it }, {}, {}) }
        tap("Rewind")
        compose.onNodeWithText("Don't rewind").performClick()
        assertEquals(listOf(0), chosen)
    }

    @Test
    fun `the seek buttons stop at the ends`() {
        val seek = mutableListOf<Int>()
        show { PlaybackSettingsContent(5, 30, 30, ServerSettingsUiState(loading = true), { seek += it }, {}, {}, {}, {}) }
        compose.onNodeWithContentDescription("Back: less").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Back: more").performClick()
        assertEquals(listOf(10), seek)
    }

    @Test
    fun `a server setting that did not load can be asked again`() {
        var asked = 0
        show { PlaybackSettingsContent(10, 30, 30, ServerSettingsUiState(), {}, {}, {}, {}, { asked++ }) }
        tap("Refresh")
        assertEquals(1, asked)
    }

    @Test
    fun `an episode started from another list can stay out of the queue`() {
        val chosen = mutableListOf<QueueInsertionPosition?>()
        show { ListsSettingsContent(PlayerSettings(), 23, null, null, ListsSettingsActions(onStartedPosition = { chosen += it })) }
        tap("Started from another list")
        compose.onNodeWithText("Don't add").performClick()
        assertEquals(listOf<QueueInsertionPosition?>(null), chosen)
    }

    @Test
    fun `out of the queue is what the row says when the choice is off`() {
        show { ListsSettingsContent(PlayerSettings(autoAddStartedEpisodeToQueue = false), 23, null, null, ListsSettingsActions()) }
        compose.onNodeWithText("Don't add").assertExists()
        // No playlists and no label on the server: no rows for them.
        compose.onNodeWithText("Label name").assertDoesNotExist()
    }

    @Test
    fun `hiding is a swipe only where the server keeps labels`() {
        show { ListsSettingsContent(PlayerSettings(queueSwipeEndAction = QueueSwipeAction.REMOVE_FROM_QUEUE), 23, null, null, ListsSettingsActions()) }
        tap("Remove from Up Next")
        compose.onNodeWithText("Do nothing").assertExists()
        compose.onNodeWithText("Not going to listen").assertDoesNotExist()
    }

    @Test
    fun `deleting all downloads asks with the count, the size and the open episode`() {
        var deleted = 0
        show {
            DownloadsSettingsContent(PlayerSettings(), 5_000_000L, 0L, false, RemovableDownloads(3, 4_000_000L, keepsOpen = true), DownloadsSettingsActions(onDeleteAll = { deleted++ }))
        }
        tap("Delete all downloads")
        assertEquals("nothing goes before the answer", 0, deleted)
        compose.onNode(hasText("3 episodes", substring = true) and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        assertEquals(1, deleted)
    }

    @Test
    fun `with nothing to delete the row is off`() {
        show { DownloadsSettingsContent(PlayerSettings(), 0L, 0L, false, RemovableDownloads(0, 0L), DownloadsSettingsActions()) }
        compose.onNodeWithText("Delete all downloads").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `the sky off hides its rows and still says why it could not turn on`() {
        show {
            AppearanceSettingsContent(AppThemeMode.DARK, STILL, SkySearch(problem = R.string.settings_sky_place_denied), AppearanceSettingsActions())
        }
        compose.onNodeWithText("Dark").assertIsSelected()
        compose.onNodeWithText("White nights").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.settings_sky_place_denied)).assertExists()
        compose.onNode(hasText(text(R.string.settings_sky_on))).performScrollTo().assertIsOff()
    }

    @Test
    fun `not to find the place is offered with the sky on`() {
        val chosen = mutableListOf<SkyPlaceMode>()
        show {
            AppearanceSettingsContent(AppThemeMode.DARK, STILL.copy(skyOn = true, skyPlaceMode = SkyPlaceMode.ONCE), SkySearch(), AppearanceSettingsActions(onPlace = { chosen += it }))
        }
        tap(text(R.string.settings_sky_place))
        compose.onNodeWithText(text(R.string.settings_sky_place_off)).performClick()
        assertEquals(listOf(SkyPlaceMode.OFF), chosen)
    }

    @Test
    fun `a refused key and unsent changes come first`() {
        val done = mutableListOf<String>()
        show {
            ServerSettingsContent(
                "podcasts.example.com", ServerStatus("3 changes", false), false, true,
                listOf(DeadLetterUi(4, "saved", "Night", "HTTP_400", retryable = true)), ServerSettingsUiState(ServerSettings(30, "Europe/Moscow")),
                {}, { done += "sign" }, { done += "retry $it" }, { done += "discard $it" }, {}, {},
            )
        }
        tap(text(R.string.sync_sign_in_again))
        tap(text(R.string.sync_retry))
        tap(text(R.string.sync_discard))
        assertEquals(listOf("sign", "retry 4", "discard 4"), done)
        // A sync cannot help while the key is refused.
        compose.onNodeWithText(text(R.string.settings_sync_now)).assertDoesNotExist()
        compose.onNodeWithText("Moscow").assertExists()
    }

    @Test
    fun `quick marks are for a head unit and a mark needs the log on`() {
        val marks = mutableListOf<String>()
        show { DiagnosticsSettingsContent(false, emptyList(), true, true, "0 B", null, false, DiagnosticsSettingsActions(onMark = { marks += it })) }
        tap(text(R.string.control_journal_preset_wheel_next))
        assertEquals(1, marks.size)
        compose.onNodeWithText(text(R.string.control_journal_mark)).assertIsNotEnabled()
    }

    @Test
    fun `a zone is named by its city`() {
        assertEquals("Moscow", zoneCity("Europe/Moscow", Locale.ENGLISH))
        assertEquals("Москва", zoneCity("Europe/Moscow", Locale.forLanguageTag("ru")))
        assertEquals("Nowhere Land", zoneCity("Mars/Nowhere_Land", Locale.ENGLISH))
    }

    @Test
    fun `every page returns to the one that opened it`() {
        SettingsSubpage.entries.forEach { page -> page.parent?.let { assertEquals(page.section, it.section) } }
        assertTrue("a page and a section never share a name", SettingsSubpage.entries.none { page -> SettingsSection.entries.any { it.name == page.name } })
    }

    private fun text(id: Int) = org.robolectric.RuntimeEnvironment.getApplication().getString(id)
}

/** The one theme whose thumb never moves: with the others the test clock would never rest. */
private val STILL = DisplayPreferencesState(palette = ru.e1173.nookast.designsystem.ThemePalette.AUTUMN)
