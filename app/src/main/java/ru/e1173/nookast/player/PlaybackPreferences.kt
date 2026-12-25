package ru.e1173.nookast.player

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences

class PlaybackPreferences(context: Context) {
    private val preferences = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    init {
        if (RETIRED_AUDIO_KEYS.any(preferences::contains)) preferences.edit { RETIRED_AUDIO_KEYS.forEach(::remove) }
    }

    var downloadWholeEpisodeOnPlayback: Boolean
        get() = preferences.getBoolean(KEY_DOWNLOAD_ON_PLAYBACK, false)
        set(value) = preferences.edit { putBoolean(KEY_DOWNLOAD_ON_PLAYBACK, value) }

    /** Quiet prefetch of an opened or next episode on a metered network too (Q-32); off by default. */
    var prefetchOnMobile: Boolean
        get() = preferences.getBoolean(KEY_PREFETCH_ON_MOBILE, false)
        set(value) = preferences.edit { putBoolean(KEY_PREFETCH_ON_MOBILE, value) }

    var aheadCacheMegabytes: Int
        get() = preferences.getInt(KEY_AHEAD_CACHE_MB, DEFAULT_AHEAD_CACHE_MB)
            .coerceIn(MIN_AHEAD_CACHE_MB, MAX_AHEAD_CACHE_MB)
        set(value) = preferences.edit { putInt(KEY_AHEAD_CACHE_MB, value.coerceIn(MIN_AHEAD_CACHE_MB, MAX_AHEAD_CACHE_MB)) }

    var seekBackSeconds: Int
        get() = preferences.getInt(KEY_SEEK_BACK_SECONDS, DEFAULT_SEEK_BACK_SECONDS)
            .coerceIn(MIN_SEEK_SECONDS, MAX_SEEK_SECONDS)
        set(value) = preferences.edit { putInt(KEY_SEEK_BACK_SECONDS, value.coerceIn(MIN_SEEK_SECONDS, MAX_SEEK_SECONDS)) }

    var seekForwardSeconds: Int
        get() = preferences.getInt(KEY_SEEK_FORWARD_SECONDS, DEFAULT_SEEK_FORWARD_SECONDS)
            .coerceIn(MIN_SEEK_SECONDS, MAX_SEEK_SECONDS)
        set(value) = preferences.edit { putInt(KEY_SEEK_FORWARD_SECONDS, value.coerceIn(MIN_SEEK_SECONDS, MAX_SEEK_SECONDS)) }

    /** How far an episode goes back when it goes on after more than a day; 0 = it does not (BL-120). */
    var rewindAfterBreakSeconds: Int
        get() = preferences.getInt(KEY_REWIND_AFTER_BREAK_SECONDS, DEFAULT_REWIND_AFTER_BREAK_SECONDS)
            .takeIf { it in REWIND_AFTER_BREAK_CHOICES } ?: DEFAULT_REWIND_AFTER_BREAK_SECONDS
        set(value) = preferences.edit { putInt(KEY_REWIND_AFTER_BREAK_SECONDS, value) }

    var playbackStartQueuePosition: QueueInsertionPosition
        get() = QueueInsertionPosition.fromStoredValue(
            preferences.getString(KEY_PLAYBACK_START_QUEUE_POSITION, null),
            default = QueueInsertionPosition.FIRST,
        )
        set(value) = preferences.edit { putString(KEY_PLAYBACK_START_QUEUE_POSITION, value.name) }

    /**
     * Where «Add to Up Next» puts an episode. PinePods 0.9.3 keeps it ([QueueAddPositionStore] writes this copy)
     * and has no place above the episode playing now, so there an earlier «first» means under it (BL-006).
     */
    val manualQueuePosition: QueueInsertionPosition
        get() = QueueInsertionPosition.fromStoredValue(
            preferences.getString(KEY_MANUAL_QUEUE_POSITION, null),
            default = QueueInsertionPosition.AFTER_CURRENT,
        ).let { if (manualQueuePositionOnServer) QueueAddPosition.of(it).local else it }

    /** Whether the server keeps [manualQueuePosition]; an older one leaves it to the app. */
    val manualQueuePositionOnServer: Boolean
        get() = preferences.getBoolean(KEY_QUEUE_ADD_SERVED, false)

    var queueSwipeStartAction: QueueSwipeAction
        get() = QueueSwipeAction.fromStoredValue(
            preferences.getString(KEY_QUEUE_SWIPE_START_ACTION, null),
            default = QueueSwipeAction.DOWNLOAD_OR_DELETE,
        )
        set(value) = preferences.edit { putString(KEY_QUEUE_SWIPE_START_ACTION, value.name) }

