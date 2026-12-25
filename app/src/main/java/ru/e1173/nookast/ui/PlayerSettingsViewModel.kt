package ru.e1173.nookast.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.player.PlaybackPreferences
import ru.e1173.nookast.player.QueueInsertionPosition
import ru.e1173.nookast.player.QueueSwipeAction

/** The player and queue settings as Settings and the queue show them. */
internal data class PlayerSettings(
    val downloadWholeEpisodeOnPlayback: Boolean = false,
    val prefetchOnMobile: Boolean = false,
    val aheadCacheMegabytes: Int = PlaybackPreferences.DEFAULT_AHEAD_CACHE_MB,
    /** 0 = go on from the same place after a long break (BL-120). */
    val rewindAfterBreakSeconds: Int = PlaybackPreferences.DEFAULT_REWIND_AFTER_BREAK_SECONDS,
    val playbackStartQueuePosition: QueueInsertionPosition = QueueInsertionPosition.FIRST,
    val manualQueuePosition: QueueInsertionPosition = QueueInsertionPosition.AFTER_CURRENT,
    /** The server keeps the place above, and it has no «first» (BL-006). */
    val manualQueuePositionOnServer: Boolean = false,
    val queueSwipeStartAction: QueueSwipeAction = QueueSwipeAction.DOWNLOAD_OR_DELETE,
    val queueSwipeEndAction: QueueSwipeAction = QueueSwipeAction.REMOVE_FROM_QUEUE,
    val autoAddStartedEpisodeToQueue: Boolean = true,
    /** On-device download cleanup defaults (DEC-064). */
    val deletePlayedDownloads: Boolean = false,
    val deleteDownloadsAfterDays: Int = 0,
)

/**
 * The player settings (plan 5.2): they only read and write [PlaybackPreferences], so they left the
 * queue's ViewModel, which keeps the synchronized state. The queue, the service and the player
 * read the same preferences when they act.
 */
internal class PlayerSettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = PlaybackPreferences(application)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<PlayerSettings> = _settings.asStateFlow()

    // A value changed elsewhere (the server's queue place) shows at once, not after a restart.
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> _settings.update { read() } }
        .also(preferences::registerListener)

    override fun onCleared() {
        preferences.unregisterListener(listener)
    }

    private fun read() = PlayerSettings(
        downloadWholeEpisodeOnPlayback = preferences.downloadWholeEpisodeOnPlayback,
        prefetchOnMobile = preferences.prefetchOnMobile,
        aheadCacheMegabytes = preferences.aheadCacheMegabytes,
        rewindAfterBreakSeconds = preferences.rewindAfterBreakSeconds,
        playbackStartQueuePosition = preferences.playbackStartQueuePosition,
        manualQueuePosition = preferences.manualQueuePosition,
        manualQueuePositionOnServer = preferences.manualQueuePositionOnServer,
        queueSwipeStartAction = preferences.queueSwipeStartAction,
        queueSwipeEndAction = preferences.queueSwipeEndAction,
        autoAddStartedEpisodeToQueue = preferences.autoAddStartedEpisodeToQueue,
        deletePlayedDownloads = preferences.deletePlayedDownloads,
        deleteDownloadsAfterDays = preferences.deleteDownloadsAfterDays,
    )

    fun setDeletePlayedDownloads(enabled: Boolean) = change { deletePlayedDownloads = enabled }

    fun setDeleteDownloadsAfterDays(days: Int) = change { deleteDownloadsAfterDays = days }

    fun podcastCleanup(podcastId: Int): Pair<Boolean?, Int?> =
        preferences.podcastDeletePlayed(podcastId) to preferences.podcastDeleteAfterDays(podcastId)

    fun setPodcastCleanup(podcastId: Int, deletePlayed: Boolean?, deleteAfterDays: Int?) {
        preferences.setPodcastDeletePlayed(podcastId, deletePlayed)
        preferences.setPodcastDeleteAfterDays(podcastId, deleteAfterDays)
    }

    private fun change(write: PlaybackPreferences.() -> Unit) {
        preferences.write()
        _settings.update { read() }
    }

    fun setDownloadWholeEpisodeOnPlayback(enabled: Boolean) = change { downloadWholeEpisodeOnPlayback = enabled }

    fun setPrefetchOnMobile(enabled: Boolean) = change { prefetchOnMobile = enabled }

    fun setAheadCacheMegabytes(megabytes: Int) = change { aheadCacheMegabytes = megabytes }

    fun setRewindAfterBreakSeconds(seconds: Int) = change { rewindAfterBreakSeconds = seconds }

    fun setPlaybackStartQueuePosition(position: QueueInsertionPosition) = change { playbackStartQueuePosition = position }

    /** Works at once; a server that keeps the place gets it with the next pass (BL-006). */
    fun setManualQueuePosition(position: QueueInsertionPosition) {
        val graph = getApplication<Application>().appGraph
        graph.queueAddPosition.choose(graph.session.load()?.let { AccountIdentity.of(it).fingerprint }, position)
        _settings.update { read() }
        graph.syncScheduler.requestSync()
    }

    /** The setting is on screen: the web app may have changed it. */
    fun refreshManualQueuePosition() {
        val graph = getApplication<Application>().appGraph
        graph.queueAddPositionSync.readSoon()
        graph.syncScheduler.requestSync()
    }

    fun setQueueSwipeStartAction(action: QueueSwipeAction) = change { queueSwipeStartAction = action }

    fun setQueueSwipeEndAction(action: QueueSwipeAction) = change { queueSwipeEndAction = action }

    fun setAutoAddStartedEpisodeToQueue(enabled: Boolean) = change { autoAddStartedEpisodeToQueue = enabled }
}
