package ru.e1173.nookast.ui

import android.content.res.Resources
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import ru.e1173.nookast.R
import ru.e1173.nookast.designsystem.LocalLargeRows
import ru.e1173.nookast.designsystem.LocalNookastColors
import ru.e1173.nookast.designsystem.NewYearMode
import ru.e1173.nookast.designsystem.NookChoice
import ru.e1173.nookast.designsystem.NookChoiceMenu
import ru.e1173.nookast.designsystem.NookChoiceRow
import ru.e1173.nookast.designsystem.NookChoiceValue
import ru.e1173.nookast.designsystem.NookNavRow
import ru.e1173.nookast.designsystem.NookSettingsFooter
import ru.e1173.nookast.designsystem.NookSettingsGroup
import ru.e1173.nookast.designsystem.NookShapes
import ru.e1173.nookast.designsystem.NookSpacing
import ru.e1173.nookast.designsystem.NookSwitchRow
import ru.e1173.nookast.designsystem.NookThemePicker
import ru.e1173.nookast.designsystem.NookWordSegments
import ru.e1173.nookast.designsystem.SkyMood
import ru.e1173.nookast.designsystem.ThemePalette
import ru.e1173.nookast.designsystem.connection.ConnectionStories
import ru.e1173.nookast.designsystem.connection.NookStoryRow
import ru.e1173.nookast.designsystem.connection.NookStoryScene
import ru.e1173.nookast.designsystem.connection.SceneLabels
import ru.e1173.nookast.preferences.AppPreferencesViewModel
import ru.e1173.nookast.preferences.AppThemeMode
import ru.e1173.nookast.preferences.DEFAULT_SKY_EVENING_UNTIL_MINUTES
import ru.e1173.nookast.preferences.DEFAULT_SKY_MORNING_FROM_MINUTES
import ru.e1173.nookast.preferences.DisplayPreferencesState
import ru.e1173.nookast.preferences.SkyLocator
import ru.e1173.nookast.preferences.SkyPlaceMode

/** What the listener changes in [AppearanceSettingsContent]. */
internal class AppearanceSettingsActions(
    val onThemeMode: (AppThemeMode) -> Unit = {},
    val onPalette: (ThemePalette) -> Unit = {},
    val onDelivery: () -> Unit = {},
    val onArtworkTint: (Boolean) -> Unit = {},
    val onSky: (Boolean) -> Unit = {},
    val onSkyMood: (SkyMood, Boolean) -> Unit = { _, _ -> },
    val onSkyClock: (SkyMood, Int?) -> Unit = { _, _ -> },
    val onPlace: (SkyPlaceMode) -> Unit = {},
    val onNewYear: (NewYearMode) -> Unit = {},
)

/** The search for the place: under way, or why there is none. */
internal data class SkySearch(val locating: Boolean = false, val problem: Int? = null)

/** Settings → Appearance (DEC-105): the theme, the player and the sky of the dark theme. */
@Composable
internal fun AppearanceSettings(themeMode: AppThemeMode, onThemeMode: (AppThemeMode) -> Unit, onOpen: (SettingsSubpage) -> Unit) {
    val preferences: AppPreferencesViewModel = viewModel()
    val display by preferences.state.collectAsStateWithLifecycle()
    val (search, choosePlace) = rememberSkyPlaceChoice(preferences, display)
    AppearanceSettingsContent(
        themeMode = themeMode,
        display = display,
        search = search,
        actions = AppearanceSettingsActions(
            onThemeMode = onThemeMode,
            onPalette = preferences::setPalette,
            onDelivery = { onOpen(SettingsSubpage.DELIVERY) },
            onArtworkTint = preferences::setArtworkTint,
            onSky = { on ->
                when {
                    !on -> preferences.setSkyOn(false)
                    display.skyPlace != null -> preferences.setSkyOn(true)
                    // The sun needs a place: the switch asks for it, and refused it stays off.
                    else -> choosePlace(display.skyPlaceMode.takeIf { it != SkyPlaceMode.OFF } ?: SkyPlaceMode.ONCE)
                }
            },
            onSkyMood = preferences::setSkyMood,
            onSkyClock = preferences::setSkyClock,
            onPlace = choosePlace,
            onNewYear = preferences::setNewYearMode,
        ),
    )
}

