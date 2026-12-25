package ru.e1173.nookast.preferences

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK;

    companion object {
        fun fromStoredValue(value: String?): AppThemeMode =
            entries.firstOrNull { it.name == value } ?: SYSTEM
    }
}

enum class InterfaceProfile {
    AUTO,
    STANDARD,
    LARGE,
    JAECOO_J7;

    companion object {
        fun fromStoredValue(value: String?): InterfaceProfile =
            entries.firstOrNull { it.name == value } ?: AUTO
    }
}

enum class PodcastSortMode {
    UPDATED,
    TITLE;

    companion object {
        fun fromStoredValue(value: String?): PodcastSortMode =
            entries.firstOrNull { it.name == value } ?: UPDATED
    }
}

enum class PodcastViewMode {
    GRID,
    LIST;

    companion object {
        fun fromStoredValue(value: String?): PodcastViewMode =
            entries.firstOrNull { it.name == value } ?: GRID
    }
}

/** The recommended clock of the skies (user, 14.11.2026): the morning from 6:00, the evening until 23:00. */
const val DEFAULT_SKY_MORNING_FROM_MINUTES = 6 * 60
const val DEFAULT_SKY_EVENING_UNTIL_MINUTES = 23 * 60

data class DisplayPreferencesState(
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val palette: ru.e1173.nookast.designsystem.ThemePalette = ru.e1173.nookast.designsystem.ThemePalette.SIGNATURE,
    val podcastSortMode: PodcastSortMode = PodcastSortMode.UPDATED,
    val podcastViewMode: PodcastViewMode = PodcastViewMode.GRID,
    val collapsedPodcastDescriptions: Set<Int> = emptySet(),
    val hidePlayedPodcastIds: Set<Int> = emptySet(),
    /** Smart playlists that hide played episodes, as podcast pages do (user, 29.10.2026). */
    val hidePlayedPlaylistIds: Set<Int> = emptySet(),
    /** How many of the newest episodes the Feed shows (user: 23 by default). */
    val feedEpisodeCount: Int = ru.e1173.nookast.data.remote.DEFAULT_FEED_EPISODE_COUNT,
    /** The Feed's «Inbox | All» on PinePods 0.9.3 (BL-070); older servers have only «All». */
    val feedShowsAll: Boolean = false,
    /** Smart playlists the user hid from the Dashboard (Settings, user 27.10.2026). */
    val hiddenDashboardPlaylists: Set<Int> = emptySet(),
    /** Rows or tiles for the Feed and smart playlists (user, 27.10.2026). */
    val episodeListViewMode: PodcastViewMode = PodcastViewMode.LIST,
    /** Now Playing washed with the cover colours (user trial 27.10.2026, switchable in Settings). */
    val artworkTint: Boolean = true,
    /** Sunrise and sunset in the background at all (DEC-105); off keeps what is chosen under it. */
    val skyOn: Boolean = false,
    /** «Immersion» (user, 29.10.2026): the morning, white-night and evening skies, each on its own. */
    val skyMorning: Boolean = true,
    val skyWhiteNights: Boolean = true,
    val skyEvening: Boolean = true,
    /** The clock lengthening the morning and the evening into the dark (minutes of the day; null: by the sun only). */
    val skyMorningFromMinutes: Int? = DEFAULT_SKY_MORNING_FROM_MINUTES,
    val skyEveningUntilMinutes: Int? = DEFAULT_SKY_EVENING_UNTIL_MINUTES,
    /** The story of the connection scheme (DEC-069): Settings → Appearance → «Delivery picture». */
    val connectionStory: String = "cosmos",
    /** The scheme's first-open hint was closed: never shown again. */
    val sourceIntroSeen: Boolean = false,
    /** Where the sky's sun is worked out (user, 2.11.2026): no place until the user lets the app read it. */
    val skyPlaceMode: SkyPlaceMode = SkyPlaceMode.OFF,
    val skyPlace: SkyPlace? = null,
    /** New Year cover cap and snow (DEC-018): by dates, always (to try it) or off. */
    val newYearMode: ru.e1173.nookast.designsystem.NewYearMode = ru.e1173.nookast.designsystem.NewYearMode.DATES,
)