    var queueSwipeEndAction: QueueSwipeAction
        get() = QueueSwipeAction.fromStoredValue(
            preferences.getString(KEY_QUEUE_SWIPE_END_ACTION, null),
            default = QueueSwipeAction.REMOVE_FROM_QUEUE,
        )
        set(value) = preferences.edit { putString(KEY_QUEUE_SWIPE_END_ACTION, value.name) }

    var autoMarkPlayedNearEndEnabled: Boolean
        get() = preferences.getBoolean(KEY_AUTO_MARK_PLAYED_NEAR_END_ENABLED, false)
        set(value) = preferences.edit { putBoolean(KEY_AUTO_MARK_PLAYED_NEAR_END_ENABLED, value) }

    var autoMarkPlayedRemainingMinutes: Int
        get() = preferences.getInt(
            KEY_AUTO_MARK_PLAYED_REMAINING_MINUTES,
            DEFAULT_AUTO_MARK_PLAYED_REMAINING_MINUTES,
        ).coerceIn(
            MIN_AUTO_MARK_PLAYED_REMAINING_MINUTES,
            MAX_AUTO_MARK_PLAYED_REMAINING_MINUTES,
        )
        set(value) = preferences.edit {
            putInt(
                KEY_AUTO_MARK_PLAYED_REMAINING_MINUTES,
                value.coerceIn(
                    MIN_AUTO_MARK_PLAYED_REMAINING_MINUTES,
                    MAX_AUTO_MARK_PLAYED_REMAINING_MINUTES,
                ),
            )
        }

    var autoAddStartedEpisodeToQueue: Boolean
        get() = preferences.getBoolean(KEY_AUTO_ADD_STARTED_EPISODE_TO_QUEUE, true)
        set(value) = preferences.edit { putBoolean(KEY_AUTO_ADD_STARTED_EPISODE_TO_QUEUE, value) }

    /** The episode left finished in the player ([FinishedInPlace]), 0 when there is none: it is back after a restart. */
    var finishedInPlaceId: Int
        get() = preferences.getInt(KEY_FINISHED_IN_PLACE, 0)
        set(value) = preferences.edit { putInt(KEY_FINISHED_IN_PLACE, value) }

    /** On-device cleanup (DEC-064): delete a download an hour after its episode is played. */
    var deletePlayedDownloads: Boolean
        get() = preferences.getBoolean(KEY_DELETE_PLAYED_DOWNLOADS, false)
        set(value) = preferences.edit { putBoolean(KEY_DELETE_PLAYED_DOWNLOADS, value) }

    /** On-device cleanup: days after the download finished (0 = never). */
    var deleteDownloadsAfterDays: Int
        get() = preferences.getInt(KEY_DELETE_DOWNLOADS_AFTER_DAYS, 0).coerceAtLeast(0)
        set(value) = preferences.edit { putInt(KEY_DELETE_DOWNLOADS_AFTER_DAYS, value.coerceAtLeast(0)) }

    /** Per-podcast overrides of the two settings above; null = follow the default. */
    fun podcastDeletePlayed(podcastId: Int): Boolean? =
        "$PREFIX_PODCAST_DELETE_PLAYED$podcastId".takeIf(preferences::contains)?.let { preferences.getBoolean(it, false) }

    fun setPodcastDeletePlayed(podcastId: Int, value: Boolean?) = preferences.edit {
        if (value == null) remove("$PREFIX_PODCAST_DELETE_PLAYED$podcastId") else putBoolean("$PREFIX_PODCAST_DELETE_PLAYED$podcastId", value)
    }

    fun podcastDeleteAfterDays(podcastId: Int): Int? =
        "$PREFIX_PODCAST_DELETE_DAYS$podcastId".takeIf(preferences::contains)?.let { preferences.getInt(it, 0) }

    fun setPodcastDeleteAfterDays(podcastId: Int, value: Int?) = preferences.edit {
        if (value == null) remove("$PREFIX_PODCAST_DELETE_DAYS$podcastId") else putInt("$PREFIX_PODCAST_DELETE_DAYS$podcastId", value.coerceAtLeast(0))
    }

    /** Every podcast with an override: id to (delete played, days). */
    fun cleanupOverrides(): Map<Int, Pair<Boolean?, Int?>> {
        val ids = preferences.all.keys.mapNotNull { key ->
            when {
                key.startsWith(PREFIX_PODCAST_DELETE_PLAYED) -> key.removePrefix(PREFIX_PODCAST_DELETE_PLAYED).toIntOrNull()
                key.startsWith(PREFIX_PODCAST_DELETE_DAYS) -> key.removePrefix(PREFIX_PODCAST_DELETE_DAYS).toIntOrNull()
                else -> null
            }
        }.toSet()
        return ids.associateWith { podcastDeletePlayed(it) to podcastDeleteAfterDays(it) }
    }