/**
 * Where the sky's sun is worked out (user, 2.11.2026): once, or by itself now and then. Choosing asks Android
 * for the approximate location first; refused, the sky stays off.
 */
@Composable
private fun rememberSkyPlaceChoice(preferences: AppPreferencesViewModel, display: DisplayPreferencesState): Pair<SkySearch, (SkyPlaceMode) -> Unit> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var search by remember { mutableStateOf(SkySearch()) }
    var pending by rememberSaveable { mutableStateOf(SkyPlaceMode.OFF) }
    val use = { mode: SkyPlaceMode ->
        preferences.setSkyPlaceMode(mode)
        preferences.setSkyOn(true)
    }
    val locate = {
        scope.launch {
            search = SkySearch(locating = true)
            val place = SkyLocator.locate(context)
            search = SkySearch(problem = if (place == null) R.string.settings_sky_place_failed else null)
            if (place != null) preferences.setSkyPlace(place)
        }
        Unit
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results.values.any { it }) {
            use(pending)
            locate()
        } else {
            // A place found earlier still serves: only its refresh was refused.
            if (display.skyPlace == null) preferences.setSkyPlaceMode(SkyPlaceMode.OFF)
            search = SkySearch(problem = R.string.settings_sky_place_denied)
        }
    }
    val choose = { mode: SkyPlaceMode ->
        search = SkySearch()
        when {
            mode == SkyPlaceMode.OFF -> preferences.setSkyPlaceMode(mode)
            SkyLocator.hasPermission(context) -> {
                use(mode)
                if (display.skyPlace == null || mode == SkyPlaceMode.ONCE) locate()
            }
            else -> {
                pending = mode
                permission.launch(SkyLocator.PERMISSIONS)
            }
        }
    }
    return search to choose
}

@Composable
internal fun AppearanceSettingsContent(themeMode: AppThemeMode, display: DisplayPreferencesState, search: SkySearch, actions: AppearanceSettingsActions) {
    val large = LocalLargeRows.current
    NookSettingsGroup(label = stringResource(R.string.theme_mode)) {
        Column {
            NookWordSegments(
                words = AppThemeMode.entries.map { stringResource(it.labelResource()) },
                selectedIndex = themeMode.ordinal,
                onSelect = { actions.onThemeMode(AppThemeMode.entries[it]) },
                modifier = Modifier.padding(horizontal = NookSpacing.m, vertical = NookSpacing.s),
                scale = if (large) LARGE_SEGMENTS else 1f,
            )
            NookThemePicker(
                selected = display.palette,
                onSelect = actions.onPalette,
                modifier = Modifier.padding(start = NookSpacing.m, end = NookSpacing.m, top = NookSpacing.xs, bottom = NookSpacing.m),
                scale = if (large) LARGE_CIRCLES else 1f,
            )
        }
    }
    NookSettingsGroup(label = stringResource(R.string.settings_player_group)) {
        NookNavRow(
            title = stringResource(R.string.settings_connection_story),
            onClick = actions.onDelivery,
            description = stringResource(R.string.settings_connection_story_help),
            picture = { NookStoryScene(ConnectionStories.byId(display.connectionStory), Modifier.width(72.dp)) },
        )
        NookSwitchRow(
            stringResource(R.string.settings_artwork_tint),
            display.artworkTint,
            actions.onArtworkTint,
            description = stringResource(R.string.settings_artwork_tint_help),
        )
    }
    SkySettings(display, search, actions)
    NookSettingsGroup(footer = stringResource(R.string.settings_new_year_footer)) {
        NookChoiceRow(
            title = stringResource(R.string.settings_new_year),
            choices = listOf(
                NookChoice(NewYearMode.DATES, stringResource(R.string.settings_new_year_dates)),
                NookChoice(NewYearMode.ALWAYS, stringResource(R.string.settings_new_year_always)),
                NookChoice(NewYearMode.OFF, stringResource(R.string.settings_new_year_off)),
            ),
            selected = display.newYearMode,
            onChoose = actions.onNewYear,
            description = stringResource(R.string.settings_new_year_help),
        )
    }
}