/**
 * How the sky learns where it is (user, 2.11.2026): not at all (the default: no city is assumed and
 * the skies stay off), once on request, or again by itself now and then (a trip to another city).
 */
enum class SkyPlaceMode {
    OFF,
    ONCE,
    AUTO;

    companion object {
        fun fromStoredValue(value: String?): SkyPlaceMode = entries.firstOrNull { it.name == value } ?: OFF
    }
}

/** A rough place for the sun: about 10 km, kept only in the app's settings and sent nowhere. */
data class SkyPlace(val latitude: Double, val longitude: Double, val fixedAtEpochMs: Long) {
    companion object {
        /** One decimal of a degree: the sun needs no more, and the settings keep no exact address. */
        fun rough(latitude: Double, longitude: Double, fixedAtEpochMs: Long) = SkyPlace(
            latitude = Math.round(latitude * 10) / 10.0,
            longitude = Math.round(longitude * 10) / 10.0,
            fixedAtEpochMs = fixedAtEpochMs,
        )
    }
}

/** A sky was on before the switch over all of them: a place to work it out from, or a way to find one, and a mood. */
internal fun hadSky(before: DisplayPreferencesState): Boolean =
    (before.skyPlace != null || before.skyPlaceMode != SkyPlaceMode.OFF) && (before.skyMorning || before.skyWhiteNights || before.skyEvening)

internal fun parsePodcastIdSet(values: Set<String>?): Set<Int> = values.orEmpty()
    .mapNotNull(String::toIntOrNull)
    .filter { it > 0 }
    .toSet()

internal fun updatePodcastIdSet(
    current: Set<Int>,
    podcastId: Int,
    included: Boolean,
): Set<Int> {
    require(podcastId > 0)
    return current.toMutableSet().apply {
        if (included) add(podcastId) else remove(podcastId)
    }
}

data class EffectiveInterfacePresentation(
    val largeControls: Boolean,
    val fontScale: Float,
    val densityScale: Float = 1f,
)

internal fun resolveInterfacePresentation(
    profile: InterfaceProfile,
    automaticLargeControls: Boolean,
    automaticFontScale: Float,
    systemFontScale: Float,
    automaticDensityScale: Float = 1f,
): EffectiveInterfacePresentation = when (profile) {
    InterfaceProfile.AUTO -> EffectiveInterfacePresentation(
        largeControls = automaticLargeControls,
        fontScale = automaticFontScale,
        densityScale = automaticDensityScale,
    )

    InterfaceProfile.STANDARD -> EffectiveInterfacePresentation(
        largeControls = false,
        fontScale = systemFontScale,
    )

    InterfaceProfile.LARGE -> EffectiveInterfacePresentation(
        largeControls = true,
        fontScale = maxOf(systemFontScale, 1.12f),
    )

    InterfaceProfile.JAECOO_J7 -> EffectiveInterfacePresentation(
        largeControls = true,
        fontScale = maxOf(systemFontScale, 1.25f),
        densityScale = 1.5f,
    )
}

private class AppDisplayPreferences(context: Context) {
    private val preferences = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    init {
        // The switch over the skies came with DEC-105: whoever had a sky keeps it.
        if (!preferences.contains(KEY_SKY_ON)) {
            val before = state
            preferences.edit { putBoolean(KEY_SKY_ON, hadSky(before)) }
        }
    }

