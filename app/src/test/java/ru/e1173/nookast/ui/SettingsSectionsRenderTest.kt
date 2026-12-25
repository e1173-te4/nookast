package ru.e1173.nookast.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import ru.e1173.nookast.data.remote.ServerSettings
import ru.e1173.nookast.designsystem.LocalLargeRows
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.ThemePalette
import ru.e1173.nookast.offline.RemovableDownloads
import ru.e1173.nookast.player.PodcastSettingsUi
import ru.e1173.nookast.player.PodcastSkip
import ru.e1173.nookast.player.QueueInsertionPosition
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.preferences.DisplayPreferencesState
import ru.e1173.nookast.preferences.SkyPlace
import ru.e1173.nookast.preferences.SkyPlaceMode
import ru.e1173.nookast.ui.theme.NookastTheme

/**
 * Renders for the eye, not a check (DEC-012: no baselines): every settings section of DEC-105 with sample data,
 * to compare with the approved frames before an emulator run. Runs only with NOOKAST_RENDER_DIR set.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class SettingsSectionsRenderTest {
    @get:Rule
    val compose = createComposeRule()

    private var shown by mutableStateOf("root")
    private var dark by mutableStateOf(true)

    private val server = ServerSettingsUiState(ServerSettings(30, "Europe/Moscow"))
    private val display = DisplayPreferencesState(
        skyOn = true,
        skyPlaceMode = SkyPlaceMode.ONCE,
        skyPlace = SkyPlace.rough(55.7, 37.6, 1_765_000_000_000L),
    )

    @Composable
    private fun Page(name: String) = when (name) {
        "root" -> PhoneSettingsSectionList(touchTarget = 48.dp, onBack = {}, onSectionSelected = {}, showBack = false, showTitle = false)
        "play" -> PlaybackSettingsContent(10, 30, 30, server, {}, {}, {}, {}, {})
        "lists" -> ListsSettingsContent(PlayerSettings(playbackStartQueuePosition = QueueInsertionPosition.LAST), 23, 4, "Не буду слушать", ListsSettingsActions())
        "mem" -> DownloadsSettingsContent(
            PlayerSettings(prefetchOnMobile = true, deletePlayedDownloads = true),
            1_288_490_188L, 48_000_000L, false, RemovableDownloads(12, 1_200_000_000L, true), DownloadsSettingsActions(),
        )
        "look" -> AppearanceSettingsContent(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT, display, SkySearch(), AppearanceSettingsActions())
        "mail" -> DeliverySettingsContent("cosmos") {}
        "srv" -> ServerPage(false)
        "srvbad" -> ServerPage(true)
        "zone" -> TimezoneSettingsContent(server, "Europe/Berlin", {}, {})
        "about" -> {
            NookGroupOfUpdates()
            AboutLinks {}
        }
        "diag" -> DiagnosticsSettingsContent(false, listOf("podcasts.example.com: доступен, 41 мс"), true, false, "128 КБ", null, false, DiagnosticsSettingsActions())
        "diagcar" -> DiagnosticsSettingsContent(false, emptyList(), true, true, "128 КБ", null, false, DiagnosticsSettingsActions())
        else -> Column(Modifier.padding(horizontal = 20.dp)) {
            PodcastSettingsContent(
                PodcastSettingsUi(volumeDb = 3, skip = PodcastSkip(30, 0), inInbox = true),
                "Ночной эфир", false, 1f, {}, {}, {}, PodcastActions({}, {}, {}),
            )
        }
    }

    @Composable
    private fun NookGroupOfUpdates() = ru.e1173.nookast.designsystem.NookSettingsGroup {
        UpdateStatusRows("Нукаст 1.2.10", ru.e1173.nookast.update.UpdateState(lastCheckMs = 1_766_000_000_000L)) {}
        UpdateModeRow(ru.e1173.nookast.update.UpdateMode.AUTOMATIC) {}
    }

    @Composable
    private fun ServerPage(bad: Boolean) = ServerSettingsContent(
        "podcasts.example.com",
        if (bad) ServerStatus("3 изменения ждут отправки", false) else ServerStatus("Всё отправлено", true),
        false, bad, emptyList(), server, {}, {}, {}, {}, {}, {},
    )

    private fun render(profile: String, qualifiers: String, large: Boolean) {
        val root = System.getenv("NOOKAST_RENDER_DIR")
        assumeTrue("NOOKAST_RENDER_DIR is not set", !root.isNullOrBlank())
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(if (large) 1.25f else 1f)
        // The chosen theme's thumb and story move for ever, so the clock goes by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            key(shown, dark) {
                NookastTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT, ThemePalette.SIGNATURE) {
                    CompositionLocalProvider(LocalLargeRows provides large) {
                        Column(
                            Modifier.testTag("page").fillMaxWidth().background(LocalNookastColors.current.background).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) { Page(shown) }
                    }
                }
            }
        }
        val pages = listOf("root", "play", "lists", "mem", "look", "mail", "srv", "srvbad", "zone", "about", if (large) "diagcar" else "diag", "pod")
        pages.forEach { page ->
            listOf(true, false).forEach { night ->
                compose.runOnUiThread {
                    shown = page
                    dark = night
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                }
                compose.mainClock.advanceTimeByFrame()
                compose.mainClock.advanceTimeBy(600)
                compose.waitForIdle()
                val bitmap = compose.onNodeWithTag("page").captureToImage().asAndroidBitmap()
                val file = File(root, "$profile/$page-${if (night) "dark" else "light"}.png").apply { parentFile?.mkdirs() }
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    @Test
    fun phone() = render("phone", "ru-w346dp-h1500dp-xhdpi", false)

    @Test
    fun car() = render("car", "ru-w660dp-h1700dp-hdpi", true)
}