    var aheadCacheClearRequested: Boolean
        get() = preferences.getBoolean(KEY_AHEAD_CACHE_CLEAR_REQUESTED, false)
        set(value) = preferences.edit { putBoolean(KEY_AHEAD_CACHE_CLEAR_REQUESTED, value) }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        preferences.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        const val DEFAULT_AHEAD_CACHE_MB = 32
        const val MIN_AHEAD_CACHE_MB = 8
        const val MAX_AHEAD_CACHE_MB = 128
        const val DEFAULT_SEEK_BACK_SECONDS = 10
        const val DEFAULT_SEEK_FORWARD_SECONDS = 30
        const val DEFAULT_REWIND_AFTER_BREAK_SECONDS = 30
        val REWIND_AFTER_BREAK_CHOICES = listOf(0, 15, 30, 60, 120)
        const val MIN_SEEK_SECONDS = 5
        const val MAX_SEEK_SECONDS = 55
        const val DEFAULT_AUTO_MARK_PLAYED_REMAINING_MINUTES = 3
        const val MIN_AUTO_MARK_PLAYED_REMAINING_MINUTES = 1
        const val MAX_AUTO_MARK_PLAYED_REMAINING_MINUTES = 13

        fun isSeekPreference(key: String?): Boolean =
            key == KEY_SEEK_BACK_SECONDS || key == KEY_SEEK_FORWARD_SECONDS

        internal const val NAME = "playback_preferences"
        private const val KEY_DOWNLOAD_ON_PLAYBACK = "download_whole_episode_on_playback"
        private const val KEY_FINISHED_IN_PLACE = "finished_in_place_episode"
        private const val KEY_PREFETCH_ON_MOBILE = "prefetch_on_mobile"
        private const val KEY_AHEAD_CACHE_MB = "ahead_cache_megabytes"
        private const val KEY_SEEK_BACK_SECONDS = "seek_back_seconds"
        private const val KEY_SEEK_FORWARD_SECONDS = "seek_forward_seconds"
        private const val KEY_REWIND_AFTER_BREAK_SECONDS = "rewind_after_break_seconds"
        private const val KEY_PLAYBACK_START_QUEUE_POSITION =
            "playback_start_queue_position"
        internal const val KEY_MANUAL_QUEUE_POSITION = "manual_queue_position"
        internal const val KEY_QUEUE_ADD_SERVED = "${QueueAddPositionStore.PREFIX}served"
        private const val KEY_QUEUE_SWIPE_START_ACTION = "queue_swipe_start_action"
        private const val KEY_QUEUE_SWIPE_END_ACTION = "queue_swipe_end_action"
        private const val KEY_AUTO_MARK_PLAYED_NEAR_END_ENABLED =
            "auto_mark_played_near_end_enabled"
        private const val KEY_AUTO_MARK_PLAYED_REMAINING_MINUTES =
            "auto_mark_played_remaining_minutes"
        private const val KEY_AUTO_ADD_STARTED_EPISODE_TO_QUEUE =
            "auto_add_started_episode_to_queue"

        // The platform-effect settings before the rework (З12): removed, not migrated (new scales).
        private val RETIRED_AUDIO_KEYS = listOf("audio_overall_gain_db", "audio_bass_db", "audio_speech_clarity")
        private const val KEY_AHEAD_CACHE_CLEAR_REQUESTED = "ahead_cache_clear_requested"
        private const val KEY_DELETE_PLAYED_DOWNLOADS = "device_delete_played_downloads"
        private const val KEY_DELETE_DOWNLOADS_AFTER_DAYS = "device_delete_downloads_after_days"
        private const val PREFIX_PODCAST_DELETE_PLAYED = "device_delete_played_podcast_"
        private const val PREFIX_PODCAST_DELETE_DAYS = "device_delete_days_podcast_"
    }
}

enum class QueueSwipeAction {
    NONE,
    DOWNLOAD_OR_DELETE,
    MARK_PLAYED,
    REMOVE_FROM_QUEUE,

    /** «Not going to listen»: out of the queue and out of every list (DEC-098). */
    HIDE_EPISODE;

    companion object {
        fun fromStoredValue(value: String?, default: QueueSwipeAction): QueueSwipeAction =
            entries.firstOrNull { it.name == value } ?: default
    }
}

enum class QueueInsertionPosition {
    /** Right after the episode playing now; the top when it is not in the queue (user, 11.11.2026). */
    AFTER_CURRENT,
    FIRST,
    LAST;

    companion object {
        fun fromStoredValue(
            value: String?,
            default: QueueInsertionPosition,
        ): QueueInsertionPosition = entries.firstOrNull { it.name == value } ?: default
    }
}
