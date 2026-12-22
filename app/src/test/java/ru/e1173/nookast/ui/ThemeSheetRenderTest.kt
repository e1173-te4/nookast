package ru.e1173.nookast.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.LocalSkyState
import ru.e1173.nookast.designsystem.NookButton
import ru.e1173.nookast.designsystem.NookButtonVariant
import ru.e1173.nookast.designsystem.NookHeaderDisc
import ru.e1173.nookast.designsystem.NookIcons
import ru.e1173.nookast.designsystem.NookPlayPauseButton
import ru.e1173.nookast.designsystem.NookType
import ru.e1173.nookast.designsystem.SkyMood
import ru.e1173.nookast.designsystem.SkyState
import ru.e1173.nookast.designsystem.ThemePalette
import ru.e1173.nookast.designsystem.skyOverlay
import ru.e1173.nookast.designsystem.underSky
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.ui.theme.NookastTheme

/**
 * Renders for the eye, not a check (DEC-012: no baselines): every theme's accents and settings tiles
 * under a pinned sky. An emulator takes the sky from the clock and the season, so two shots of one
 * theme differed (BL-031). Runs only with NOOKAST_RENDER_DIR set; see docs/SCREENSHOTS.md.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class ThemeSheetRenderTest {
    @get:Rule
    val compose = createComposeRule()

    private var palette by mutableStateOf(ThemePalette.SIGNATURE)
    private var dark by mutableStateOf(false)
    private var sky by mutableStateOf(SkyState.None)

    private fun render(profile: String, qualifiers: String, fontScale: Float) {
        val root = System.getenv("NOOKAST_RENDER_DIR")
        assumeTrue("NOOKAST_RENDER_DIR is not set", !root.isNullOrBlank())
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            androidx.compose.runtime.key(palette, dark) {
                NookastTheme(if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT, palette) {
                    CompositionLocalProvider(
                        LocalNookastColors provides LocalNookastColors.current.underSky(sky),
                        LocalSkyState provides sky,
                    ) { Sheet() }
                }
            }
        }
        val skies = listOf("night" to SkyState.None, "morning" to SkyState(SkyMood.MORNING, 1f), "evening" to SkyState(SkyMood.EVENING, 1f), "white" to SkyState(SkyMood.WHITE_NIGHT, 1f))
        ThemePalette.entries.forEach { theme ->
            (listOf(Triple("day", false, SkyState.None)) + skies.map { Triple(it.first, true, it.second) }).forEach { (name, isDark, state) ->
                palette = theme
                dark = isDark
                sky = state
                compose.waitForIdle()
                val bitmap = compose.onNodeWithTag("sheet").captureToImage().asAndroidBitmap()
                val file = File(root, "$profile/${theme.name.lowercase()}-$name.png").apply { parentFile?.mkdirs() }
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    @Composable
    private fun Sheet() {
        val colors = LocalNookastColors.current
        Box(Modifier.testTag("sheet").fillMaxSize().then(skyOverlay()).background(colors.background)) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    NookHeaderDisc(NookIcons.ChevronLeft, "", {})
                    Text(palette.name, style = NookType.sectionTitle, color = colors.accentText)
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    NookButton("Subscribe", {})
                    NookButton("Queue", {}, variant = NookButtonVariant.Tonal)
                    NookPlayPauseButton(playing = false, buffering = false, enabled = true, contentDescription = "", onClick = {})
                }
                PhoneSettingsSectionList(touchTarget = 48.dp, onBack = {}, onSectionSelected = {}, showBack = false, showTitle = false)
            }
        }
    }

    @Test
    fun phone() = render("phone", "en-w346dp-h560dp-xhdpi", 1f)

    @Test
    fun fold() = render("fold", "ru-w707dp-h560dp-xhdpi", 1f)

    @Test
    fun large() = render("large", "ru-w720dp-h620dp-hdpi", 1.25f)
}
