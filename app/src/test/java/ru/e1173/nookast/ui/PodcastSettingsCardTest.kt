package ru.e1173.nookast.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.designsystem.DockBoost
import ru.e1173.nookast.designsystem.DockDownloadState
import ru.e1173.nookast.designsystem.NookActionDock
import ru.e1173.nookast.player.PodcastSettingsUi
import ru.e1173.nookast.player.PodcastSkip
import java.util.Locale

/** DEC-083: the podcast settings card and the boost chip. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w420dp-h2000dp-440dpi", application = android.app.Application::class)
class PodcastSettingsCardTest {
    @get:Rule
    val compose = createComposeRule()

    private var ui by mutableStateOf(PodcastSettingsUi())
    private var language by mutableStateOf("en")
    private var fontScale by mutableStateOf(1f)
    private var width by mutableStateOf(360)
    private var unsubscribed = 0

    private fun showCard() = compose.setContent {
        val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag(language)) }
        val context = LocalContext.current.createConfigurationContext(configuration)
        CompositionLocalProvider(
            LocalConfiguration provides configuration,
            LocalContext provides context,
            androidx.compose.ui.platform.LocalResources provides context.resources,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            // The card's insets: 10 dp from the screen and 25 dp inside.
            Column(Modifier.width((width - 70).dp)) {
                PodcastSettingsContent(
                    ui = ui,
                    podcastName = "Russia Goes Clubbing",
                    ownDownloads = false,
                    scale = 1f,
                    onVolume = { ui = ui.copy(volumeDb = it) },
                    onSkip = { ui = ui.copy(skip = it) },
                    onInInbox = { ui = ui.copy(inInbox = it) },
                    onDeviceDownloads = {},
                    actions = PodcastActions({}, {}, { unsubscribed++ }),
                )
            }
        }
    }

    @Test
    fun `no text is cut in either language on a narrow phone with large type`() {
        ui = PodcastSettingsUi(volumeDb = 30, skip = PodcastSkip(95, 595), inInbox = true)
        showCard()
        for (lang in listOf("en", "ru")) for (font in listOf(1f, 1.3f)) for (screen in listOf(320, 360)) {
            language = lang
            fontScale = font
            width = screen
            compose.waitForIdle()
            val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(texts.size >= 10)
            for (node in texts) {
                val layouts = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                layouts.forEach {
                    // A pixel of rounding is not a cut text; an ellipsis is.
                    val cut = (0 until it.lineCount).any { line -> it.getLineRight(line) - it.getLineLeft(line) > it.size.width + 1.5f } ||
                        it.multiParagraph.height > it.size.height + 1.5f ||
                        (0 until it.lineCount).any(it::isLineEllipsized)
                    assertFalse("$lang $font $screen: ${it.layoutInput.text}", cut)
                }
            }
        }
    }

    @Test
    fun `the buttons step the skips and stop at nothing`() {
        showCard()
        compose.onNodeWithContentDescription("Skip at start: less").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Skip at start: more").performClick()
        compose.onNodeWithContentDescription("Skip at start: more").performClick()
        compose.onNodeWithContentDescription("Skip at end: more").performClick()
        compose.runOnIdle { assertEquals(PodcastSkip(10, 5), ui.skip) }
        compose.onNodeWithText("10 s").assertExists()
    }

    @Test
    fun `unsubscribing asks first`() {
        showCard()
        compose.onNodeWithText("Unsubscribe").performClick()
        compose.runOnIdle { assertEquals(0, unsubscribed) }
        compose.onAllNodes(hasText("Unsubscribe") and hasClickAction()).filterToOne(hasAnyAncestor(isDialog())).performClick()
        compose.runOnIdle { assertEquals(1, unsubscribed) }
    }

    @Test
    fun `the dock says the boost, opens it and steps back`() {
        var db by mutableStateOf(0)
        var expanded by mutableStateOf(false)
        compose.setContent {
            NookActionDock(
                downloadState = DockDownloadState.IDLE, downloadProgress = null, downloadLabel = "Download · 144 MB", downloadEnabled = true,
                playedLabel = "Played", played = false, onDownload = {}, onPlayed = {},
                boost = DockBoost(db, 30, if (db == 0) "Off" else "+$db dB", "Volume boost", expanded, { expanded = it }, { db = it }, "Adjust", "Back"),
                modifier = Modifier.width(290.dp),
            )
        }
        compose.onNodeWithContentDescription("Volume boost").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off")).performClick()
        compose.onNodeWithContentDescription("Back").assertExists()
        compose.onNodeWithContentDescription("Played").assertDoesNotExist()
        val slider = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        // The slider opens under the finger: a second tap there must not jump the volume.
        slider.performClick()
        compose.runOnIdle { assertEquals(0, db) }
        slider.performTouchInput { swipeRight(centerX, centerX + width / 3f) }
        compose.runOnIdle { assertTrue("$db", db in 5..15) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
        compose.runOnIdle {
            assertEquals(6, db)
            expanded = false
        }
        compose.onNodeWithContentDescription("Volume boost").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "+6 dB"))
        compose.onNodeWithContentDescription("Played").assertExists()
        compose.onNodeWithContentDescription("Download · 144 MB").assertExists()
    }

    @Test
    fun `the inbox switch is there only with an answer and turns over`() {
        showCard()
        compose.onAllNodes(androidx.compose.ui.test.hasText("Show in Inbox")).assertCountEquals(0)
        ui = ui.copy(inInbox = true)
        compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.hasText("Show in Inbox")).assertIsOn().performClick()
        assertEquals(false, ui.inInbox)
    }
}
