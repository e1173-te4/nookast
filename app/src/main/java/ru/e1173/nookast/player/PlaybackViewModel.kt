package ru.e1173.nookast.player

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import androidx.core.net.toUri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import java.time.Clock
import java.io.File
import java.util.UUID
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.local.CurrentPlaybackContextEntity
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.data.local.pinePodsEpisodeCacheKey
import ru.e1173.nookast.data.local.rssLocalPlaybackId
import ru.e1173.nookast.data.remote.ArtworkUrlResolver
import ru.e1173.nookast.data.remote.MediaSourceCandidates
import ru.e1173.nookast.data.remote.MediaSourceResolver
import ru.e1173.nookast.offline.ServerDownloadProgress
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.app.actionErrorHandler
import ru.e1173.nookast.app.appGraph
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.e1173.nookast.core.errors.bestEffort
import ru.e1173.nookast.core.network.PinePodsHealthClient
import ru.e1173.nookast.core.network.ServerHealth
import ru.e1173.nookast.core.session.SessionRepository
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation
import ru.e1173.nookast.sync.QueueMutation
import ru.e1173.nookast.sync.SyncWorkScheduler

data class PlaybackUiState(
    val isConnected: Boolean = false,
    val currentEpisodeId: Int? = null,
    /** What the player itself plays after the current episode (DEC-078); null when nothing follows. */
    val followingEpisodeId: Int? = null,
    val title: String = "",
    val podcastName: String = "",
    val artworkUrl: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    /** A remote start waited 30 s without internet: «no connection» instead of the spinner; the service keeps trying (DEC-081). */
    val waitingForNetwork: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedAheadMs: Long = 0,
    val streamReachability: StreamReachability = StreamReachability.IDLE,
    val streamHost: String = "",
    val isUsingPinePodsFallback: Boolean = false,
    /** Started on the server because its host failed recently (Q-29): not a fresh failure of this podcast. */
    val fallbackByMemory: Boolean = false,
    /** Playing the copy stored on the PinePods server (DEC-023). */
    val isServerCopySource: Boolean = false,
    /** The current episode is stored on the PinePods server. */
    val isOnServer: Boolean = false,
    /** Progress of a download to the server requested from the player, if any. */
    val serverDownload: ServerDownloadProgress? = null,
    /** The origin has not started playing 15 s after the first attempt (DEC-023 offer). */
    val originStalled: Boolean = false,
    /**
     * Bytes of the current network source came over the network (not only from the cache) since it
     * was chosen, and it has not failed on the network since (BL-012).
     */
    val sourceAnswered: Boolean = false,
    /** The current network source is wholly in the disk cache: its sound needs no network (Q-29). */
    val streamFullyCached: Boolean = false,
    /** With [streamFullyCached]: the episode's host failed lately (remembered for hours), the cache plays instead. */
    val cachedHostDown: Boolean = false,
    val isLocalSource: Boolean = false,
    val isMarkedPlayed: Boolean = false,
    /** What «Not going to listen» just took away, while it can still come back (DEC-098). */
    val setAside: SetAsideEpisode? = null,
    val mediaSizeBytes: Long? = null,
    val bitrateKbps: Int? = null,
    val nativeChapters: List<PlaybackChapter> = emptyList(),
    /** Podcasting 2.0 chapters of the feed through PinePods; preferred over the stream's own. */
    val feedChapters: List<PlaybackChapter> = emptyList(),
    val seekBackSeconds: Int = PlaybackPreferences.DEFAULT_SEEK_BACK_SECONDS,
    val seekForwardSeconds: Int = PlaybackPreferences.DEFAULT_SEEK_FORWARD_SECONDS,
    val autoMarkPlayedNearEndEnabled: Boolean = false,
    val autoMarkPlayedRemainingMinutes: Int =
        PlaybackPreferences.DEFAULT_AUTO_MARK_PLAYED_REMAINING_MINUTES,
    val diagnosticsRunning: Boolean = false,
    val diagnosticResults: List<EndpointProbeResult> = emptyList(),
    val error: PlaybackError? = null,
    /** The internet, the server and the host, each on its own (DEC-069). */
    val probes: ConnectionProbes = ConnectionProbes(),
    /** A hold on the source pill: its check and result. */
    val quickCheck: QuickCheck? = null,
    /** The buffer at the line, as the pill shows it. */
    val runway: RunwayStatus = RunwayStatus(),
    /** Media3's estimate of the network's speed in bits per second; 0 while unknown. */
    val bandwidthBitsPerSecond: Long = 0L,
    /** The episode's host (its RSS file), whichever source plays. */
    val originHost: String = "",
    val serverHost: String = "",
)

data class PlaybackChapter(
    val startTimeMs: Long,
    val endTimeMs: Long?,
    val title: String,
    /** The chapter's own picture: a link (Podcasting 2.0 JSON) or embedded bytes (ID3 APIC). */
    val imageUrl: String? = null,
    val image: ByteArray? = null,
)

/** The playing position as the ticker sees it; see [PlaybackViewModel.position]. */
data class PlaybackPosition(
    val episodeId: Int? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedAheadMs: Long = 0,
)

enum class PlaybackError {
    CONTROLLER,
    INVALID_MEDIA,
    PLAYBACK,

    /** The source answered that the file is not there (4.6). */
    SOURCE_MISSING,

    /** The source refused the request. */
    SOURCE_REFUSED,

    /** The file is in a format the device cannot play. */
    UNSUPPORTED,

    /** The player stopped while there was no internet: Play tries again (BL-029). */
    NO_CONNECTION,
}

class PlaybackViewModel(application: Application) : AndroidViewModel(application), Player.Listener {
    /** What a screen starts: a storage error is told to the user and does not close the app (BL-055). */
    private val actionScope = viewModelScope + application.actionErrorHandler("playback")
    private val database = SyncDatabase.open(application)
    private val syncStore = SyncStore(database)
    private val sessionStore = application.appGraph.session
    private val downloadManager = application.appGraph.downloads
    private val serverDownloads = application.appGraph.serverDownloads
    private val unreachableHosts = UnreachableHosts.of(application)
    private val itemFactory = PlaybackItemFactory(database, downloadManager, application.appGraph.serverDownloads::isOnServer, unreachableHosts::isUnreachable, application.appGraph::podcastSkipOf)
    private val playbackPreferences = PlaybackPreferences(application)
    private val reachabilityClient = StreamReachabilityClient()
    private val healthClient = PinePodsHealthClient()
    private val mediaTechnicalInfoClient = MediaTechnicalInfoClient()
    private val clock: Clock = Clock.systemUTC()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: Player? = null
    private var connectJob: Job? = null
    private var positionJob: Job? = null
    private var probeJob: Job? = null
    private var healthJob: Job? = null
    private var diagnosticsJob: Job? = null
    private var mediaTechnicalInfoJob: Job? = null
    private var activeSourceUrl: String? = null
    private val runwayWatch = RunwayWatch()
    private val loadStallWatch = LoadStallWatch()

    // The position the screens show: even steps forward while it plays (user, 7.12.2026).
    private val positionSmoother = PositionSmoother()
    private var quickJob: Job? = null
    private var wasPlaying = false

    private val connectivity = application.getSystemService(android.net.ConnectivityManager::class.java)