    val state: DisplayPreferencesState
        get() = DisplayPreferencesState(
            themeMode = AppThemeMode.fromStoredValue(preferences.getString(KEY_THEME_MODE, null)),
            palette = ru.e1173.nookast.designsystem.ThemePalette.fromStoredValue(preferences.getString(KEY_PALETTE, null)),
            podcastSortMode = PodcastSortMode.fromStoredValue(
                preferences.getString(KEY_PODCAST_SORT_MODE, null),
            ),
            podcastViewMode = PodcastViewMode.fromStoredValue(
                preferences.getString(KEY_PODCAST_VIEW_MODE, null),
            ),
            collapsedPodcastDescriptions = preferences
                .getStringSet(KEY_COLLAPSED_PODCAST_DESCRIPTIONS, emptySet())
                .let(::parsePodcastIdSet),
            hidePlayedPlaylistIds = preferences
                .getStringSet(KEY_HIDE_PLAYED_PLAYLIST_IDS, emptySet())
                .let(::parsePodcastIdSet),
            hidePlayedPodcastIds = preferences
                .getStringSet(KEY_HIDE_PLAYED_PODCAST_IDS, emptySet())
                .let(::parsePodcastIdSet),
            feedEpisodeCount = preferences
                .getInt(KEY_FEED_EPISODE_COUNT, ru.e1173.nookast.data.remote.DEFAULT_FEED_EPISODE_COUNT)
                .coerceIn(ru.e1173.nookast.data.remote.MIN_FEED_EPISODE_COUNT, ru.e1173.nookast.data.remote.MAX_FEED_EPISODE_COUNT),
            feedShowsAll = preferences.getBoolean(KEY_FEED_SHOWS_ALL, false),
            hiddenDashboardPlaylists = preferences
                .getStringSet(KEY_HIDDEN_DASHBOARD_PLAYLISTS, emptySet())
                .let(::parsePodcastIdSet),
            episodeListViewMode = preferences.getString(KEY_EPISODE_LIST_VIEW_MODE, null)
                ?.let(PodcastViewMode::fromStoredValue) ?: PodcastViewMode.LIST,
            artworkTint = preferences.getBoolean(KEY_ARTWORK_TINT, true),
            skyOn = preferences.getBoolean(KEY_SKY_ON, false),
            // The one former switch is the default of all three.
            skyMorning = preferences.getBoolean(KEY_SKY_MORNING, preferences.getBoolean(KEY_SKY_MOODS, true)),
            skyWhiteNights = preferences.getBoolean(KEY_SKY_WHITE_NIGHTS, preferences.getBoolean(KEY_SKY_MOODS, true)),
            skyEvening = preferences.getBoolean(KEY_SKY_EVENING, preferences.getBoolean(KEY_SKY_MOODS, true)),
            skyMorningFromMinutes = preferences.getInt(KEY_SKY_MORNING_FROM, DEFAULT_SKY_MORNING_FROM_MINUTES).takeIf { it >= 0 },
            skyEveningUntilMinutes = preferences.getInt(KEY_SKY_EVENING_UNTIL, DEFAULT_SKY_EVENING_UNTIL_MINUTES).takeIf { it >= 0 },
            connectionStory = preferences.getString(KEY_CONNECTION_STORY, null) ?: "cosmos",
            sourceIntroSeen = preferences.getBoolean(KEY_SOURCE_INTRO_SEEN, false),
            skyPlaceMode = SkyPlaceMode.fromStoredValue(preferences.getString(KEY_SKY_PLACE_MODE, null)),
            skyPlace = if (preferences.contains(KEY_SKY_PLACE_LATITUDE) && preferences.contains(KEY_SKY_PLACE_LONGITUDE)) {
                SkyPlace(
                    latitude = preferences.getFloat(KEY_SKY_PLACE_LATITUDE, 0f).toDouble(),
                    longitude = preferences.getFloat(KEY_SKY_PLACE_LONGITUDE, 0f).toDouble(),
                    fixedAtEpochMs = preferences.getLong(KEY_SKY_PLACE_AT, 0L),
                )
            } else {
                null
            },
            newYearMode = ru.e1173.nookast.designsystem.NewYearMode.fromStoredValue(preferences.getString(KEY_NEW_YEAR_MODE, null)),
        )