@Composable
private fun SkySettings(display: DisplayPreferencesState, search: SkySearch, actions: AppearanceSettingsActions) {
    NookSettingsGroup(
        label = stringResource(R.string.settings_immersion),
        footer = if (display.skyOn) stringResource(R.string.settings_sky_place_footer) else null,
    ) {
        NookSwitchRow(
            stringResource(R.string.settings_sky_on),
            display.skyOn,
            actions.onSky,
            description = stringResource(R.string.settings_sky_on_help),
        )
        if (display.skyOn) {
            SkyClockRow(
                title = stringResource(R.string.settings_sky_morning),
                on = display.skyMorning,
                onChange = { actions.onSkyMood(SkyMood.MORNING, it) },
                line = display.skyMorningFromMinutes?.let { stringResource(R.string.settings_sky_morning_from, clockLabel(it)) }
                    ?: stringResource(R.string.settings_sky_morning_by_sun),
                choices = SKY_MORNING_CHOICES,
                selected = display.skyMorningFromMinutes,
                recommended = DEFAULT_SKY_MORNING_FROM_MINUTES,
                onChoose = { actions.onSkyClock(SkyMood.MORNING, it) },
            )
            SkyClockRow(
                title = stringResource(R.string.settings_sky_evening),
                on = display.skyEvening,
                onChange = { actions.onSkyMood(SkyMood.EVENING, it) },
                line = display.skyEveningUntilMinutes?.let { stringResource(R.string.settings_sky_evening_until, clockLabel(it)) }
                    ?: stringResource(R.string.settings_sky_evening_by_sun),
                choices = SKY_EVENING_CHOICES,
                selected = display.skyEveningUntilMinutes,
                recommended = DEFAULT_SKY_EVENING_UNTIL_MINUTES,
                onChoose = { actions.onSkyClock(SkyMood.EVENING, it) },
            )
            NookSwitchRow(
                stringResource(R.string.settings_sky_white_nights),
                display.skyWhiteNights,
                { actions.onSkyMood(SkyMood.WHITE_NIGHT, it) },
                description = stringResource(R.string.settings_sky_white_nights_help),
            )
            val place = display.skyPlace
            NookChoiceRow(
                title = stringResource(R.string.settings_sky_place),
                choices = listOf(
                    NookChoice(SkyPlaceMode.ONCE, stringResource(R.string.settings_sky_place_once)),
                    NookChoice(SkyPlaceMode.AUTO, stringResource(R.string.settings_sky_place_auto)),
                    // Forgets the place, and the sky goes with it.
                    NookChoice(SkyPlaceMode.OFF, stringResource(R.string.settings_sky_place_off), dividerBefore = true),
                ),
                selected = display.skyPlaceMode,
                onChoose = actions.onPlace,
                description = when {
                    search.locating -> stringResource(R.string.settings_sky_place_locating)
                    search.problem != null -> stringResource(search.problem)
                    place != null -> stringResource(R.string.settings_sky_place_known, dayLabel(place.fixedAtEpochMs))
                    else -> stringResource(R.string.settings_sky_place_unknown)
                },
                descriptionColor = if (search.problem != null) MaterialTheme.colorScheme.error else LocalNookastColors.current.textSecondary,
                enabled = !search.locating,
            )
        }
    }
    // Refused at the switch: the rows that would say it are not there.
    if (!display.skyOn && search.problem != null) NookSettingsFooter(stringResource(search.problem), error = true)
}