    // No validated network: the internet is down at once, without waiting for a check (DEC-069).
    private val networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) = refreshInternet()

        override fun onLost(network: android.net.Network) = refreshInternet()
    }.also { callback -> bestEffort { connectivity?.registerDefaultNetworkCallback(callback) } }
    private var activeTechnicalInfoSource: String? = null
    private var lastProbeStartedElapsedMs: Long = 0

    // When the current remote source started waiting without playing; 0 while it plays.
    private var originWaitStartedElapsedMs: Long = 0

    /** The item the player's current error came from, see [ownErrorCode]. */
    private var failedMediaId: String? = null
    private var sourceAnswered = false
    private var streamFullyCached = false
    private var cacheProbeOwed = false
    private var cacheCheckedAtEnd = false
    private var cacheCheckJob: Job? = null
    private var bufferingSinceElapsedMs: Long = 0
    private var bufferingRevealJob: Job? = null
    private var networkWaitSinceElapsedMs: Long = 0
    private var noConnectionRevealJob: Job? = null

    private val _state = MutableStateFlow(
        PlaybackUiState(
            seekBackSeconds = playbackPreferences.seekBackSeconds,
            seekForwardSeconds = playbackPreferences.seekForwardSeconds,
            autoMarkPlayedNearEndEnabled = playbackPreferences.autoMarkPlayedNearEndEnabled,
            autoMarkPlayedRemainingMinutes =
                playbackPreferences.autoMarkPlayedRemainingMinutes,
        ),
    )

    // Settings brought in by a transfer file (plan 8.2) apply at once, not after a restart.
    private val preferencesListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        _state.update {
            it.copy(
                seekBackSeconds = playbackPreferences.seekBackSeconds,
                seekForwardSeconds = playbackPreferences.seekForwardSeconds,
                autoMarkPlayedNearEndEnabled = playbackPreferences.autoMarkPlayedNearEndEnabled,
                autoMarkPlayedRemainingMinutes = playbackPreferences.autoMarkPlayedRemainingMinutes,
            )
        }
    }.also(playbackPreferences::registerListener)
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    /**
     * The live position, twice a second while playing (plan 5.2, U-05). Only the player, the mini
     * player and the timeline read it, so the ticker no longer recomposes the whole app; [state]
     * carries the position as of the last event (open, seek, play, pause).
     */
    private val _position = MutableStateFlow(PlaybackPosition())
    val position: StateFlow<PlaybackPosition> = _position.asStateFlow()

    init {
        // Embedded chapters come from the service's own player (see NativeChapters).
        actionScope.launch {
            NativeChapters.state.collect { snapshot ->
                _state.update {
                    if (snapshot.mediaId != null && snapshot.mediaId == it.currentEpisodeId?.toString()) {
                        it.copy(nativeChapters = snapshot.chapters)
                    } else {
                        it
                    }
                }
            }
        }
    }

    fun connect() {
        if (controller != null || controllerFuture != null || connectJob?.isActive == true) return
        connectJob = actionScope.launch {
            withContext(Dispatchers.IO) {
                PlaybackMediaCache.prepare(getApplication<Application>())
            }
            val future = MediaController.Builder(
                getApplication<Application>(),
                SessionToken(
                    getApplication<Application>(),
                    ComponentName(getApplication<Application>(), PlaybackService::class.java),
                ),
            ).buildAsync()
            controllerFuture = future
            future.addListener(
                {
                    if (controllerFuture !== future) return@addListener
                    runCatching { future.get() }
                        .onSuccess(::attach)
                        .onFailure {
                            MediaController.releaseFuture(future)
                            controllerFuture = null
                            _state.update { it.copy(error = PlaybackError.CONTROLLER) }
                        }
                },
                ContextCompat.getMainExecutor(getApplication<Application>()),
            )
        }
    }

    /** The controller of [connect]; the scenario tests give a player of their own (BL-097). */
    internal fun attach(player: Player) {
        controller = player
        player.addListener(this)
        _state.update { it.copy(isConnected = true) }
        publishPlayerState(player)
        startPositionUpdates()
    }

    /** Plays [entries] from [selectedIndex]; [startPositionMs] overrides the saved position (a chapter picked on the card). */
    fun playQueue(entries: List<QueueListEntry>, selectedIndex: Int, startPositionMs: Long? = null) {
        openQueue(entries, selectedIndex, autoPlay = true, startPositionMs = startPositionMs)
    }

    /**
     * Opens an episode in Now Playing without starting it. This deliberately prepares the media
     * item so artwork, duration and the saved resume position are available immediately, while
     * keeping playWhenReady false.
     */
    fun prepareQueue(entries: List<QueueListEntry>, selectedIndex: Int) {
        openQueue(entries, selectedIndex, autoPlay = false)
    }

    // The episode just opened, on screen at once while the controller catches up (user,
    // 29.10.2026: Now Playing showed the previous episode and spinners for seconds).
    private var pendingOpen: QueueListEntry? = null
    private var pendingOpenTimeout: Job? = null
    private var openJob: Job? = null

    /** Counts every wish to open an episode, also one the player already holds. */
    private var openCount = 0

    /** Whether the open under way will play. */
    private var pendingPlay = false

    private fun showPendingOpen(entry: QueueListEntry) {
        pendingOpen = entry
        pendingOpenTimeout?.cancel()
        // A failed open must not freeze the screen on the pending episode.
        pendingOpenTimeout = actionScope.launch {
            delay(PENDING_OPEN_TIMEOUT_MS)
            if (pendingOpen === entry) clearPendingOpen()
        }
        _state.update {
            it.copy(
                currentEpisodeId = entry.episodeId,
                followingEpisodeId = null,
                title = entry.episodeTitle.orEmpty(),
                podcastName = entry.podcastName.orEmpty(),
                artworkUrl = entry.artworkUrl.orEmpty(),
                isPlaying = false,
                isBuffering = false,
                positionMs = if (entry.completed == true) 0 else ((entry.listenDurationSeconds ?: 0.0) * 1_000).toLong(),
                durationMs = (entry.durationSeconds ?: 0) * 1_000L,
                bufferedAheadMs = 0,
                isMarkedPlayed = false,
                mediaSizeBytes = null,
                bitrateKbps = null,
                nativeChapters = emptyList(),
                feedChapters = emptyList(),
                diagnosticResults = emptyList(),
                error = null,
            )
        }
    }

    private fun clearPendingOpen() {
        if (pendingOpen == null) return
        pendingOpen = null
        controller?.let(::publishPlayerState)
    }
    private fun openQueue(
        entries: List<QueueListEntry>,
        selectedIndex: Int,
        autoPlay: Boolean,
        startPositionMs: Long? = null,
        completePrevious: Boolean = true,
    ) {
        val selected = entries.getOrNull(selectedIndex) ?: return
        openCount++
        // The newest tap wins: an open still resolving its items must not replace this one.
        openJob?.cancel()
        val active = controller
        if (active != null && active.currentMediaItem?.mediaId == selected.episodeId.toString() &&
            active.playbackState == Player.STATE_READY && selected.completed != true
        ) {
            // The episode already loaded and playable: keep its buffer and source instead of
            // preparing it again, which dropped everything buffered (user 22.11.2026). A completed
            // episode or one stuck buffering is rebuilt as before.
            pendingOpen = null
            startPositionMs?.let(active::seekTo)
            if (autoPlay) active.play()
            publishPlayerState(active)
            return
        }
        showPendingOpen(selected)
        pendingPlay = autoPlay
        openJob = actionScope.launch {
            val session = withContext(Dispatchers.IO) { sessionStore.load() }
            // "Download started episodes" is handled by the player service on the item transition;
            // starting it here as well raced it into a second download (P-04).
            // DEC-023: whether the server holds a copy decides the source; bounded to 3 s.
            if (session != null && downloadManager.localUriIfReady(selected.episodeId) == null) {
                serverDownloads.refreshForPlayback()
            }
            val playableEntries = withContext(Dispatchers.IO) {
                // docs/SYNC.md §6.8: an episode started outside Up Next plays alone, followed by
                // the queue (the service queue follower appends it). Loading a whole podcast (hundreds of
                // items) and trimming it item by item crashed the system Bluetooth service.
                val queued = database.queueDao().getQueue().map { it.episodeId }.toSet()
                val source = if (selected.episodeId in queued) entries else listOf(selected)
                source.filter { entry -> itemFactory.isPlayable(entry, session) }
            }
            val playableIndex = playableEntries.indexOfFirst { it.episodeId == selected.episodeId }
            if (playableIndex < 0) {
                clearPendingOpen()
                _state.update { it.copy(error = PlaybackError.INVALID_MEDIA) }
                return@launch
            }
            val items = withContext(Dispatchers.IO) {
                playableEntries.map { entry ->
                    itemFactory.mediaItem(entry, itemFactory.resumePositionMs(entry), session)
                }
            }
            val mediaController = controller
            if (mediaController == null) {
                pendingOpen = null
                _state.update { it.copy(error = PlaybackError.CONTROLLER) }
                return@launch
            }
            val leavesSetAside = asideInPlayer != null && mediaController.currentMediaItem?.mediaId == asideInPlayer.toString()
            if (autoPlay && completePrevious && !leavesSetAside) autoCompletePreviousEpisodeIfEligible(selected.episodeId)
            val startPosition = startPositionMs ?: withContext(Dispatchers.IO) {
                itemFactory.startPositionMs(playableEntries[playableIndex], items[playableIndex].resumePositionMs())
            }
            mediaController.pause()
            mediaController.setMediaItems(items, playableIndex, startPosition)
            asideInPlayer = null
            mediaController.prepare()
            if (autoPlay) mediaController.play()
            publishPlayerState(mediaController)
        }
    }

    fun togglePlayPause() {
        controller?.let { player ->
            // Play on a failed source prepares it again: it is also «try again» (BL-029).
            if (player.playbackIntended()) player.pause() else player.play()
            publishPlayerState(player)
        }
    }

    fun seekTo(positionMs: Long) {
        positionSmoother.reset()
        controller?.seekTo(positionMs.coerceAtLeast(0))
        controller?.let(::publishPlayerState)
    }

    fun seekBy(deltaMs: Long) {
        val player = controller ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0)
        positionSmoother.reset()
        player.seekTo(if (duration != null) target.coerceAtMost(duration) else target)
        publishPlayerState(player)
    }

    fun setSeekBackSeconds(seconds: Int) {
        playbackPreferences.seekBackSeconds = seconds
        _state.update { it.copy(seekBackSeconds = playbackPreferences.seekBackSeconds) }
    }

    fun setSeekForwardSeconds(seconds: Int) {
        playbackPreferences.seekForwardSeconds = seconds
        _state.update { it.copy(seekForwardSeconds = playbackPreferences.seekForwardSeconds) }
    }

    fun setAutoMarkPlayedNearEndEnabled(enabled: Boolean) {
        playbackPreferences.autoMarkPlayedNearEndEnabled = enabled
        _state.update { it.copy(autoMarkPlayedNearEndEnabled = enabled) }
    }

    fun setAutoMarkPlayedRemainingMinutes(minutes: Int) {
        playbackPreferences.autoMarkPlayedRemainingMinutes = minutes
        _state.update {
            it.copy(
                autoMarkPlayedRemainingMinutes =
                    playbackPreferences.autoMarkPlayedRemainingMinutes,
            )
        }
    }

    fun downloadCurrentEpisode() {
        val item = controller?.currentMediaItem ?: return
        actionScope.launch(Dispatchers.IO) { downloadManager.enqueue(item) }
    }

    /** Sign-out barrier (SYNC.md §10.2): the pause records the final position before the flush. */
    fun pauseForSignOut() {
        controller?.pause()
    }

    fun stopForSignOut() {
        probeJob?.cancel()
        healthJob?.cancel()
        diagnosticsJob?.cancel()
        mediaTechnicalInfoJob?.cancel()
        activeSourceUrl = null
        activeTechnicalInfoSource = null
        controller?.let { player ->
            player.pause()
            player.stop()
            player.clearMediaItems()
        }
        actionScope.launch(Dispatchers.IO) {
            database.offlineCacheDao().clearCurrentPlaybackContext()
        }
        _state.value = PlaybackUiState(
            isConnected = controller != null,
            seekBackSeconds = playbackPreferences.seekBackSeconds,
            seekForwardSeconds = playbackPreferences.seekForwardSeconds,
            autoMarkPlayedNearEndEnabled = playbackPreferences.autoMarkPlayedNearEndEnabled,
            autoMarkPlayedRemainingMinutes =
                playbackPreferences.autoMarkPlayedRemainingMinutes,
        )
    }

    private var asideJob: Job? = null
    private var asideWindow: Job? = null

    // Set aside with nothing to follow, it stays in the player: leaving it later does not complete it.
    private var asideInPlayer: Int? = null

    /**
     * «Not going to listen» in the player: keeps the place, hides [entry], takes it out of Up Next and opens
     * what follows, playing if this one was. With nothing to follow the player stays, paused. For
     * [SET_ASIDE_MS] [returnSetAside] brings it back.
     */
    fun setCurrentAside(entry: QueueListEntry, next: List<QueueListEntry>) {
        val current = _state.value
        val episodeId = current.currentEpisodeId?.takeIf { it > 0 && it == entry.episodeId } ?: return
        // The second of two quick taps must not take the next episode too.
        if (asideJob?.isActive == true || current.setAside != null) return
        val playlistIds = controller?.let { player ->
            (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).mediaId.toIntOrNull() }
        }.orEmpty()
        val positionMs = controller?.let { placeInPlayer(episodeId, it.currentMediaItem?.mediaId, it.currentPosition) }
        val opening = openJob?.isActive == true && pendingOpen?.episodeId == episodeId
        val wasPlaying = if (opening) pendingPlay else controller?.playbackIntended() ?: current.isPlaying
        // At once, not after the write: an episode that began to play meanwhile would be brought back to the lists.
        if (opening) openJob?.cancel()
        val opensAtTap = openCount
        controller?.pause()
        // Known from the tap, not from the write: an episode opened meanwhile must not mark this one played.
        if (controller?.currentMediaItem?.mediaId == episodeId.toString()) asideInPlayer = episodeId

        // Nothing was hidden, so nothing changes: it goes on as before the tap.
        fun goOn() {
            // It stays after all: nothing about it is set aside.
            if (asideInPlayer == episodeId) asideInPlayer = null
            if (openCount != opensAtTap) return
            if (opening) {
                val entries = if (next.any { it.episodeId == episodeId }) next else listOf(entry) + next
                openQueue(entries, entries.indexOfFirst { it.episodeId == episodeId }, autoPlay = wasPlaying, completePrevious = false)
            } else if (wasPlaying) {
                controller?.play()
            }
        }
        asideJob = actionScope.launch {
            val undo = try {
                withContext(Dispatchers.IO) {
                    syncStore.setAside(
                        episodeId,
                        positionMs?.let {
                            ProgressMutation(
                                episodeId = episodeId,
                                positionMs = it,
                                durationMs = current.durationMs.takeIf { duration -> duration > 0 },
                                cause = ProgressCause.PAUSE,
                                recordedAtEpochMs = clock.millis(),
                            )
                        },
                    )
                }
            } catch (failure: android.database.SQLException) {
                goOn()
                // The action scope tells the user and writes the log (BL-055).
                throw failure
            }
            if (undo == null) {
                goOn()
                return@launch
            }
            // Another episode opened during the write is a newer wish: it stays.
            val openedAnother = openCount != opensAtTap
            if (controller?.currentMediaItem?.mediaId == episodeId.toString()) asideInPlayer = episodeId
            val following = next.filter { it.episodeId != episodeId }
            val offer = offerMs()
            val until = SystemClock.elapsedRealtime() + offer
            _state.update { it.copy(setAside = SetAsideEpisode(entry, undo, positionMs, wasPlaying, until, offer)) }
            asideWindow?.cancel()
            asideWindow = actionScope.launch {
                delay(offer)
                _state.update { it.copy(setAside = null) }
            }
            if (openedAnother) {
                // Nothing to open.
            } else if (following.isNotEmpty()) {
                val nextId = episodeAfterMarkedPlayed(episodeId, next.map(QueueListEntry::episodeId), playlistIds)
                val nextIndex = following.indexOfFirst { it.episodeId == nextId }.coerceAtLeast(0)
                openQueue(following, nextIndex, autoPlay = wasPlaying, completePrevious = false)
            } else {
                clearPendingOpen()
            }
            SyncWorkScheduler.enqueueImmediate(getApplication())
        }
    }

    /** The offer to return lasts longer for those who asked the system for more time (TalkBack). */
    private fun offerMs(): Long {
        if (android.os.Build.VERSION.SDK_INT < 29) return SET_ASIDE_MS
        val manager = getApplication<Application>().getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        return manager?.getRecommendedTimeoutMillis(SET_ASIDE_MS.toInt(), android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS)?.toLong() ?: SET_ASIDE_MS
    }

    /** «Return» after [setCurrentAside]: the same episode at the same position and place in [queue]. */
    fun returnSetAside(queue: List<QueueListEntry>) {
        val aside = _state.value.setAside ?: return
        if (asideJob?.isActive == true) return
        asideWindow?.cancel()
        asideInPlayer = null
        _state.update { it.copy(setAside = null) }
        asideJob = actionScope.launch {
            withContext(Dispatchers.IO) { syncStore.v8.undoHide(aside.undo) }
            val entries = queue.withReturned(aside.entry, aside.undo.queueIndex)
            openQueue(
                entries,
                entries.indexOfFirst { it.episodeId == aside.entry.episodeId },
                autoPlay = aside.wasPlaying,
                startPositionMs = aside.positionMs,
                completePrevious = false,
            )
            SyncWorkScheduler.enqueueImmediate(getApplication())
        }
    }

    /**
     * Marks the current episode played. Now Playing then shows the next queued episode, playing on
     * if it was playing (user, 29.10.2026); with nothing queued the player empties and closes. An episode
     * from outside the queue stays, paused, as it does at its end (DEC-105).
     */
    fun markCurrentPlayed(next: List<QueueListEntry> = emptyList()) {
        // Q-31: the episode that was right below it, or the top after the bottom; read the
        // playlist before the completion takes the episode out of it.
        val playlistIds = controller?.let { player ->
            (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).mediaId.toIntOrNull() }
        }.orEmpty()
        val current = _state.value
        val episodeId = current.currentEpisodeId ?: return
        if (current.isMarkedPlayed) return
        val wasPlaying = current.isPlaying
        // The service ends it as at its natural end, so that a restart also brings it back finished.
        val staysHere = PlaybackActivity.stopsAfterEpisodeId == episodeId
        if (staysHere && PlaybackActivity.finishCurrentHere?.invoke() == true) {
            _state.update { it.copy(isPlaying = false, isMarkedPlayed = true) }
            return
        }
        controller?.pause()
        _state.update { it.copy(isPlaying = false, isMarkedPlayed = true) }
        actionScope.launch {
            val now = clock.millis()
            val duration = current.durationMs.takeIf { it > 0 }
            withContext(Dispatchers.IO) {
                if (episodeId > 0) {
                    syncStore.recordCompletionAndRemoveFromQueue(
                        progress = ProgressMutation(
                            episodeId = episodeId,
                            positionMs = duration ?: current.positionMs,
                            durationMs = duration,
                            cause = ProgressCause.COMPLETE,
                            recordedAtEpochMs = now,
                        ),
                        removal = QueueMutation.Remove(
                            episodeId = episodeId,
                            operationId = UUID.randomUUID().toString(),
                        ),
                        createdAtEpochMs = now,
                    )
                } else {
                    val context = database.offlineCacheDao().getCurrentPlaybackContext()
                    if (context != null && context.pinePodsEpisodeId == null) {
                        syncStore.stageDeferredCompletionAndQueueRemoval(
                            episodeCacheKey = context.episodeCacheKey,
                            positionMs = duration ?: current.positionMs,
                            durationMs = duration,
                            createdAtEpochMs = now,
                        )
                    }
                }
            }
            val following = next.filter { it.episodeId != episodeId }
            val nextId = episodeAfterMarkedPlayed(episodeId, next.map(QueueListEntry::episodeId), playlistIds)
            val nextIndex = following.indexOfFirst { it.episodeId == nextId }.coerceAtLeast(0)
            if (staysHere) {
                // The service is gone, the episode is still not a part of the queue: nothing follows it.
                controller?.let(::publishPlayerState)
            } else if (following.isNotEmpty()) {
                openQueue(following, nextIndex, autoPlay = wasPlaying)
            } else {
                controller?.clearMediaItems()
                controller?.let(::publishPlayerState)
            }
            if (episodeId > 0) SyncWorkScheduler.enqueueImmediate(getApplication())
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        // Played again, it is an ordinary episode: the service has brought it back to the lists.
        if (player.isPlaying && player.currentMediaItem?.mediaId == asideInPlayer?.toString()) asideInPlayer = null
        publishPlayerState(player)
        if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
            scheduleStreamProbe(force = true)
        }
    }

    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
        failedMediaId = controller?.currentMediaItem?.mediaId
        // A failed source no longer counts as one that plays (see sourceState); the service forgets
        // its network answer when the failure was on the network (BL-012).
        sourceAnswered = false
        // Nor as a cached one: the entry may have been evicted while it played.
        streamFullyCached = false
        cacheCheckJob?.cancel()
        cacheCheckJob = null
        // The message itself follows the player's state ([stoppedError]): the retries of the service come first.
        _state.update { it.copy(isBuffering = false, sourceAnswered = false, streamFullyCached = false) }
        refreshInternet()
        scheduleStreamProbe(force = true)
    }

    /**
     * «Check connection» (DEC-069): the internet (Google or Yandex: where one of them is blocked the
     * other tells whether the internet works, user 11.11.2026), the PinePods server's health check and
     * the episode's host, each on its own. Every answer shows as soon as it comes; the rows of
     * Settings get the same results. X-10: no personal or third-party hosts beyond these.
     */
    fun runExtendedDiagnostics() {
        if (diagnosticsJob?.isActive == true) return
        val targets = checkTargets()
        val checkedSource = activeSourceUrl
        _state.update {
            it.copy(
                diagnosticsRunning = true,
                diagnosticResults = emptyList(),
                probes = it.probes.copy(
                    internet = it.probes.internet.running(),
                    server = if (targets.server != null) it.probes.server.running() else it.probes.server,
                    origin = if (targets.origin != null) it.probes.origin.running() else it.probes.origin,
                    running = true,
                ),
            )
        }
        diagnosticsJob = actionScope.launch {
            val results = mutableListOf<EndpointProbeResult>()
            probeEach(targets) { node, result -> results += result.all; applyProbe(node, result) }
            _state.update {
                val sourceNode = when {
                    checkedSource == null || checkedSource != activeSourceUrl -> null
                    isServerStream(checkedSource) || pinePodsHealthUrl(checkedSource) != null -> it.probes.server
                    else -> it.probes.origin
                }
                it.copy(
                    diagnosticsRunning = false,
                    diagnosticResults = results,
                    probes = it.probes.copy(running = false, checkedAtElapsedMs = SystemClock.elapsedRealtime()),
                    // The status above the results agrees with them.
                    streamReachability = when {
                        it.streamReachability == StreamReachability.LOCAL -> it.streamReachability
                        sourceNode?.status == ProbeStatus.OK -> StreamReachability.AVAILABLE
                        sourceNode?.status == ProbeStatus.FAIL -> StreamReachability.UNAVAILABLE
                        else -> it.streamReachability
                    },
                )
            }
        }
    }

    /** A 500 ms hold on the source pill: the same three checks, the result in the pill for 2 s. */
    fun quickCheck() {
        if (quickJob?.isActive == true || _state.value.isLocalSource) return
        val targets = checkTargets()
        _state.update { it.copy(quickCheck = QuickCheck(running = true)) }
        quickJob = actionScope.launch {
            var internet = ProbeStatus.UNKNOWN
            var server = NodeProbe()
            var origin = NodeProbe()
            probeEach(targets) { node, result ->
                applyProbe(node, result)
                val answered = NodeProbe().answered(result.ok, result.latencyMs, result.missing)
                when (node) {
                    Node.INTERNET -> internet = answered.status
                    Node.SERVER -> server = answered
                    Node.ORIGIN -> origin = answered
                }
            }
            _state.update {
                it.copy(
                    quickCheck = QuickCheck(running = false, internet = internet, server = server, origin = origin),
                    probes = it.probes.copy(checkedAtElapsedMs = SystemClock.elapsedRealtime()),
                )
            }
            delay(QUICK_RESULT_MS)
            _state.update { it.copy(quickCheck = null) }
        }
    }

    private enum class Node { INTERNET, SERVER, ORIGIN }

    private class CheckTargets(val server: String?, val origin: String?)

    private class NodeResult(val ok: Boolean, val latencyMs: Long, val all: List<EndpointProbeResult>, val missing: Boolean = false)

    private fun checkTargets(): CheckTargets {
        val server = sessionStore.load()?.serverUrl?.let { url ->
            ru.e1173.nookast.auth.ServerAddress.normalize(url).getOrNull()?.resolve(PinePodsHealthClient.CHECK_PATH)?.toString()
        }
        val origin = originUrl(controller?.currentMediaItem).takeUnless { _state.value.isLocalSource }
        return CheckTargets(server, origin)
    }

    /** The internet: Google or Yandex, whichever answers (see [runExtendedDiagnostics]). */
    private suspend fun probeInternet(): NodeResult = withContext(Dispatchers.IO) {
        val both = listOf(StreamReachabilityClient.CONNECTIVITY_CHECK_URL, StreamReachabilityClient.YANDEX_CHECK_URL)
            .map { url -> async { reachabilityClient.probe(url) } }
            .awaitAll()
        val ok = both.filter(EndpointProbeResult::isAvailable)
        NodeResult(ok.isNotEmpty(), ok.minOfOrNull(EndpointProbeResult::latencyMs) ?: 0L, both)
    }

    private suspend fun probeEach(targets: CheckTargets, onResult: (Node, NodeResult) -> Unit) = coroutineScope {
        launch { onResult(Node.INTERNET, probeInternet()) }
        targets.server?.let { url ->
            launch {
                val r = withContext(Dispatchers.IO) { reachabilityClient.probe(url, probeHeaders(url)) }
                onResult(Node.SERVER, NodeResult(r.isAvailable, r.latencyMs, listOf(r)))
                if (r.isAvailable) refreshServerHealth(url)
            }
        }
        targets.origin?.let { url ->
            launch {
                val r = withContext(Dispatchers.IO) { reachabilityClient.probe(url, probeHeaders(url)) }
                onResult(Node.ORIGIN, NodeResult(r.isAvailable, r.latencyMs, listOf(r), r.saysFileMissing()))
            }
        }
    }

    /** Asked only after the instance check passed. It changes words, never the source: sound goes on as it was (PP-04). */
    private suspend fun serverHealth(serverUrl: String): ServerHealth = withContext(Dispatchers.IO) {
        serverUrl.toHttpUrlOrNull()?.let(healthClient::health) ?: ServerHealth.UNKNOWN
    }

    /** On its own job: a stuck server answers in up to 24 s, and the stream check of the next episode must not wait for it. */
    private fun refreshServerHealth(serverUrl: String) {
        healthJob?.cancel()
        healthJob = actionScope.launch {
            val health = serverHealth(serverUrl)
            _state.update {
                // The server stopped answering meanwhile: that is the newer and the stronger word.
                if (it.probes.server.status == ProbeStatus.FAIL) it else it.copy(probes = it.probes.copy(server = it.probes.server.copy(health = health)))
            }
        }
    }

    private fun applyProbe(node: Node, result: NodeResult) {
        _state.update {
            val p = it.probes
            it.copy(
                probes = when (node) {
                    Node.INTERNET -> p.copy(internet = p.internet.answered(result.ok, result.latencyMs))
                    Node.SERVER -> p.copy(server = p.server.answered(result.ok, result.latencyMs))
                    Node.ORIGIN -> p.copy(origin = p.origin.answered(result.ok, result.latencyMs, result.missing))
                },
            )
        }
    }

    /** Media3's estimate of the network's speed (DEC-069); 0 while unknown. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun bandwidthEstimate(): Long = runCatching { androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(getApplication()).bitrateEstimate }.getOrDefault(0L)

    /** The episode's own file on its host: the RSS enclosure, never the PinePods copy. */
    private fun originUrl(item: MediaItem?): String? {
        val extras = item?.mediaMetadata?.extras ?: return null
        val session = sessionStore.load()
        return listOfNotNull(extras.getString(EXTRA_PRIMARY_MEDIA_URL), extras.getString(EXTRA_FALLBACK_MEDIA_URL))
            .firstOrNull { url -> session == null || !MediaSourceResolver.isPinePodsMediaRequest(session.serverUrl, url) }
    }

    /** Without internet a portal or a router answers 404 for the host (DEC-081). */
    private fun EndpointProbeResult.saysFileMissing() = fileMissing && internetValidated()

    private fun internetValidated(): Boolean =
        runCatching { connectivity?.getNetworkCapabilities(connectivity.activeNetwork) }.getOrNull()
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    /**
     * The player's error, if it belongs to the current item: a skip to another episode keeps the old error
     * until the next prepare, and it says nothing of the new one.
     */
    private fun ownErrorCode(player: Player): Int? {
        val error = player.playerError
        if (error == null) {
            failedMediaId = null
            return null
        }
        val mediaId = player.currentMediaItem?.mediaId
        if (failedMediaId == null) failedMediaId = mediaId
        return error.errorCode.takeIf { failedMediaId == mediaId }
    }

    /** [playbackIntended] for the current item. */
    private fun Player.playbackIntended(): Boolean {
        val scheme = currentMediaItem?.localConfiguration?.uri?.scheme
        return playbackIntended(isPlaying, playWhenReady, playbackState, remote = scheme == "https" || scheme == "http", failed = playerError != null)
    }

    /** No validated network means no internet at once; its return checks the internet again. */
    private fun refreshInternet() {
        val validated = internetValidated()
        actionScope.launch {
            // «No connection» follows the network both ways at once, not at the next player event.
            if (_state.value.waitingForNetwork == validated || (_state.value.error == PlaybackError.NO_CONNECTION) == validated) {
                controller?.let(::publishPlayerState)
            }
            val before = _state.value.probes.internet.status
            if (!validated && before != ProbeStatus.FAIL) {
                _state.update { it.copy(probes = it.probes.copy(internet = it.probes.internet.answered(false, 0L))) }
            } else if (validated && before == ProbeStatus.FAIL) {
                // Checks begun without the network would answer for the outage: they start again.
                probeJob?.cancel()
                healthJob?.cancel()
                lastProbeStartedElapsedMs = 0
                diagnosticsJob?.cancel()
                // What was learnt offline describes the outage: the host's «unreachable» and the player's
                // wait start over, else «Хост недоступен» flashes until the check answers (curator 5.12).
                originWaitStartedElapsedMs = 0
                _state.update {
                    if (it.streamReachability == StreamReachability.LOCAL || it.streamReachability == StreamReachability.IDLE) {
                        it.copy(originStalled = false)
                    } else {
                        it.copy(streamReachability = StreamReachability.CHECKING, originStalled = false)
                    }
                }
                runExtendedDiagnostics()
            }
        }
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        // A jump of any kind: the shown position takes the player's at once, even a short step back.
        positionSmoother.reset()
        // A seek: the runway keeps quiet for its first 15 s, as after a start.
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            runwayWatch.restart(SystemClock.elapsedRealtime())
            loadStallWatch.restart()
        }
    }

    private suspend fun autoCompletePreviousEpisodeIfEligible(nextEpisodeId: Int) {
        if (!playbackPreferences.autoMarkPlayedNearEndEnabled) return
        val mediaController = controller ?: return
        val currentItem = mediaController.currentMediaItem ?: return
        val currentEpisodeId = currentItem.mediaId.toIntOrNull() ?: return
        if (currentEpisodeId <= 0) return
        val extras = currentItem.mediaMetadata.extras
        val controllerDurationMs = mediaController.duration
            .takeIf { it != C.TIME_UNSET && it > 0 }
            ?: extras?.getLong(EXTRA_DURATION_MS, 0)?.takeIf { it > 0 }
        val controllerPositionMs = mediaController.currentPosition.coerceAtLeast(0)
        val currentTitle = currentItem.mediaMetadata.title?.toString().orEmpty()
        val currentPodcastName = currentItem.mediaMetadata.artist?.toString().orEmpty()
        val currentArtworkUrl = currentItem.artworkSourceUrl()
        val currentMediaUrl = extras?.getString(EXTRA_PRIMARY_MEDIA_URL)
            ?: extras?.getString(EXTRA_FALLBACK_MEDIA_URL)
            ?: currentItem.localConfiguration?.uri?.toString().orEmpty()
        val currentDescription = extras?.getString(EXTRA_DESCRIPTION).orEmpty()
        val currentPublishedAt = extras?.getString(EXTRA_PUBLISHED_AT).orEmpty()
        val now = clock.millis()
        val context = withContext(Dispatchers.IO) {
            val persisted = database.offlineCacheDao().getCurrentPlaybackContext()
                ?.takeIf { it.pinePodsEpisodeId == currentEpisodeId }
            val cached = if (persisted == null && currentEpisodeId > 0) {
                database.offlineCacheDao().findEpisodeByPinePodsId(currentEpisodeId)
            } else {
                null
            }
            val base = persisted ?: cached?.let { episode ->
                CurrentPlaybackContextEntity(
                    episodeCacheKey = episode.cacheKey,
                    pinePodsEpisodeId = episode.pinePodsEpisodeId,
                    podcastId = episode.podcastId,
                    episodeTitle = episode.title,
                    podcastName = episode.podcastName,
                    artworkUrl = episode.artworkUrl,
                    mediaUrl = episode.mediaUrl,
                    description = episode.description,
                    publishedAt = episode.publishedAt,
                    positionMs = controllerPositionMs,
                    durationMs = controllerDurationMs,
                    completed = episode.completed,
                    updatedAtEpochMs = now,
                )
            } ?: CurrentPlaybackContextEntity(
                episodeCacheKey = pinePodsEpisodeCacheKey(currentEpisodeId),
                pinePodsEpisodeId = currentEpisodeId.takeIf { it > 0 },
                podcastId = null,
                episodeTitle = currentTitle,
                podcastName = currentPodcastName,
                artworkUrl = currentArtworkUrl,
                mediaUrl = currentMediaUrl,
                description = currentDescription,
                publishedAt = currentPublishedAt,
                positionMs = controllerPositionMs,
                durationMs = controllerDurationMs,
                completed = false,
                updatedAtEpochMs = now,
            )
            base.copy(
                positionMs = controllerPositionMs,
                durationMs = controllerDurationMs ?: persisted?.durationMs,
                updatedAtEpochMs = now,
            )
        }
        val episodeId = context.pinePodsEpisodeId
        if (!shouldAutoCompletePreviousEpisode(
                enabled = true,
                previousEpisodeId = episodeId ?: rssLocalPlaybackId(context.episodeCacheKey),
                nextEpisodeId = nextEpisodeId,
                positionMs = context.positionMs,
                durationMs = context.durationMs,
                alreadyCompleted = context.completed,
                remainingMinutesThreshold = playbackPreferences.autoMarkPlayedRemainingMinutes,
            )
        ) {
            return
        }
        val completedContext = context.copy(
            positionMs = context.durationMs ?: context.positionMs,
            completed = true,
            updatedAtEpochMs = now,
        )
        withContext(Dispatchers.IO) {
            if (episodeId != null) {
                syncStore.recordCompletionAndRemoveFromQueue(
                    progress = ProgressMutation(
                        episodeId = episodeId,
                        positionMs = completedContext.positionMs,
                        durationMs = completedContext.durationMs,
                        cause = ProgressCause.COMPLETE,
                        recordedAtEpochMs = now,
                    ),
                    removal = QueueMutation.Remove(
                        episodeId = episodeId,
                        operationId = UUID.randomUUID().toString(),
                    ),
                    createdAtEpochMs = now,
                    completedContext = completedContext,
                )
            } else {
                syncStore.stageDeferredCompletionAndQueueRemoval(
                    episodeCacheKey = context.episodeCacheKey,
                    positionMs = completedContext.positionMs,
                    durationMs = completedContext.durationMs,
                    createdAtEpochMs = now,
                )
                database.offlineCacheDao().upsertCurrentPlaybackContext(completedContext)
            }
        }
        if (episodeId != null) SyncWorkScheduler.enqueueImmediate(getApplication())
    }

    private fun MediaItem.resumePositionMs(): Long =
        mediaMetadata.extras?.getLong(EXTRA_RESUME_POSITION_MS, 0) ?: 0

    private var finishedShown = false

    private fun publishPlayerState(player: Player, fromTicker: Boolean = false) {
        pendingOpen?.let { pending ->
            // Until the controller holds the opened episode, its callbacks describe the old one.
            if (player.currentMediaItem?.mediaId != pending.episodeId.toString()) return
            pendingOpen = null
        }
        val item = player.currentMediaItem
        val sourceUri = item?.localConfiguration?.uri
        val technicalInfoSource = sourceUri?.toString()
        val technicalInfoSourceChanged = technicalInfoSource != activeTechnicalInfoSource
        if (technicalInfoSourceChanged) {
            activeTechnicalInfoSource = technicalInfoSource
            mediaTechnicalInfoJob?.cancel()
        }
        val remoteSourceUrl = sourceUri?.toString()?.takeIf {
            sourceUri.scheme == "https" || sourceUri.scheme == "http"
        }
        val sourceChanged = remoteSourceUrl != activeSourceUrl
        if (sourceChanged) {
            activeSourceUrl = remoteSourceUrl
            originWaitStartedElapsedMs = 0
            probeJob?.cancel()
            lastProbeStartedElapsedMs = 0
            sourceAnswered = false
            streamFullyCached = false
            cacheCheckedAtEnd = false
            cacheCheckJob?.cancel()
            cacheCheckJob = null
        }
        // The host has answered once its bytes came over the network for this item, loaded ahead
        // included: a READY alone may come from the cached beginning (DEC-077) while the host is down
        // (BL-012). The service forgets the answer when the item is left or fails on the network.
        if (!sourceAnswered && remoteSourceUrl != null && pinePodsHealthUrl(remoteSourceUrl) == null &&
            UpstreamTransfers.shared.answered(remoteSourceUrl)
        ) {
            sourceAnswered = true
        }
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: item?.mediaMetadata?.extras?.getLong(EXTRA_DURATION_MS, 0)
            ?: 0
        val trackKbps = if (player.isCommandAvailable(Player.COMMAND_GET_TRACKS)) {
            selectedAudioKbps(player.currentTracks)
        } else {
            null
        }
        val position = player.currentPosition.coerceAtLeast(0)
        val localSource = sourceUri?.scheme == "file"
        val originStalled = originStalled(player, remoteSourceUrl)
        val waitingForNetwork = waitingForNetwork(player, remoteSourceUrl != null)
        val bufferedAhead = if (localSource && duration > 0) {
            duration - position
        } else {
            player.bufferedPosition.coerceAtLeast(position) - position
        }.coerceAtLeast(0)
        val shownPosition = positionSmoother.next(
            item?.mediaId,
            position,
            player.isPlaying,
            player.playbackParameters.speed,
            SystemClock.elapsedRealtime(),
        ).let { if (duration > 0) it.coerceAtMost(duration) else it }
        _position.value = PlaybackPosition(
            episodeId = item?.mediaId?.toIntOrNull(),
            positionMs = shownPosition,
            durationMs = duration.coerceAtLeast(0),
            bufferedAheadMs = bufferedAhead,
        )
        // DEC-069: the runway at the line, the network's speed and the hosts of the card.
        val now = SystemClock.elapsedRealtime()
        val playingNow = player.isPlaying
        if (item?.mediaId?.toIntOrNull() != _state.value.currentEpisodeId || (playingNow && !wasPlaying)) {
            runwayWatch.restart(now)
            loadStallWatch.restart()
        }
        wasPlaying = playingNow
        // A fully cached episode needs no network either: no runway warning near its end.
        val runway = runwayWatch.update(now, bufferedAhead, playingNow, localSource || streamFullyCached)
        // Bytes stopped while the player loads: the source is checked now, not at the next periodic probe (BL-009).
        // Only this item's load counts: buffered to its end, the player loads the next one. And a host that
        // has not sent its first byte yet is slow to answer, not cut off: a probe then would only mark it.
        val itemDurationMs = player.duration
        val loadingThisItem = player.isLoading && (itemDurationMs == C.TIME_UNSET || itemDurationMs <= 0 || player.bufferedPosition < itemDurationMs)
        val hostAwaited = remoteSourceUrl != null && pinePodsHealthUrl(remoteSourceUrl) == null && !sourceAnswered
        if (loadStallWatch.update(now, playingNow && loadingThisItem && !hostAwaited && !localSource && !streamFullyCached, player.bufferedPosition)) {
            if (scheduleStreamProbe(force = true)) {
                getApplication<Application>().appGraph.controlJournal.record(ru.e1173.nookast.diagnostics.ControlJournal.Category.PLAYER) {
                    "load stalled ${LoadStallWatch.STALL_MS / 1_000} s: source check"
                }
            } else {
                // Another check is running or just ran: this stall asks again on the next tick.
                loadStallWatch.askAgain()
            }
        }
        val bandwidth = bandwidthEstimate()
        val originHost = originUrl(item)?.let(Uri::parse)?.host.orEmpty()
        val finished = item != null && PlaybackActivity.finishedEpisodeId?.toString() == item.mediaId
        // Played again, a finished episode is no longer shown as played.
        val startedOver = finishedShown && !finished
        finishedShown = finished
        val serverHost = sessionStore.load()?.serverUrl?.let { ru.e1173.nookast.auth.ServerAddress.normalize(it).getOrNull()?.host }.orEmpty()
        _state.update {
            val episodeId = item?.mediaId?.toIntOrNull()
            val episodeChanged = episodeId != it.currentEpisodeId
            it.copy(
                runway = runway,
                bandwidthBitsPerSecond = bandwidth,
                originHost = originHost,
                serverHost = serverHost,
                probes = if (sourceChanged || episodeChanged) it.probes.copy(origin = NodeProbe(), checkedAtElapsedMs = 0L) else it.probes,
                currentEpisodeId = episodeId,
                // Nothing follows an episode from outside the queue by itself (DEC-105).
                followingEpisodeId = player.followingEpisodeId().takeIf { PlaybackActivity.stopsAfterEpisodeId != episodeId },
                title = item?.mediaMetadata?.title?.toString().orEmpty(),
                podcastName = item?.mediaMetadata?.artist?.toString().orEmpty(),
                artworkUrl = item?.artworkSourceUrl().orEmpty(),
                // The intent, not the instant: a seek or micro-load keeps Pause on screen.
                isPlaying = player.playbackIntended(),
                // Only a wait the listener asked for shows (user, 31.10.2026): an episode opened from the
                // queue prepares quietly, and Play just starts once it is ready.
                // The wait between two tries of a failed source is a wait too.
                isBuffering = settledBuffering(player.playbackIntended() && !player.isPlaying) && !waitingForNetwork,
                waitingForNetwork = waitingForNetwork,
                positionMs = if (fromTicker && !episodeChanged) it.positionMs else shownPosition,
                durationMs = duration.coerceAtLeast(0),
                bufferedAheadMs = if (fromTicker && !episodeChanged) it.bufferedAheadMs else bufferedAhead,
                streamReachability = when {
                    item == null -> StreamReachability.IDLE
                    localSource -> StreamReachability.LOCAL
                    sourceChanged -> StreamReachability.CHECKING
                    else -> it.streamReachability
                },
                streamHost = remoteSourceUrl?.let(Uri::parse)?.host.orEmpty(),
                // The rescue is PinePods' download only: a stored copy's fallback is the RSS host itself.
                isUsingPinePodsFallback = item?.mediaMetadata?.extras
                    ?.getBoolean(EXTRA_USING_FALLBACK_MEDIA_SOURCE, false) == true &&
                    remoteSourceUrl != null && isServerDownload(remoteSourceUrl),
                fallbackByMemory = item?.mediaMetadata?.extras
                    ?.getBoolean(EXTRA_FALLBACK_BY_MEMORY, false)
                    ?: false,
                isServerCopySource = remoteSourceUrl != null && isServerStream(remoteSourceUrl),
                isOnServer = episodeId != null && serverDownloads.isOnServer(episodeId),
                serverDownload = episodeId?.let { id -> serverDownloads.progress.value[id] },
                originStalled = originStalled,
                sourceAnswered = sourceAnswered,
                streamFullyCached = streamFullyCached,
                isLocalSource = localSource,
                isMarkedPlayed = finished || (episodeId == it.currentEpisodeId && it.isMarkedPlayed && !startedOver),
                mediaSizeBytes = if (technicalInfoSourceChanged) null else it.mediaSizeBytes,
                bitrateKbps = when {
                    technicalInfoSourceChanged -> trackKbps
                    it.bitrateKbps != null -> it.bitrateKbps
                    it.mediaSizeBytes != null && duration > 0 ->
                        bitrateKbps(it.mediaSizeBytes, duration)
                    else -> trackKbps
                },
                nativeChapters = NativeChapters.state.value.takeIf { snapshot -> snapshot.mediaId == item?.mediaId }
                    ?.chapters.orEmpty(),
                feedChapters = if (episodeChanged) emptyList() else it.feedChapters,
                seekBackSeconds = playbackPreferences.seekBackSeconds,
                seekForwardSeconds = playbackPreferences.seekForwardSeconds,
                diagnosticResults = if (sourceChanged) emptyList() else it.diagnosticResults,
                error = stoppedError(ownErrorCode(player), player.playWhenReady, remoteSourceUrl != null, PlaybackActivity.lastErrorKind, ::internetValidated),
            )
        }
        item?.mediaId?.toIntOrNull()?.takeIf { it > 0 && it != feedChaptersEpisodeId }?.let(::loadFeedChapters)
        if (remoteSourceUrl != null) {
            // Whether the cache holds it all decides whether the host is asked at all (cache-fallback
            // curator, 6.12.2026: every seek sent the host a probe). The answer comes first, then the probe.
            // Only once loading stopped and the real duration is known: earlier the last span is not written yet.
            val bufferedToEnd = !streamFullyCached && !cacheCheckedAtEnd && !player.isLoading && player.duration > 0 &&
                position + bufferedAhead >= player.duration
            if (sourceChanged || bufferedToEnd) {
                // Buffered to the end, the whole file has passed through the cache: ask once more.
                if (bufferedToEnd) cacheCheckedAtEnd = true
                checkStreamCache(item, remoteSourceUrl, probeAfter = sourceChanged)
            } else {
                scheduleStreamProbe(force = false)
            }
        }
        if (technicalInfoSourceChanged && sourceUri != null) {
            scheduleMediaTechnicalInfo(sourceUri, duration.coerceAtLeast(0))
        }
    }

    // Podcasting 2.0 chapters (with their pictures) once per episode; PinePods reads the feed for
    // them, so the answer is kept for the session.
    private var feedChaptersEpisodeId: Int? = null
    private var feedChaptersJob: Job? = null
    private val feedChaptersCache = mutableMapOf<Int, List<PlaybackChapter>>()

    /** Feed chapters of any episode (the episode card), from the same session cache. */
    suspend fun episodeChapters(episodeId: Int): List<PlaybackChapter> = feedChaptersCache[episodeId] ?: withContext(Dispatchers.IO) {
        val session = sessionStore.load() ?: return@withContext null
        runCatching { EpisodeChapters.fetch(session, episodeId) }.getOrNull()
    }?.also { feedChaptersCache[episodeId] = it }.orEmpty()

    private fun loadFeedChapters(episodeId: Int) {
        feedChaptersEpisodeId = episodeId
        feedChaptersJob?.cancel()
        feedChaptersJob = actionScope.launch {
            val chapters = feedChaptersCache[episodeId] ?: withContext(Dispatchers.IO) {
                val session = sessionStore.load() ?: return@withContext null
                runCatching { EpisodeChapters.fetch(session, episodeId) }.getOrNull()
            }?.also { feedChaptersCache[episodeId] = it } ?: return@launch
            _state.update { if (it.currentEpisodeId == episodeId) it.copy(feedChapters = chapters) else it }
        }
    }

    private fun scheduleMediaTechnicalInfo(sourceUri: Uri, durationMs: Long) {
        val source = sourceUri.toString()
        mediaTechnicalInfoJob = actionScope.launch {
            val info = withContext(Dispatchers.IO) {
                when (sourceUri.scheme) {
                    "file" -> sourceUri.path?.let(::File)?.let {
                        MediaTechnicalInfoClient.fromLocalFile(it, durationMs)
                    }
                    "content" -> localContentSize(sourceUri)?.let {
                        MediaTechnicalInfo(it, bitrateKbps(it, durationMs))
                    }
                    // Asking PinePods' download endpoint for size starts another full origin
                    // download on the server; the player's own request is enough.
                    "http", "https" -> if (pinePodsHealthUrl(source) != null) null else mediaTechnicalInfoClient.fetch(
                        url = source,
                        headers = probeHeaders(source),
                        durationMs = durationMs,
                    )
                    else -> null
                }
            }
            if (activeTechnicalInfoSource != source || info == null) return@launch
            _state.update {
                it.copy(mediaSizeBytes = info.sizeBytes, bitrateKbps = info.bitrateKbps)
            }
        }
    }

    private fun localContentSize(uri: Uri): Long? = getApplication<Application>()
        .contentResolver
        .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
        ?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index).takeIf { it > 0 }
        }

    /**
     * Whether the cache holds all of [sourceUrl] (on IO, once per source and once more when the player
     * has buffered to the end). A fully cached episode plays without the network, so its host is not
     * probed; otherwise the start's probe follows when [probeAfter].
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun checkStreamCache(item: MediaItem?, sourceUrl: String, probeAfter: Boolean) {
        // Only the host's file: a cached server copy changes nothing about what the host does.
        val fromHost = pinePodsHealthUrl(sourceUrl) == null
        // The key the factory gave the item; the controller's copy may not carry it, so it is rebuilt.
        val key = item?.localConfiguration?.customCacheKey
            ?: item?.mediaId?.toIntOrNull()?.let { id -> StreamCacheKeys.forUrl(id, sourceUrl, sessionStore.load()?.serverUrl) }
        // A check replaced before it answered still owes its probe.
        val probe = probeAfter || (cacheCheckJob?.isActive == true && cacheProbeOwed)
        cacheProbeOwed = probe
        cacheCheckJob?.cancel()
        cacheCheckJob = actionScope.launch {
            val cached = fromHost && key != null && withContext(Dispatchers.IO) { EpisodeStreamCache.active?.hasCached(key) == true }
            // The cache asks no host, so only the memory of a recent failure can tell the listener about it.
            val hostDown = cached && withContext(Dispatchers.IO) { unreachableHosts.isUnreachable(sourceUrl) }
            if (activeSourceUrl != sourceUrl) return@launch
            streamFullyCached = cached
            _state.update { it.copy(streamFullyCached = cached, cachedHostDown = hostDown) }
            // The check is over: the probe it held back may go now.
            cacheCheckJob = null
            cacheProbeOwed = false
            if (!cached && probe) scheduleStreamProbe(force = true)
        }
    }

    /** Starts a check of the current source; false when none started (cached, another running, too soon). */
    private fun scheduleStreamProbe(force: Boolean): Boolean {
        val sourceUrl = activeSourceUrl ?: return false
        // The cache plays it: asking the host would only send it a request per seek.
        if (streamFullyCached || cacheCheckJob?.isActive == true) return false
        val now = SystemClock.elapsedRealtime()
        if (probeJob?.isActive == true) return false
        if (!force && now - lastProbeStartedElapsedMs < STREAM_PROBE_INTERVAL_MS) return false
        if (force && now - lastProbeStartedElapsedMs < MIN_FORCED_PROBE_INTERVAL_MS) return false
        lastProbeStartedElapsedMs = now
        probeJob = actionScope.launch {
            val result = withContext(Dispatchers.IO) {
                // PinePods' download endpoint fetches the whole episode before answering: probing
                // it timed out and reported a healthy server as unavailable. Its health check
                // answers in milliseconds and says what the indicator means.
                val healthUrl = pinePodsHealthUrl(sourceUrl)
                if (healthUrl != null) {
                    reachabilityClient.probe(healthUrl)
                } else {
                    reachabilityClient.probe(sourceUrl, probeHeaders(sourceUrl))
                }
            }
            if (activeSourceUrl != sourceUrl) return@launch
            val fromServer = pinePodsHealthUrl(sourceUrl) != null
            _state.update {
                val reach = if (result.isAvailable) StreamReachability.AVAILABLE else StreamReachability.UNAVAILABLE
                // The stream's own check is also its node's (DEC-069): the server for its copy, else the host.
                val node = (if (fromServer) it.probes.server else it.probes.origin).answered(result.isAvailable, result.latencyMs, !fromServer && result.saysFileMissing())
                it.copy(
                    streamReachability = reach,
                    streamHost = result.resolvedHost.ifBlank { result.requestedHost },
                    // Results of a check made before the status changed describe another moment: the card
                    // showed «no connection» over servers «available» (user, 14.11.2026).
                    diagnosticResults = if (reach != it.streamReachability) emptyList() else it.diagnosticResults,
                    probes = if (fromServer) it.probes.copy(server = node) else it.probes.copy(origin = node),
                )
            }
            // A source that does not answer may mean no internet at all: the pill then says so instead of
            // «Через сервер» (cache-fallback curator, 6.12.2026).
            // And a source that answers while the internet is marked down proves that mark stale.
            if (!result.isAvailable || _state.value.probes.internet.status == ProbeStatus.FAIL) {
                val internet = probeInternet()
                applyProbe(Node.INTERNET, internet)
            }
            if (fromServer && result.isAvailable) refreshServerHealth(sourceUrl)
            // Sound from the host: the server is checked beside it, so «Сервер недоступен» shows while sound plays.
            if (!fromServer) {
                checkTargets().server?.let { url ->
                    val server = withContext(Dispatchers.IO) { reachabilityClient.probe(url, probeHeaders(url)) }
                    _state.update { it.copy(probes = it.probes.copy(server = it.probes.server.answered(server.isAvailable, server.latencyMs))) }
                    if (server.isAvailable) refreshServerHealth(url)
                }
            }
        }
        return true
    }

    private fun startPositionUpdates() {
        positionJob?.cancel()
        positionJob = actionScope.launch {
            while (isActive) {
                // Only while a screen shows the position (plan 5.2): in the background nothing ticks.
                if (_position.subscriptionCount.value == 0) _position.subscriptionCount.first { it > 0 }
                controller?.let { publishPlayerState(it, fromTicker = true) }
                if (controller?.playWhenReady == true) scheduleStreamProbe(force = false)
                delay(500)
            }
        }
    }

    /**
     * DEC-023, step 4: the origin is unreachable for this device, so the server downloads the
     * episode and the player switches to its copy at the same position. The copy is temporary:
     * it is deleted from the server once the episode is played.
     */
    fun downloadCurrentToServer() {
        val episodeId = _state.value.currentEpisodeId?.takeIf { it > 0 } ?: return
        serverDownloads.requestTemporary(episodeId) {
            actionScope.launch { switchToServerCopy(episodeId) }
        }
        controller?.let(::publishPlayerState)
    }

    private suspend fun switchToServerCopy(episodeId: Int) {
        val player = controller ?: return
        if (player.currentMediaItem?.mediaId != episodeId.toString()) return
        val session = withContext(Dispatchers.IO) { sessionStore.load() } ?: return
        val entry = withContext(Dispatchers.IO) { itemFactory.findEntry(episodeId) } ?: return
        val positionMs = player.currentPosition.coerceAtLeast(0)
        val item = withContext(Dispatchers.IO) { itemFactory.mediaItem(entry, positionMs, session) }
        val index = player.currentMediaItemIndex
        if (index == C.INDEX_UNSET || player.currentMediaItem?.mediaId != episodeId.toString()) return
        player.replaceMediaItem(index, item)
        player.seekTo(index, positionMs)
        player.prepare()
        player.play()
        publishPlayerState(player)
    }

    /**
     * Whether a remote start has waited [NO_CONNECTION_AFTER_MS] for sound without internet (DEC-081):
     * buffering or failed while the listener wants it to play. The wait is counted from its first
     * moment; the screen is published again when the 30 s pass.
     */
    private fun waitingForNetwork(player: Player, remote: Boolean): Boolean {
        val waiting = remote && player.playbackIntended() && !player.isPlaying && player.playbackState != Player.STATE_READY
        if (!waiting) {
            networkWaitSinceElapsedMs = 0
            noConnectionRevealJob?.cancel()
            noConnectionRevealJob = null
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (networkWaitSinceElapsedMs == 0L) {
            networkWaitSinceElapsedMs = now
            noConnectionRevealJob?.cancel()
            noConnectionRevealJob = actionScope.launch {
                delay(NO_CONNECTION_AFTER_MS)
                controller?.let(::publishPlayerState)
            }
        }
        return noConnectionShown(networkWaitSinceElapsedMs, now, internetValidated())
    }

    /**
     * Whether the UI should show buffering: only once the player has been waiting for
     * [BUFFERING_REVEAL_MS] in a row, so starts, seeks and micro-loads don't flash the spinner.
     * The end of buffering shows at once.
     */
    private fun settledBuffering(raw: Boolean): Boolean {
        if (!raw) {
            bufferingSinceElapsedMs = 0
            bufferingRevealJob?.cancel()
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (bufferingSinceElapsedMs == 0L) {
            bufferingSinceElapsedMs = now
            bufferingRevealJob?.cancel()
            bufferingRevealJob = actionScope.launch {
                delay(BUFFERING_REVEAL_MS)
                controller?.let(::publishPlayerState)
            }
        }
        return now - bufferingSinceElapsedMs >= BUFFERING_REVEAL_MS
    }

    /**
     * DEC-023: offer the server download once the origin has kept the listener waiting for
     * [ORIGIN_STALL_OFFER_MS] since the first attempt, without waiting for timeouts and the
     * automatic rescue path. PinePods sources do not count: there is nothing to offer for them.
     */
    private fun originStalled(player: Player, remoteSourceUrl: String?): Boolean {
        val waiting = remoteSourceUrl != null && player.playbackIntended() &&
            player.playbackState != Player.STATE_READY && player.playbackState != Player.STATE_ENDED &&
            pinePodsHealthUrl(remoteSourceUrl) == null
        if (!waiting) {
            originWaitStartedElapsedMs = 0
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (originWaitStartedElapsedMs == 0L) originWaitStartedElapsedMs = now
        return now - originWaitStartedElapsedMs >= ORIGIN_STALL_OFFER_MS
    }

    private fun isServerStream(sourceUrl: String): Boolean {
        val session = sessionStore.load() ?: return false
        return MediaSourceResolver.isPinePodsStreamRequest(session.serverUrl, sourceUrl)
    }

    private fun isServerDownload(sourceUrl: String): Boolean {
        val session = sessionStore.load() ?: return false
        return MediaSourceResolver.isPinePodsDownloadRequest(session.serverUrl, sourceUrl)
    }

    private fun pinePodsHealthUrl(sourceUrl: String): String? {
        val session = sessionStore.load() ?: return null
        if (!MediaSourceResolver.isPinePodsMediaRequest(session.serverUrl, sourceUrl)) return null
        return sourceUrl.toUri().buildUpon()
            .encodedPath(PinePodsHealthClient.CHECK_PATH)
            .encodedQuery(null)
            .build()
            .toString()
    }

    private fun probeHeaders(sourceUrl: String): Map<String, String> {
        val session = sessionStore.load() ?: return emptyMap()
        if (!MediaSourceResolver.isPinePodsMediaRequest(session.serverUrl, sourceUrl)) {
            return emptyMap()
        }
        return mapOf("Api-Key" to session.apiKey)
    }

    override fun onCleared() {
        playbackPreferences.unregisterListener(preferencesListener)
        bestEffort { connectivity?.unregisterNetworkCallback(networkCallback) }
        quickJob?.cancel()
        connectJob?.cancel()
        positionJob?.cancel()
        probeJob?.cancel()
        healthJob?.cancel()
        diagnosticsJob?.cancel()
        mediaTechnicalInfoJob?.cancel()
        controller?.removeListener(this)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    companion object {
        private const val PENDING_OPEN_TIMEOUT_MS = 8_000L

        private const val ORIGIN_STALL_OFFER_MS = 15_000L

        // A hold on the pill shows its result for 2 s (DEC-069).
        private const val QUICK_RESULT_MS = 2_000L

        /** Buffering shorter than this (a start, a seek, a micro-load) shows no spinner (user, 27.10.2026). */
        internal const val BUFFERING_REVEAL_MS = 1_500L
        const val EXTRA_RESUME_POSITION_MS = "ru.e1173.nookast.extra.RESUME_POSITION_MS"
        const val EXTRA_DURATION_MS = "ru.e1173.nookast.extra.DURATION_MS"
        const val EXTRA_PRIMARY_MEDIA_URL = "ru.e1173.nookast.extra.PRIMARY_MEDIA_URL"
        const val EXTRA_FALLBACK_MEDIA_URL = "ru.e1173.nookast.extra.FALLBACK_MEDIA_URL"
        const val EXTRA_PINEPODS_MEDIA_URL = "ru.e1173.nookast.extra.PINEPODS_MEDIA_URL"
        const val EXTRA_FALLBACK_ARTWORK_URL = "ru.e1173.nookast.extra.FALLBACK_ARTWORK_URL"
        const val EXTRA_ARTWORK_URL = "ru.e1173.nookast.extra.ARTWORK_URL"
        const val EXTRA_DESCRIPTION = "ru.e1173.nookast.extra.DESCRIPTION"
        const val EXTRA_PUBLISHED_AT = "ru.e1173.nookast.extra.PUBLISHED_AT"
        const val EXTRA_FALLBACK_BY_MEMORY = "ru.e1173.nookast.extra.FALLBACK_BY_MEMORY"
        const val EXTRA_USING_FALLBACK_MEDIA_SOURCE =
            "ru.e1173.nookast.extra.USING_FALLBACK_MEDIA_SOURCE"
        private const val STREAM_PROBE_INTERVAL_MS = 60_000L
        private const val MIN_FORCED_PROBE_INTERVAL_MS = 5_000L
    }
}

internal fun shouldAutoCompletePreviousEpisode(
    enabled: Boolean,
    previousEpisodeId: Int,
    nextEpisodeId: Int,
    positionMs: Long,
    durationMs: Long?,
    alreadyCompleted: Boolean,
    remainingMinutesThreshold: Int,
): Boolean {
    if (!enabled || alreadyCompleted) return false
    if (previousEpisodeId == 0 || previousEpisodeId == nextEpisodeId) return false
    val duration = durationMs?.takeIf { it > 0 } ?: return false
    val position = positionMs.coerceAtLeast(0)
    if (position <= 0 || position >= duration) return false
    val thresholdMs = remainingMinutesThreshold.coerceIn(
        PlaybackPreferences.MIN_AUTO_MARK_PLAYED_REMAINING_MINUTES,
        PlaybackPreferences.MAX_AUTO_MARK_PLAYED_REMAINING_MINUTES,
    ) * 60_000L
    return duration - position <= thresholdMs
}