    fun setThemeMode(mode: AppThemeMode) {
        preferences.edit { putString(KEY_THEME_MODE, mode.name) }
    }

    fun setPalette(palette: ru.e1173.nookast.designsystem.ThemePalette) {
        preferences.edit { putString(KEY_PALETTE, palette.name) }
    }

    fun setDashboardPlaylistHidden(playlistId: Int, hidden: Boolean) {
        val current = state.hiddenDashboardPlaylists
        val next = if (hidden) current + playlistId else current - playlistId
        preferences.edit { putStringSet(KEY_HIDDEN_DASHBOARD_PLAYLISTS, next.map(Int::toString).toSet()) }
    }

    fun setFeedEpisodeCount(count: Int) {
        preferences.edit {
            putInt(
                KEY_FEED_EPISODE_COUNT,
                count.coerceIn(ru.e1173.nookast.data.remote.MIN_FEED_EPISODE_COUNT, ru.e1173.nookast.data.remote.MAX_FEED_EPISODE_COUNT),
            )
        }
    }

    fun setPodcastSortMode(mode: PodcastSortMode) {
        preferences.edit { putString(KEY_PODCAST_SORT_MODE, mode.name) }
    }

    fun setEpisodeListViewMode(mode: PodcastViewMode) {
        preferences.edit { putString(KEY_EPISODE_LIST_VIEW_MODE, mode.name) }
    }

    fun setArtworkTint(enabled: Boolean) {
        preferences.edit { putBoolean(KEY_ARTWORK_TINT, enabled) }
    }

    /** On with no sky left under it brings all three: a switch that shows nothing would look broken. */
    fun setSkyOn(on: Boolean) {
        val empty = with(state) { !skyMorning && !skyWhiteNights && !skyEvening }
        preferences.edit {
            putBoolean(KEY_SKY_ON, on)
            if (on && empty) listOf(KEY_SKY_MORNING, KEY_SKY_WHITE_NIGHTS, KEY_SKY_EVENING).forEach { putBoolean(it, true) }
        }
    }

    fun setSkyMood(mood: ru.e1173.nookast.designsystem.SkyMood, enabled: Boolean) {
        val key = when (mood) {
            ru.e1173.nookast.designsystem.SkyMood.MORNING -> KEY_SKY_MORNING
            ru.e1173.nookast.designsystem.SkyMood.WHITE_NIGHT -> KEY_SKY_WHITE_NIGHTS
            ru.e1173.nookast.designsystem.SkyMood.EVENING -> KEY_SKY_EVENING
            ru.e1173.nookast.designsystem.SkyMood.NONE -> return
        }
        preferences.edit { putBoolean(key, enabled) }
    }

    /** The morning's start or the evening's end by the clock, in minutes of the day; null leaves it to the sun. */
    fun setSkyClock(mood: ru.e1173.nookast.designsystem.SkyMood, minutes: Int?) {
        val key = when (mood) {
            ru.e1173.nookast.designsystem.SkyMood.MORNING -> KEY_SKY_MORNING_FROM
            ru.e1173.nookast.designsystem.SkyMood.EVENING -> KEY_SKY_EVENING_UNTIL
            else -> return
        }
        preferences.edit { putInt(key, minutes ?: SKY_BY_SUN) }
    }

    fun setConnectionStory(id: String) {
        preferences.edit { putString(KEY_CONNECTION_STORY, id) }
    }

    fun setSourceIntroSeen() {
        preferences.edit { putBoolean(KEY_SOURCE_INTRO_SEEN, true) }
    }

    fun setNewYearMode(mode: ru.e1173.nookast.designsystem.NewYearMode) {
        preferences.edit { putString(KEY_NEW_YEAR_MODE, mode.name) }
    }

    /** Off forgets the place too: nothing about where the user is stays in the settings. */
    fun setSkyPlaceMode(mode: SkyPlaceMode) {
        preferences.edit {
            putString(KEY_SKY_PLACE_MODE, mode.name)
            if (mode == SkyPlaceMode.OFF) {
                remove(KEY_SKY_PLACE_LATITUDE)
                remove(KEY_SKY_PLACE_LONGITUDE)
                remove(KEY_SKY_PLACE_AT)
                putBoolean(KEY_SKY_ON, false)
            }
        }
    }