/** A sky with its switch and, under the title, the clock that lengthens it into the dark (user, 14.11.2026). */
@Composable
private fun SkyClockRow(
    title: String,
    on: Boolean,
    onChange: (Boolean) -> Unit,
    line: String,
    choices: List<Int?>,
    selected: Int?,
    recommended: Int,
    onChoose: (Int?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val bySun = stringResource(R.string.settings_sky_by_sun)
    NookSwitchRow(title, on, onChange, under = if (!on) null else {
        {
            Box {
                Box(
                    Modifier.touchOverText().clip(NookShapes.xs).clickable(role = Role.Button) { open = true }.heightIn(min = 36.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { NookChoiceValue(line, small = true) }
                NookChoiceMenu(
                    open = open,
                    onDismiss = { open = false },
                    choices = choices.map { minutes ->
                        val label = minutes?.let(::clockLabel) ?: bySun
                        NookChoice(minutes, if (minutes == recommended) stringResource(R.string.settings_sky_recommended, label) else label)
                    },
                    selected = selected,
                    onChoose = onChoose,
                )
            }
        }
    })
}

/** The place for the finger is taller than the line it lies on: the row keeps the height of two lines of text. */
private fun Modifier.touchOverText() = layout { measurable, constraints ->
    val over = 9.dp.roundToPx()
    val line = measurable.measure(constraints)
    layout(line.width, (line.height - 2 * over).coerceAtLeast(0)) { line.placeRelative(0, -over) }
}

/** Settings → Appearance → Delivery picture (DEC-069, DEC-105): the story the source card draws its scheme with. */
@Composable
internal fun DeliverySettings() {
    val preferences: AppPreferencesViewModel = viewModel()
    val display by preferences.state.collectAsStateWithLifecycle()
    DeliverySettingsContent(display.connectionStory, preferences::setConnectionStory)
}

@Composable
internal fun DeliverySettingsContent(storyId: String, onChoose: (String) -> Unit) {
    val chosen = ConnectionStories.byId(storyId)
    val labels = LocalResources.current.sampleSceneLabels()
    NookSettingsFooter(stringResource(R.string.settings_connection_story_intro))
    NookSettingsGroup(Modifier.padding(top = NookSpacing.s).selectableGroup()) {
        Column { ConnectionStories.all.forEach { story -> NookStoryRow(story, story == chosen, labels, { onChoose(story.id) }) } }
    }
}

/** The words of a calm moment on the sample scene. */
private fun Resources.sampleSceneLabels() = SceneLabels(
    topLeft = getString(R.string.src_scene_internet, SAMPLE_PING_MS),
    topLeftBad = false,
    topLeftWide = false,
    topRight = getString(R.string.src_scene_checked, getString(R.string.src_ago_minutes, SAMPLE_CHECKED_MINUTES)),
    bottom = listOf(getQuantityString(R.plurals.src_speed_times, SAMPLE_SPEED, SAMPLE_SPEED)),
    bottomMuted = false,
    vesselValue = getString(R.string.src_runway_minutes, SAMPLE_RUNWAY_MINUTES),
    vesselCaption = getString(R.string.src_vessel_buffer),
)

@Composable
private fun dayLabel(epochMs: Long): String = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("d MMMM", LocalConfiguration.current.locales[0]))

private fun clockLabel(minutes: Int): String = "%d:%02d".format((minutes / 60) % 24, minutes % 60)

private fun AppThemeMode.labelResource(): Int = when (this) {
    AppThemeMode.SYSTEM -> R.string.theme_system
    AppThemeMode.LIGHT -> R.string.theme_light
    AppThemeMode.DARK -> R.string.theme_dark
}

/** The morning's start: an earlier hour than the dawn of a dark season, or by the sun alone (null). */
private val SKY_MORNING_CHOICES: List<Int?> = listOf(null, 4 * 60, 5 * 60, 5 * 60 + 30, 6 * 60, 6 * 60 + 30, 7 * 60, 8 * 60)

/** The evening's end: a later hour than the dusk of a dark season, or by the sun alone (null). */
private val SKY_EVENING_CHOICES: List<Int?> = listOf(null, 20 * 60, 21 * 60, 22 * 60, 22 * 60 + 30, 23 * 60, 23 * 60 + 30, 24 * 60)

private const val LARGE_SEGMENTS = 1.25f
private const val LARGE_CIRCLES = 1.25f
private const val SAMPLE_PING_MS = 41
private const val SAMPLE_CHECKED_MINUTES = 2
private const val SAMPLE_SPEED = 14
private const val SAMPLE_RUNWAY_MINUTES = 14