    fun setSkyPlace(place: SkyPlace) {
        preferences.edit {
            putFloat(KEY_SKY_PLACE_LATITUDE, place.latitude.toFloat())
            putFloat(KEY_SKY_PLACE_LONGITUDE, place.longitude.toFloat())
            putLong(KEY_SKY_PLACE_AT, place.fixedAtEpochMs)
        }
    }

    fun setPodcastViewMode(mode: PodcastViewMode) {
        preferences.edit { putString(KEY_PODCAST_VIEW_MODE, mode.name) }
    }

    fun setPodcastDescriptionCollapsed(podcastId: Int, collapsed: Boolean) {
        require(podcastId > 0)
        val values = updatePodcastIdSet(
            current = state.collapsedPodcastDescriptions,
            podcastId = podcastId,
            included = collapsed,
        )
        preferences.edit { putStringSet(KEY_COLLAPSED_PODCAST_DESCRIPTIONS, values.map(Int::toString).toSet()) }
    }

    fun setPodcastHidePlayed(podcastId: Int, hidePlayed: Boolean) {
        val values = updatePodcastIdSet(
            current = state.hidePlayedPodcastIds,
            podcastId = podcastId,
            included = hidePlayed,
        )
        preferences.edit { putStringSet(KEY_HIDE_PLAYED_PODCAST_IDS, values.map(Int::toString).toSet()) }
    }

    fun setPlaylistHidePlayed(playlistId: Int, hidePlayed: Boolean) {
        val values = updatePodcastIdSet(
            current = state.hidePlayedPlaylistIds,
            podcastId = playlistId,
            included = hidePlayed,
        )
        preferences.edit { putStringSet(KEY_HIDE_PLAYED_PLAYLIST_IDS, values.map(Int::toString).toSet()) }
    }

    fun setFeedShowsAll(all: Boolean) = preferences.edit { putBoolean(KEY_FEED_SHOWS_ALL, all) }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private companion object {
        const val NAME = "display_preferences"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_PALETTE = "theme_palette"
        const val KEY_FEED_EPISODE_COUNT = "feed_episode_count"
        const val KEY_FEED_SHOWS_ALL = "feed_shows_all"
        const val KEY_HIDDEN_DASHBOARD_PLAYLISTS = "hidden_dashboard_playlists"
        const val KEY_PODCAST_SORT_MODE = "podcast_sort_mode"
        const val KEY_PODCAST_VIEW_MODE = "podcast_view_mode"
        const val KEY_EPISODE_LIST_VIEW_MODE = "episode_list_view_mode"
        const val KEY_ARTWORK_TINT = "artwork_tint"
        const val KEY_SKY_ON = "sky_on"
        const val KEY_SKY_MOODS = "sky_moods"
        const val KEY_SKY_MORNING = "sky_morning"
        const val KEY_SKY_WHITE_NIGHTS = "sky_white_nights"
        const val KEY_SKY_EVENING = "sky_evening"
        const val KEY_SKY_MORNING_FROM = "sky_morning_from"
        const val KEY_SKY_EVENING_UNTIL = "sky_evening_until"
        const val KEY_CONNECTION_STORY = "connection_story"
        const val KEY_SOURCE_INTRO_SEEN = "source_intro_seen"
        private const val SKY_BY_SUN = -1
        const val KEY_SKY_PLACE_MODE = "sky_place_mode"
        const val KEY_SKY_PLACE_LATITUDE = "sky_place_latitude"
        const val KEY_SKY_PLACE_LONGITUDE = "sky_place_longitude"
        const val KEY_SKY_PLACE_AT = "sky_place_at"
        const val KEY_NEW_YEAR_MODE = "new_year_mode"
        const val KEY_COLLAPSED_PODCAST_DESCRIPTIONS = "collapsed_podcast_descriptions"
        const val KEY_HIDE_PLAYED_PODCAST_IDS = "hide_played_podcast_ids"
        const val KEY_HIDE_PLAYED_PLAYLIST_IDS = "hide_played_playlist_ids"
    }
}

class AppPreferencesViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = AppDisplayPreferences(application)
    private val _state = MutableStateFlow(preferences.state)
    val state: StateFlow<DisplayPreferencesState> = _state.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        _state.update { preferences.state }
    }

    init {
        preferences.registerListener(listener)
    }

    fun setThemeMode(mode: AppThemeMode) {
        preferences.setThemeMode(mode)
        _state.value = preferences.state
    }

    fun setPalette(palette: ru.e1173.nookast.designsystem.ThemePalette) {
        preferences.setPalette(palette)
        _state.value = preferences.state
    }

    fun setDashboardPlaylistHidden(playlistId: Int, hidden: Boolean) {
        preferences.setDashboardPlaylistHidden(playlistId, hidden)
        _state.value = preferences.state
    }

    fun setFeedEpisodeCount(count: Int) {
        preferences.setFeedEpisodeCount(count)
        _state.value = preferences.state
    }

    fun setPodcastSortMode(mode: PodcastSortMode) {
        preferences.setPodcastSortMode(mode)
        _state.value = preferences.state
    }

    fun setEpisodeListViewMode(mode: PodcastViewMode) {
        preferences.setEpisodeListViewMode(mode)
        _state.value = preferences.state
    }

    fun setArtworkTint(enabled: Boolean) {
        preferences.setArtworkTint(enabled)
        _state.value = preferences.state
    }

    fun setSkyOn(on: Boolean) {
        preferences.setSkyOn(on)
        _state.value = preferences.state
    }

    fun setSkyMood(mood: ru.e1173.nookast.designsystem.SkyMood, enabled: Boolean) {
        preferences.setSkyMood(mood, enabled)
        _state.value = preferences.state
    }

    fun setSkyClock(mood: ru.e1173.nookast.designsystem.SkyMood, minutes: Int?) {
        preferences.setSkyClock(mood, minutes)
        _state.value = preferences.state
    }

    fun setConnectionStory(id: String) {
        preferences.setConnectionStory(id)
        _state.value = preferences.state
    }

    fun setSourceIntroSeen() {
        preferences.setSourceIntroSeen()
        _state.value = preferences.state
    }

    fun setNewYearMode(mode: ru.e1173.nookast.designsystem.NewYearMode) {
        preferences.setNewYearMode(mode)
        _state.value = preferences.state
    }

    fun setSkyPlaceMode(mode: SkyPlaceMode) {
        preferences.setSkyPlaceMode(mode)
        _state.value = preferences.state
    }

    fun setSkyPlace(place: SkyPlace) {
        preferences.setSkyPlace(place)
        _state.value = preferences.state
    }

    fun setPodcastViewMode(mode: PodcastViewMode) {
        preferences.setPodcastViewMode(mode)
        _state.value = preferences.state
    }

    fun setPodcastDescriptionCollapsed(podcastId: Int, collapsed: Boolean) {
        preferences.setPodcastDescriptionCollapsed(podcastId, collapsed)
        _state.value = preferences.state
    }

    fun setPodcastHidePlayed(podcastId: Int, hidePlayed: Boolean) {
        preferences.setPodcastHidePlayed(podcastId, hidePlayed)
        _state.value = preferences.state
    }

    fun setFeedShowsAll(all: Boolean) {
        preferences.setFeedShowsAll(all)
        _state.value = preferences.state
    }

    fun setPlaylistHidePlayed(playlistId: Int, hidePlayed: Boolean) {
        preferences.setPlaylistHidePlayed(playlistId, hidePlayed)
        _state.value = preferences.state
    }

    override fun onCleared() {
        preferences.unregisterListener(listener)
    }
}
