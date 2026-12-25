package ru.e1173.nookast.player

import androidx.core.net.toUri
import android.app.PendingIntent
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.Metadata
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.CommandButton
import ru.e1173.nookast.designsystem.seekIconRes
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import kotlin.math.roundToInt
import kotlin.math.absoluteValue
import ru.e1173.nookast.MainActivity
import ru.e1173.nookast.R
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.app.storageErrorHandler
import ru.e1173.nookast.app.survivingStorageErrors
import ru.e1173.nookast.core.errors.bestEffort
import ru.e1173.nookast.core.network.HttpClients
import ru.e1173.nookast.core.session.SessionRepository
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.data.local.CurrentPlaybackContextEntity
import ru.e1173.nookast.data.local.pinePodsEpisodeCacheKey
import ru.e1173.nookast.data.local.rssLocalPlaybackId
import ru.e1173.nookast.data.remote.MediaSourceResolver
import ru.e1173.nookast.data.remote.MediaSourceCandidates
import ru.e1173.nookast.diagnostics.ControlJournal
import ru.e1173.nookast.diagnostics.ControlJournalFormat
import ru.e1173.nookast.core.sync.PlaybackSessions
import ru.e1173.nookast.core.sync.reporting
import ru.e1173.nookast.offline.EpisodeDownloadManager
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation
import ru.e1173.nookast.sync.SyncWorkScheduler
import ru.e1173.nookast.ui.descriptionChapterList

/**
 * Owns the process-wide player and publishes it to Android system and legacy media controllers.
 * Media items and podcast-specific command mapping are connected in the player vertical slice.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackService : MediaLibraryService(), Player.Listener {
    private var mediaLibrarySession: MediaLibrarySession? = null
    private lateinit var compatibilityRegistry: MediaCompatibilityRegistry
    private lateinit var database: SyncDatabase
    private lateinit var syncStore: SyncStore

    /** Media ID whose playback really started in this process (§5.2); null until then. */
    @Volatile
    private var engagedMediaId: String? = null

    /** The next SEEK discontinuity comes from the app restoring a position, not the user. */
    private var appSeekPending = false

    // A host source that failed in a way that blocks the host ([isHostBlocked]): marked unreachable only
    // once PinePods plays the same episode instead, so a dead network marks nothing (Q-29).
    private var pendingHostFailure: Pair<String, String>? = null
    private lateinit var sessionStore: SessionRepository
    private lateinit var downloadManager: EpisodeDownloadManager
    private lateinit var streamCache: EpisodeStreamCache
    private lateinit var itemFactory: PlaybackItemFactory
    private var queuePlaylistFollower: QueuePlaylistFollower? = null
    private lateinit var playbackPreferences: PlaybackPreferences
    private lateinit var connectivityManager: ConnectivityManager

    // The app's own sound processing (audio rework З, DEC-060).
    private val soundProcessor = SoundProcessor()
    private var soundController: SoundController? = null
    private var skipController: SkipController? = null
    private lateinit var mediaDeviceIdentity: MediaDeviceIdentity
    private val carSkipKeyMapper = CarSkipKeyMapper()
    private val replayDetector = ReplayDetector()
    private val controlReadApi = ru.e1173.nookast.core.sync.PinePodsSyncApi()
    private var controlReadJob: Job? = null
    private var controlReadMediaId: String? = null

    // The next control read follows this device's own long pause: it may only offer (see decideStartRead).
    private var resumedHereAfterPause = false

    // The rewind after a long break (BL-120, SYNC.md §5.10a); all of it lives on the player's thread.
    private val syncClock by lazy { ru.e1173.nookast.core.sync.AndroidSyncClock(this) }
    private val lastHeard by lazy { LastHeardStore(getSharedPreferences(LastHeardStore.NAME, Context.MODE_PRIVATE), syncClock) }

    /** The item whose start is decided: only from then on may its playing count as "heard now". */
    private var heardMediaId: String? = null
    private var heardMarkedElapsedMs = 0L

    /** The place the rewind left, until playback comes back to it. */
    private var rewoundFromMs: Long? = null
    private var userSeeks = 0
    private var rewindEventId: Long? = null

    private var followSeekPending = false

    /** The source the same item moves to, until its transition arrives: see [isOwnSourceSwitch]. */
    private var switchingToUrl: String? = null
    private var pausedAtElapsedMs = 0L
    private var finalProgressWritten = false

    private val journal: ControlJournal by lazy { appGraph.controlJournal }
    private val metadataBroadcast by lazy { appGraph.legacyMetadataBroadcast }
    private var audioManager: AudioManager? = null
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            addedDevices.forEach { device ->
                journal.record(ControlJournal.Category.AUDIO) {
                    "device added ${ControlJournalFormat.audioDevice(device)}"
                }
            }
            soundController?.routeChanged()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            removedDevices.forEach { device ->
                journal.record(ControlJournal.Category.AUDIO) {
                    "device removed ${ControlJournalFormat.audioDevice(device)}"
                }
            }
            soundController?.routeChanged()
        }
    }
    private val playbackPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when {
                PlaybackPreferences.isSeekPreference(key) -> playerScope.launch {
                    val player = mediaLibrarySession?.player as? ExoPlayer ?: return@launch
                    player.setSeekBackIncrementMs(playbackPreferences.seekBackSeconds * 1_000L)
                    player.setSeekForwardIncrementMs(playbackPreferences.seekForwardSeconds * 1_000L)
                    mediaLibrarySession?.setMediaButtonPreferences(seekButtons())
                }
                // «Prepare episodes on mobile data» (Q-32) and anything else: the preload follows.
                else -> playerScope.launch { updatePreload() }
            }
        }

    // Media3 players are thread-confined to the Looper on which they were created.
    // Player state is sampled on Main; database and network work stays on IO.
    private val playerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + storageErrorHandler("player"))
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + storageErrorHandler("player write"))

    // Browser and controller requests: concurrent, read-only Room work answered via futures.
    private val libraryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + storageErrorHandler("library"))
    private lateinit var progressWriter: PlaybackProgressWriter
    private var periodicProgressJob: Job? = null
    private var contextWriteJob: Job? = null
    private var recoveryRetryJob: Job? = null
    private var trackedMediaItem: MediaItem? = null
    private val attemptedMediaUrls = linkedSetOf<String>()
    private lateinit var unreachableHosts: UnreachableHosts
    private var recoveryPending = false

    // The item whose network answer UpstreamTransfers holds (BL-012).
    private var answerItemUrl: String? = null
    private var recoveryAttempt = 0
    private var networkCallbackRegistered = false
    private var keepCompletedContextOnEmptyTransition = false
    private var finishedInPlace: FinishedInPlace? = null

    @Volatile
    private var seenNetwork: Network? = null

    // The last VALIDATED report and its network, read and written on the player's thread.
    private var validatedNetwork: Network? = null
    private var networkValidated: Boolean? = null

    // When the current recovery began (elapsed realtime), 0 while none runs.
    private var recoveryStartedElapsedMs = 0L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            journal.record(ControlJournal.Category.DEVICE, "network available")
            // Android delivers the current network right after registration: that is the network the
            // episode is starting on, not a new route, and must not compete with its start.
            val previous = seenNetwork
            seenNetwork = network
            if (previous == null || previous == network) {
                playerScope.launch { retryCurrentSourceForNewNetwork() }
                return
            }
            // Another route (Q-32): old connections and minute-long host hints belong to the last one.
            HttpClients.evictIdleConnections()
            ProbeHints.shared.clearAll()
            playerScope.launch {
                retryCurrentSourceForNewNetwork()
                updatePreload()
                warmNext(force = true)
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: android.net.NetworkCapabilities) {
            val validated = capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            playerScope.launch {
                // Metered or not may change on the same network (a hotspot): the preload follows (Q-32).
                updatePreload()
                val before = if (validatedNetwork == network) networkValidated else null
                validatedNetwork = network
                networkValidated = validated
                if (before == validated) return@launch
                journal.record(ControlJournal.Category.DEVICE) { "network validated=$validated" }
                // Wi-Fi that gets its internet back stays the same network: no onAvailable comes (DEC-081).
                if (retriesOnValidation(before, validated)) retryCurrentSourceForNewNetwork()
            }
        }

        override fun onLost(network: Network) {
            journal.record(ControlJournal.Category.DEVICE, "network lost")
            HttpClients.evictIdleConnections()
            playerScope.launch {
                val player = mediaLibrarySession?.player ?: return@launch
                if (player.playWhenReady && player.currentMediaItem?.isRemoteMedia() == true) {
                    recoveryPending = true
                }
            }
        }
    }

    /**
     * Ignition off in the car (user request 25.10.2026): the modem may go before the pause. The
     * screen turning off or a shutdown is the last moment the network may still be up, so the
     * current position is written and delivered at once. All events go to the control journal to
     * learn the real order on the head unit.
     */
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            journal.record(ControlJournal.Category.DEVICE) { "power ${intent.action}" }
            if (intent.action == Intent.ACTION_SCREEN_OFF || intent.action == Intent.ACTION_SHUTDOWN) {
                playerScope.launch {
                    val player = mediaLibrarySession?.player ?: return@launch
                    // The head unit may pause first and darken a moment later.
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (!player.playWhenReady && pausedAtElapsedMs != 0L && now - pausedAtElapsedMs < PAUSE_BEFORE_DARK_MS) {
                        playingAtPowerOffElapsedMs = now
                    }
                    if (player.isPlaying || player.playWhenReady) {
                        playingAtPowerOffElapsedMs = android.os.SystemClock.elapsedRealtime()
                        persistProgress(ProgressCause.PAUSE)
                        persistPlaybackContext(completed = false)
                    }
                }
            }
            if (intent.action == Intent.ACTION_SCREEN_ON) playerScope.launch { resumeAfterIgnition() }
        }
    }

    // When the head unit went dark while playing (ignition off), in memory only.
    private var playingAtPowerOffElapsedMs = 0L

    /**
     * Ignition on (user, 29.10.2026: playback did not come back): the head unit pauses the player
     * when it goes dark and only wakes the screen later. If it was playing then, it plays on, within
     * 12 hours. Only on a recognised head unit, so a phone never starts playing by itself.
     */
    private fun resumeAfterIgnition() {
        val since = playingAtPowerOffElapsedMs
        playingAtPowerOffElapsedMs = 0L
        if (since == 0L || detectBuiltInMediaProfileId(mediaDeviceIdentity) == null) return
        val player = mediaLibrarySession?.player ?: return
        val away = android.os.SystemClock.elapsedRealtime() - since
        journal.record(ControlJournal.Category.DEVICE) { "ignition on after ${away / 1_000}s playing=${player.isPlaying} items=${player.mediaItemCount}" }
        if (player.isPlaying || player.mediaItemCount == 0 || away > RESUME_AFTER_IGNITION_MS) return
        // It ended meanwhile: nothing was interrupted.
        if (finishedInPlace?.holdsCurrent == true) return
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    override fun onCreate() {
        super.onCreate()
        // The status bar shows the app's own mark, not Media3's generic note (user, 29.10.2026).
        setMediaNotificationProvider(
            androidx.media3.session.DefaultMediaNotificationProvider.Builder(this).build().apply {
                setSmallIcon(ru.e1173.nookast.R.drawable.ic_notification_nookast)
            },
        )
        compatibilityRegistry = MediaCompatibilityRegistry.load(this)
        mediaDeviceIdentity = currentMediaDeviceIdentity(this)
        database = SyncDatabase.open(this)
        syncStore = SyncStore(database)
        progressWriter = PlaybackProgressWriter(syncStore, database.offlineCacheDao(), ioScope) { SyncWorkScheduler.enqueueImmediate(this) }
        sessionStore = appGraph.session

        playbackPreferences = PlaybackPreferences(this)
        playbackPreferences.registerListener(playbackPreferenceListener)
        downloadManager = appGraph.downloads
        unreachableHosts = UnreachableHosts.of(this)
        itemFactory = PlaybackItemFactory(database, downloadManager, appGraph.serverDownloads::isOnServer, unreachableHosts::isUnreachable, appGraph::podcastSkipOf)
        ioScope.launch { PlaybackMediaCache.prepare(this@PlaybackService) }
        val memoryBudgetBytes = PlaybackMediaCache.memoryBudgetBytes(
            playbackPreferences.aheadCacheMegabytes,
            PlaybackMediaCache.heapMegabytes(this),
        )
        // Every network byte under the cache is reported, so the pill tells the host's answer from
        // a start out of the cache (BL-012).
        val upstreamFactory = UpstreamTransfers.shared.listening(ResolvingDataSource.Factory(
            playbackNetworkDataSourceFactory(this) { uri ->
                val session = sessionStore.load()
                session != null &&
                    MediaSourceResolver.isPinePodsDownloadRequest(session.serverUrl, uri.toString())
            },
            object : ResolvingDataSource.Resolver {
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                    val session = sessionStore.load() ?: return dataSpec
                    if (!MediaSourceResolver.isPinePodsMediaRequest(
                            session.serverUrl,
                            dataSpec.uri.toString(),
                        )
                    ) {
                        return dataSpec
                    }
                    val withHeader = dataSpec.withAdditionalHeaders(
                        mapOf(PINEPODS_API_KEY_HEADER to session.apiKey),
                    )
                    if (!MediaSourceResolver.isPinePodsStreamRequest(session.serverUrl, dataSpec.uri.toString())) {
                        return withHeader
                    }
                    // `/api/data/stream` reads its key only from the query (DEC-023); the RSS key is
                    // added here, at request time, so it never sits in a MediaItem. The cache key
                    // stays the URI without it.
                    val streamKey = appGraph.serverDownloads.streamKey() ?: return withHeader
                    return withHeader.withUri(
                        dataSpec.uri.buildUpon().appendQueryParameter("api_key", streamKey).build(),
                    )
                }

                override fun resolveReportedUri(uri: Uri): Uri = uri.withoutQueryParameter("api_key")
            },
        ))
        streamCache = EpisodeStreamCache(this, upstreamFactory, libraryScope)
        EpisodeStreamCache.active = streamCache
        // The player's buffer in RAM: the byte budget stops loading ahead, and the last 30 minutes
        // are kept behind the position. Everything streamed also lands in the disk cache (Q-29).
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                PlaybackMediaCache.MAX_AHEAD_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .setBackBuffer(PlaybackMediaCache.BACK_BUFFER_MS, true)
            .setTargetBufferBytes(memoryBudgetBytes)
            // The retained back buffer counts toward the byte target: with a high-bitrate episode (RGC,
            // 320 kbps: 30 min = 72 MB) the target fills up and loading stopped until the buffer ran dry,
            // so playback stalled for a fetch (user, 9.11.2026: long loading in the car). Below the
            // minimum buffer time loading goes on regardless; that adds at most ~50 s of audio.
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    // Our processor first, then Media3's own silence skipper (never switched on, DEC-075) and Sonic for speed.
                    .setAudioProcessorChain(
                        androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain(
                            soundProcessor,
                        ),
                    )
                    .build()
        }
        val player = ExoPlayer.Builder(this)
            .setRenderersFactory(renderers)
            .setMediaSourceFactory(
                // Downloaded files are read directly: through the cache they were copied a second
                // time and filled it with what is already on disk (P-11).
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    RoutingDataSource.Factory(
                        // Every stream goes through the disk cache, keyed by episode and source, so an
                        // episode is fetched once (user 22.11.2026, Q-29).
                        // Resolved per source on a loader thread: opening the cache blocks (index read).
                        primary = androidx.media3.datasource.DataSource.Factory { streamCache.playbackFactory.createDataSource() },
                        alternate = DefaultDataSource.Factory(this),
                        useAlternate = { uri -> uri.scheme != "http" && uri.scheme != "https" },
                    ),
                ).setLoadErrorHandlingPolicy(
                    // A host that cannot be reached hands over to PinePods at once instead of after
                    // Media3's three retries (user 22.11.2026).
                    FastFallbackLoadErrorPolicy(::isNetworkValidated),
                ),
            )
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            // Keeps Wi-Fi and the CPU awake while streaming with the screen off (P-07).
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(playbackPreferences.seekBackSeconds * 1_000L)
            .setSeekForwardIncrementMs(playbackPreferences.seekForwardSeconds * 1_000L)
            .build()
        // Before the service itself: what it writes on a stop depends on whether the episode is over.
        finishedInPlace = FinishedInPlace(
            player = player,
            preferences = playbackPreferences,
            complete = {
                // The episode is over here: an answer still on its way would take the player back and undo "played" (S116).
                controlReadJob?.cancel()
                player.currentMediaItem?.mediaId?.let(::startDecided)
                val endMs = player.duration.takeIf { it != C.TIME_UNSET }
                    // Marked played before the sound was loaded: the length the episode came with.
                    ?: player.currentMediaItem?.mediaMetadata?.extras?.getLong(PlaybackViewModel.EXTRA_DURATION_MS, 0)?.takeIf { it > 0 }
                persistProgress(ProgressCause.COMPLETE, explicitPositionMs = endMs)
                persistPlaybackContext(completed = true, explicitPositionMs = endMs)
            },
            startOverMs = { skipController?.startOverMs() ?: 0L },
            ownSeek = { appSeekPending = true },
        ).also(player::addListener)
        PlaybackActivity.finishCurrentHere = { finishedInPlace?.finishHere() == true }
        player.addListener(this)
        updatePreload(player)
        soundController = SoundController(
            context = this,
            processor = soundProcessor,
            player = { mediaLibrarySession?.player as? ExoPlayer },
            mainScope = playerScope,
            account = { sessionStore.load()?.let { ru.e1173.nookast.core.sync.AccountIdentity.of(it).fingerprint } },
            podcastIdOf = ::podcastIdOf,
            wideVehicleProfile = detectBuiltInMediaProfileId(mediaDeviceIdentity) != null,
        )
        skipController = SkipController(
            context = this,
            player = { mediaLibrarySession?.player as? ExoPlayer },
            mainScope = playerScope,
            podcastIdOf = ::podcastIdOf,
            skipOf = appGraph::podcastSkipOf,
            refresh = { podcastId ->
                // Not ioScope: that one is serial, and a slow read must not hold up progress writes.
                playerScope.launch(Dispatchers.IO) { sessionStore.load()?.let { appGraph.podcastSkipSync.refresh(it, podcastId) } }
            },
            ownSeek = { appSeekPending = true },
            finish = ::finishCurrentEpisode,
        )
        mediaLibrarySession = MediaLibrarySession.Builder(
            this,
            player,
            object : MediaLibrarySession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    PlaybackActivity.controllerConnected("${controller.packageName}:${controller.uid}", controller.packageName)
                    val access = controllerAccess(
                        packageName = controller.packageName,
                        isOwnApp = controller.isOwnApp(),
                        isTrusted = controller.isTrusted,
                        isMediaNotificationController = session.isMediaNotificationController(controller),
                    )
                    journal.record(ControlJournal.Category.CONTROLLER) {
                        "connect ${describeController(controller)} version=" +
                            "${controller.controllerVersion} interface=" +
                            "${controller.interfaceVersion} access=$access hints=" +
                            ControlJournalFormat.bundleKeys(controller.connectionHints)
                    }
                    // Trusted controllers keep Media3's default result. A rebuilt one (to add seek session
                    // commands for System UI) broke play() on a restored item for the app and stopped the
                    // playback notification from being posted at all (25.10.2026, emulator API 37).
                    // P-19: System UI shows custom actions in the back/forward slots only when previous
                    // and next are unavailable, so only the notification controller gets seek as session
                    // commands with the app's own icons, and loses previous/next. The app keeps the default.
                    if (session.isMediaNotificationController(controller)) {
                        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                            .setAvailableSessionCommands(
                                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                                    .add(SEEK_BACK_COMMAND)
                                    .add(SEEK_FORWARD_COMMAND)
                                    .build(),
                            )
                            .setAvailablePlayerCommands(
                                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                                    .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                                    .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                                    .remove(Player.COMMAND_SEEK_TO_NEXT)
                                    .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                                    .build(),
                            )
                            .setMediaButtonPreferences(seekButtons())
                            .build()
                    }
                    if (access == ControllerAccess.FULL) return super.onConnect(session, controller)
                    // X-02: an arbitrary app may drive playback but not replace the playlist,
                    // browse the library or send custom commands.
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(SessionCommands.EMPTY)
                        .setAvailablePlayerCommands(TRANSPORT_PLAYER_COMMANDS)
                        .build()
                }

                override fun onDisconnected(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ) {
                    PlaybackActivity.controllerDisconnected("${controller.packageName}:${controller.uid}")
                    journal.record(ControlJournal.Category.CONTROLLER) {
                        "disconnect ${describeController(controller)}"
                    }
                }

                // Deprecated in Media3, but still the only hook that sees each command before it
                // runs; the journal needs exactly that.
                @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
                override fun onPlayerCommandRequest(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommand: Int,
                ): Int {
                    if (!controller.isOwnApp()) journal.record(ControlJournal.Category.COMMAND) {
                        "${ControlJournalFormat.playerCommand(playerCommand)}($playerCommand) " +
                            "from ${describeController(controller)}"
                    }
                    return super.onPlayerCommandRequest(session, controller, playerCommand)
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (!controller.isOwnApp()) journal.record(ControlJournal.Category.COMMAND) {
                        "custom action=${customCommand.customAction} args=" +
                            ControlJournalFormat.bundleKeys(args) +
                            " from ${describeController(controller)}"
                    }
                    when (customCommand.customAction) {
                        SEEK_BACK_ACTION -> {
                            session.player.seekBack()
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        SEEK_FORWARD_ACTION -> {
                            session.player.seekForward()
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    if (!controller.isOwnApp()) journal.record(ControlJournal.Category.COMMAND) {
                        "addMediaItems ids=" +
                            ControlJournalFormat.mediaIds(mediaItems.map { it.mediaId }) +
                            " from ${describeController(controller)}"
                    }
                    // The in-app player builds complete items with PlaybackItemFactory already.
                    if (controller.isOwnApp()) {
                        return super.onAddMediaItems(mediaSession, controller, mediaItems)
                    }
                    return ioFuture { resolvePlayableItems(mediaItems).toMutableList() }
                }

                override fun onSetMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    if (!controller.isOwnApp()) journal.record(ControlJournal.Category.COMMAND) {
                        "setMediaItems ids=" +
                            ControlJournalFormat.mediaIds(mediaItems.map { it.mediaId }) +
                            " startIndex=$startIndex startPositionMs=$startPositionMs" +
                            " from ${describeController(controller)}"
                    }
                    if (controller.isOwnApp()) {
                        return super.onSetMediaItems(
                            mediaSession,
                            controller,
                            mediaItems,
                            startIndex,
                            startPositionMs,
                        )
                    }
                    return ioFuture { resolvePlaybackRequest(mediaItems, startIndex, startPositionMs) }
                }

                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    isForPlayback: Boolean,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    if (!controller.isOwnApp()) journal.record(ControlJournal.Category.COMMAND) {
                        "playbackResumption forPlayback=$isForPlayback " +
                            "from ${describeController(controller)}"
                    }
                    return ioFuture { resumptionItems() }
                }

                override fun onGetLibraryRoot(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    params: LibraryParams?,
                ): ListenableFuture<LibraryResult<MediaItem>> {
                    journal.record(ControlJournal.Category.LIBRARY) {
                        "getLibraryRoot ${describeParams(params)} " +
                            "from ${describeController(browser)}"
                    }
                    val recent = params?.isRecent == true
                    return Futures.immediateFuture(
                        LibraryResult.ofItem(MediaLibraryTree.root(libraryTitles(), recent), params),
                    )
                }

                override fun onGetChildren(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    parentId: String,
                    page: Int,
                    pageSize: Int,
                    params: LibraryParams?,
                ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                    journal.record(ControlJournal.Category.LIBRARY) {
                        "getChildren parent=${ControlJournalFormat.mediaId(parentId)} " +
                            "page=$page size=$pageSize ${describeParams(params)} " +
                            "from ${describeController(browser)}"
                    }
                    return ioFuture {
                        val children = libraryChildren(parentId)
                            ?: return@ioFuture LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                        LibraryResult.ofItemList(
                            MediaLibraryTree.page(children, page, pageSize),
                            params,
                        )
                    }
                }

                override fun onGetItem(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    mediaId: String,
                ): ListenableFuture<LibraryResult<MediaItem>> {
                    journal.record(ControlJournal.Category.LIBRARY) {
                        "getItem id=${ControlJournalFormat.mediaId(mediaId)} " +
                            "from ${describeController(browser)}"
                    }
                    return ioFuture {
                        val item = MediaLibraryTree.folderItem(mediaId, libraryTitles())
                            ?: mediaId.toIntOrNull()
                                ?.let { itemFactory.findEntry(it) }
                                ?.let { MediaLibraryTree.episodeItem(it, ArtworkContentProvider::uriFor) }
                        if (item != null) {
                            LibraryResult.ofItem(item, null)
                        } else {
                            LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                        }
                    }
                }

                override fun onSubscribe(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    parentId: String,
                    params: LibraryParams?,
                ): ListenableFuture<LibraryResult<Void>> {
                    journal.record(ControlJournal.Category.LIBRARY) {
                        "subscribe parent=${ControlJournalFormat.mediaId(parentId)} " +
                            "from ${describeController(browser)}"
                    }
                    return super.onSubscribe(session, browser, parentId, params)
                }

                override fun onSearch(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    query: String,
                    params: LibraryParams?,
                ): ListenableFuture<LibraryResult<Void>> {
                    // The query text is what the driver said or typed; only its length is kept.
                    journal.record(ControlJournal.Category.LIBRARY) {
                        "search queryLength=${query.length} ${describeParams(params)} " +
                            "from ${describeController(browser)}"
                    }
                    return super.onSearch(session, browser, query, params)
                }

                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    val journalKeyEvent = IntentCompat.getParcelableExtra(
                        intent,
                        Intent.EXTRA_KEY_EVENT,
                        KeyEvent::class.java,
                    )
                    journal.record(ControlJournal.Category.MEDIA_KEY) {
                        (journalKeyEvent?.let { ControlJournalFormat.keyEvent(it) }
                            ?: "intent action=${intent.action} without key event") +
                            " from ${describeController(controllerInfo)}"
                    }
                    val profile = compatibilityRegistry.resolveFor(
                        controllerInfo.packageName,
                        mediaDeviceIdentity,
                        null,
                    )
                    if (!profile.mapPreviousNextToSeek) return false
                    val keyEvent = journalKeyEvent ?: return false
                    if (keyEvent.keyCode != KeyEvent.KEYCODE_MEDIA_PREVIOUS &&
                        keyEvent.keyCode != KeyEvent.KEYCODE_MEDIA_NEXT
                    ) {
                        return false
                    }
                    val carAction = carSkipKeyMapper.onKey(
                        keyCode = keyEvent.keyCode,
                        action = keyEvent.action,
                        repeatCount = keyEvent.repeatCount,
                        eventTimeMs = keyEvent.eventTime,
                        seekBackSeconds = playbackPreferences.seekBackSeconds,
                        seekForwardSeconds = playbackPreferences.seekForwardSeconds,
                    )
                    if (carAction != null) {
                        journal.record(ControlJournal.Category.MEDIA_KEY) {
                            "mapped to $carAction by profile ${profile.id}"
                        }
                        val player = session.player
                        when (carAction) {
                            is CarSkipAction.Seek -> seekPlayerBy(player, carAction.deltaMs)
                            CarSkipAction.NextEpisode -> player.seekToNextMediaItem()
                            CarSkipAction.PreviousEpisode -> player.seekToPreviousMediaItem()
                        }
                    }
                    // Consume both DOWN and UP so Media3 does not also change the playlist item.
                    return true
                }
            },
        )
            .setId(SESSION_ID)
            .setBitmapLoader(CoilArtworkBitmapLoader(this))
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    MainActivity.OPEN_NOW_PLAYING_REQUEST_CODE,
                    Intent(this, MainActivity::class.java).apply {
                        action = MainActivity.ACTION_OPEN_NOW_PLAYING
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        // Q-31: the playlist follows the Room queue here, also with the screen off or the app closed.
        queuePlaylistFollower = QueuePlaylistFollower(
            player = player,
            queue = database.queueDao().observeQueueEntries().survivingStorageErrors(this, "queue follow"),
            sync = QueuePlaylistSync(
                itemFactory,
                loadSession = { withContext(Dispatchers.IO) { sessionStore.load() } },
                queueSeen = { currentId, queue -> finishedInPlace?.queueSeen(currentId, queue) },
            ),
            onFailure = { failure ->
                journal.record(ControlJournal.Category.PLAYER) { "queue follow failed: ${failure.javaClass.simpleName}" }
            },
        ).also { it.start(playerScope) }

        ContextCompat.registerReceiver(
            this,
            powerReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SHUTDOWN)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // Always registered: the callback is cheap and the journal drops records while off.
        audioManager = getSystemService(AudioManager::class.java)?.also { manager ->
            manager.registerAudioDeviceCallback(audioDeviceCallback, null)
        }

        soundController?.start()
        skipController?.start()
        restorePlaybackContext(player)
        // Each time the app comes to the foreground: what was listened elsewhere meanwhile (user, 9.11.2026).
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(foregroundObserver)

        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        networkCallbackRegistered = runCatching {
            connectivityManager.registerDefaultNetworkCallback(networkCallback)
            true
        }.getOrDefault(false)

        periodicProgressJob = playerScope.launch {
            while (isActive) {
                delay(PROGRESS_INTERVAL_MS)
                if (player.isPlaying) {
                    persistProgress(ProgressCause.PERIODIC)
                    persistPlaybackContext(completed = false)
                    checkReplay(player)
                    noteHeard()
                    // The last minutes: check the next episode's host once more, on today's network.
                    val left = player.duration - player.currentPosition
                    if (player.duration > 0 && left in 0..NEXT_WARM_BEFORE_END_MS) warmNext(force = false, lastMinutes = true)
                }
            }
        }
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onDestroy() {
        // A player restored later in this process (the host may be down by then) starts with no answers (BL-012).
        UpstreamTransfers.shared.clear()
        persistFinalProgressSynchronously()
        PlaybackActivity.openEpisodeId = null
        PlaybackActivity.finishCurrentHere = null
        // The listener is removed below, so the player's last isPlaying = false never arrives. A
        // service started again in this process cannot tell how long it was away: a new session.
        PlaybackSessions.close()
        soundController?.stop()
        skipController?.stop()
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.removeObserver(foregroundObserver)
        followServerJob?.cancel()
        playbackPreferences.unregisterListener(playbackPreferenceListener)
        periodicProgressJob?.cancel()
        contextWriteJob?.cancel()
        recoveryRetryJob?.cancel()
        if (networkCallbackRegistered) {
            bestEffort { connectivityManager.unregisterNetworkCallback(networkCallback) }
        }
        audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
        bestEffort { unregisterReceiver(powerReceiver) }
        controlReadJob?.cancel()
        queuePlaylistFollower?.stop()
        queuePlaylistFollower = null
        mediaLibrarySession?.let { session ->
            session.player.removeListener(this)
            session.player.release()
            session.release()
        }
        mediaLibrarySession = null
        if (EpisodeStreamCache.active === streamCache) EpisodeStreamCache.active = null
        streamCache.release()
        playerScope.cancel()
        // Not cancelled: a pause or a completion written just before the stop is still in this line.
        (ioScope.coroutineContext[Job] as? CompletableJob)?.complete()
        libraryScope.cancel()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Android may kill the process after the task is swiped without calling onDestroy(). Keep
        // this operation local and bounded; WorkManager performs the network delivery later.
        persistFinalProgressSynchronously()
        super.onTaskRemoved(rootIntent)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        PlaybackActivity.playing = isPlaying
        // Before anything wakes a delivery: from here the session no longer vouches for its position.
        if (!isPlaying) PlaybackSessions.silence()
        soundController?.playingChanged(isPlaying)
        journal.record(ControlJournal.Category.PLAYER) { "isPlaying=$isPlaying" }
        appGraph.syncScheduler.setPlaying(isPlaying)
        if (isPlaying && pausedAtElapsedMs != 0L &&
            android.os.SystemClock.elapsedRealtime() - pausedAtElapsedMs > LONG_PAUSE_MS
        ) {
            // After a long pause another device may have moved on: a fresh session and a fresh
            // control read, as for a new start (§5.2, §5.10; review 3.6).
            PlaybackSessions.close()
            controlReadMediaId = null
            resumedHereAfterPause = true
        }
        pausedAtElapsedMs = if (isPlaying) 0L else android.os.SystemClock.elapsedRealtime()
        finalProgressWritten = false
        if (isPlaying) {
            // Real playback engages the session (§5.2); passive progress may be written from now.
            val item = mediaLibrarySession?.player?.currentMediaItem
            engagedMediaId = item?.mediaId
            PlaybackSessions.playing(item?.mediaId)
            returnToLists(item?.mediaId)
        }
        if (isPlaying) startReplayCheck()
        if (isPlaying) startControlRead()
        // Finished here: a pause would undo the completion just written.
        if (!isPlaying && finishedInPlace?.holdsCurrent != true) {
            persistProgress(ProgressCause.PAUSE)
            noteHeard(force = true)
            persistPlaybackContext(completed = false)
            if (mediaLibrarySession?.player?.playWhenReady == false) {
                switchToDownloadedFileIfReady()
                // A fill skipped on mobile data starts once a pause finds Wi-Fi.
                fillStreamCache(mediaLibrarySession?.player?.currentMediaItem)
            }
        }
        metadataBroadcast.publish(mediaLibrarySession?.player ?: return, "isPlaying")
    }

    /** An episode that plays is wanted again, wherever it was started from (BL-071). */
    private fun returnToLists(mediaId: String?) {
        val episodeId = mediaId?.toIntOrNull()?.takeIf { it > 0 } ?: return
        ioScope.launch {
            if (appGraph.syncRepository.unhideEpisode(episodeId)) SyncWorkScheduler.enqueueImmediate(this@PlaybackService)
        }
    }

    /** Whether the active network reaches the internet: only then does a host failure say something about the host. */
    private fun isNetworkValidated(): Boolean {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private var warmedNext: String? = null
    private var warmNextJob: Job? = null

    /** The next episode after a transition or a queue change, once the current one has started. */
    private fun scheduleWarmNext() {
        updatePreload()
        warmNextJob?.cancel()
        warmNextJob = playerScope.launch {
            delay(NEXT_WARM_DELAY_MS)
            // Only for a queue that plays: a restored, paused one costs nothing (Q-32).
            if (mediaLibrarySession?.player?.playWhenReady == true) warmNext(force = false)
        }
    }

    /**
     * Checks the next episode's host and caches its start (Q-32): a manual "next" or the end of this
     * one then starts at once, and a host that refuses is replaced by PinePods beforehand.
     */
    private fun warmNext(force: Boolean, lastMinutes: Boolean = false) {
        val player = mediaLibrarySession?.player ?: return
        val index = player.nextMediaItemIndex
        // One item repeating: "next" is the one playing.
        if (index == C.INDEX_UNSET || index == player.currentMediaItemIndex) return
        // Never while this episode is still finding its source: a host falling back to PinePods
        // needs the connection more than the next one does.
        if (player.playbackState != Player.STATE_READY) return
        val next = player.getMediaItemAt(index)
        val mark = next.mediaId + if (lastMinutes) ":end" else ":start"
        if (!force && warmedNext == mark) return
        warmedNext = mark
        if (!next.isRemoteMedia()) return
        val serverUrl = sessionStore.load()?.serverUrl
        EpisodePrefetcher.of(this).warmItem(next, serverUrl) { hostAnswered ->
            hostAnswered ?: return@warmItem
            val key = next.localConfiguration?.customCacheKey
            // Fully cached from the host: it plays without it (Q-29).
            if (!hostAnswered && key != null && streamCache.hasCached(key)) return@warmItem
            playerScope.launch { routeNext(next.mediaId, serverUrl, hostAnswered) }
        }
    }

    /**
     * Moves the next item to PinePods when its host refused a check, or back to the host when a
     * start from memory finds the host answering on this network.
     */
    private fun routeNext(mediaId: String, serverUrl: String?, hostAnswered: Boolean) {
        val player = mediaLibrarySession?.player ?: return
        val index = player.nextMediaItemIndex
        if (index == C.INDEX_UNSET || index == player.currentMediaItemIndex) return
        val item = player.getMediaItemAt(index)
        if (item.mediaId != mediaId) return
        val extras = item.mediaMetadata.extras ?: return
        val primary = extras.getString(PlaybackViewModel.EXTRA_PRIMARY_MEDIA_URL) ?: return
        val fallback = extras.getString(PlaybackViewModel.EXTRA_FALLBACK_MEDIA_URL) ?: return
        val uri = item.localConfiguration?.uri?.toString()
        val target = when {
            !hostAnswered && uri == primary && ProbeHints.shared.isHinted(primary) -> fallback
            hostAnswered && uri == fallback && extras.getBoolean(PlaybackViewModel.EXTRA_FALLBACK_BY_MEMORY) &&
                !unreachableHosts.isUnreachable(primary) -> primary
            else -> return
        }
        val onServer = target == fallback
        val updatedExtras = Bundle().apply {
            putAll(extras)
            putBoolean(PlaybackViewModel.EXTRA_USING_FALLBACK_MEDIA_SOURCE, onServer)
            // Chosen before it played, as a start from memory: the pill keeps its calm state.
            putBoolean(PlaybackViewModel.EXTRA_FALLBACK_BY_MEMORY, onServer)
        }
        val replacement = item.buildUpon()
            .setUri(target.toUri())
            .setCustomCacheKey(StreamCacheKeys.forUrl(mediaId.toIntOrNull() ?: 0, target, serverUrl))
            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(updatedExtras).build())
            .build()
        journal.record(ControlJournal.Category.PLAYER) {
            if (onServer) "next episode starts on the server: its host refused" else "next episode back on its host"
        }
        player.replaceMediaItem(index, replacement)
        updatePreload()
    }

    private var appliedPreloadUs = -1L

    /**
     * Media3 buffers the start of the next item once this one is loaded, when traffic allows (Q-32).
     * Never a PinePods on-demand download: the server would fetch the whole file for a maybe (BL-011).
     */
    private fun updatePreload(player: ExoPlayer? = mediaLibrarySession?.player as? ExoPlayer) {
        player ?: return
        val nextIndex = player.nextMediaItemIndex
        val nextUri = nextIndex.takeIf { it != C.INDEX_UNSET }?.let { player.getMediaItemAt(it).localConfiguration?.uri?.toString() }
        val serverUrl = sessionStore.load()?.serverUrl
        val serverDownload = nextUri != null && serverUrl != null && MediaSourceResolver.isPinePodsDownloadRequest(serverUrl, nextUri)
        val wantedUs = if (!serverDownload && PrefetchGate.allowed(this, playbackPreferences.prefetchOnMobile)) NEXT_PRELOAD_US else 0L
        if (wantedUs == appliedPreloadUs) return
        appliedPreloadUs = wantedUs
        player.preloadConfiguration = if (wantedUs > 0) ExoPlayer.PreloadConfiguration(wantedUs) else ExoPlayer.PreloadConfiguration.DEFAULT
    }

    /** A host URL (not the user's PinePods server) of a signed-in account: PinePods can take over. */
    private fun hasPinePodsFallback(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val session = sessionStore.load() ?: return false
        return !MediaSourceResolver.isPinePodsMediaRequest(session.serverUrl, url)
    }

    private fun fillStreamCache(item: MediaItem?) {
        if (item == null || !playbackPreferences.downloadWholeEpisodeOnPlayback) return
        val uri = item.localConfiguration?.uri ?: return
        if (uri.scheme != "http" && uri.scheme != "https") return
        val episodeId = item.mediaId.toIntOrNull() ?: return
        streamCache.fill(
            episodeId = episodeId,
            uri = uri,
            cacheKey = item.localConfiguration?.customCacheKey,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            podcast = item.mediaMetadata.artist?.toString().orEmpty(),
            artworkUrl = item.artworkSourceUrl(),
        )
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        journal.record(ControlJournal.Category.PLAYER) {
            "state=${ControlJournalFormat.playbackState(playbackState)}"
        }
        // An episode from outside the queue stays, finished, instead (DEC-105).
        if (playbackState == Player.STATE_ENDED && finishedInPlace?.finishHere() != true) {
            persistProgress(ProgressCause.COMPLETE)
            closeLastEpisode()
        }
        if (playbackState == Player.STATE_READY) {
            skipController?.lengthKnown()
            clearRecoveryState()
            val current = mediaLibrarySession?.player?.currentMediaItem
            val url = current?.localConfiguration?.uri?.toString()
            val failed = pendingHostFailure
            pendingHostFailure = null
            if (url != null && hasPinePodsFallback(url)) {
                // The host answered: an earlier failure no longer sends its episodes to the server.
                ioScope.launch { unreachableHosts.markReachable(url) }
            } else if (url != null && failed != null && failed.first == current.mediaId && url.startsWith("http")) {
                // PinePods played what the host could not: remembered for a few hours, so the next
                // start goes to PinePods without waiting (user 22.11.2026).
                ioScope.launch { unreachableHosts.markUnreachable(failed.second) }
            }
        }
    }

    /** The last episode is over: its context stays, marked as completed, and the player empties. */
    private fun closeLastEpisode() {
        persistPlaybackContext(completed = true)
        val player = mediaLibrarySession?.player ?: return
        if (player.hasNextMediaItem()) return
        keepCompletedContextOnEmptyTransition = true
        player.clearMediaItems()
    }

    /**
     * The skipped ending is reached (DEC-083). The player is not sent to the end of the file: that part may not be
     * loaded, and without a network the episode would neither finish nor give way to the next one.
     */
    private fun finishCurrentEpisode() {
        if (finishedInPlace?.finishHere() == true) return
        val player = mediaLibrarySession?.player ?: return
        persistProgress(ProgressCause.COMPLETE, explicitPositionMs = player.duration.takeIf { it != C.TIME_UNSET })
        if (!player.hasNextMediaItem()) return closeLastEpisode()
        val next = player.nextMediaItemIndex
        appSeekPending = true
        player.seekTo(next, player.getMediaItemAt(next).mediaMetadata.extras?.getLong(PlaybackViewModel.EXTRA_RESUME_POSITION_MS, 0) ?: 0L)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        // A restored queue that starts now: its next episode is prepared like after a transition (Q-32).
        if (playWhenReady) scheduleWarmNext()
        journal.record(ControlJournal.Category.PLAYER) {
            "playWhenReady=$playWhenReady reason=${ControlJournalFormat.playWhenReadyReason(reason)}"
        }
        if (!playWhenReady) {
            recoveryRetryJob?.cancel()
            recoveryRetryJob = null
            // A pause ends this wait: Play starts a new one with its own time and attempts.
            recoveryStartedElapsedMs = 0L
            recoveryAttempt = 0
            return
        }
        val player = mediaLibrarySession?.player ?: return
        if (recoveryPending && player.playbackState == Player.STATE_IDLE) {
            retryCurrentSource(clearAttemptedSources = true)
        }
    }

    override fun onTracksChanged(tracks: Tracks) {
        val player = mediaLibrarySession?.player ?: return
        NativeChapters.add(player.currentMediaItem?.mediaId, NativeChapters.fromTracks(tracks))
    }

    override fun onMetadata(metadata: Metadata) {
        val player = mediaLibrarySession?.player ?: return
        NativeChapters.add(player.currentMediaItem?.mediaId, NativeChapters.fromMetadata(metadata))
    }

    override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
        metadataBroadcast.publish(mediaLibrarySession?.player ?: return, "metadata")
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        journal.record(ControlJournal.Category.AUDIO) {
            "suppression=${ControlJournalFormat.suppressionReason(playbackSuppressionReason)}"
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        val player = mediaLibrarySession?.player ?: return
        val item = player.currentMediaItem ?: return
        val extras = item.mediaMetadata.extras
        val currentUrl = item.localConfiguration?.uri?.toString()
        currentUrl?.let(attemptedMediaUrls::add)
        // A source that failed on the network has to answer again; a decoder error keeps its answer (BL-012).
        if (UpstreamTransfers.isNetworkError(error.errorCode)) UpstreamTransfers.shared.forget(currentUrl)
        recoveryPending = true
        if (currentUrl != null && hasPinePodsFallback(currentUrl) &&
            StreamCacheKeys.isHostKey(item.localConfiguration?.customCacheKey) &&
            error.cause?.let(::isHostBlocked) == true
        ) {
            pendingHostFailure = item.mediaId to currentUrl
        }
        val httpStatus = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        // Without internet a portal page or a router refusal is the network talking, not the source (DEC-081).
        val kind = offlineAwareErrorKind(playbackErrorKind(error.errorCode, httpStatus), item.isRemoteMedia(), isNetworkValidated())
        PlaybackActivity.lastErrorKind = kind
        // What failed and on which network: the device log of 11.12 had no error at all (CYCLE-1.2.8 §1.1).
        journal.record(ControlJournal.Category.PLAYER) {
            "error ${ControlJournalFormat.playerError(error.errorCode, httpStatus, kind.name, error.cause)} " +
                "source=${sourceLabel(item)} validated=${isNetworkValidated()}"
        }
        val nextUrl = nextRecoverySource(
            currentUrl = currentUrl,
            primaryUrl = extras?.getString(PlaybackViewModel.EXTRA_PRIMARY_MEDIA_URL),
            fallbackUrl = extras?.getString(PlaybackViewModel.EXTRA_FALLBACK_MEDIA_URL),
            attemptedUrls = attemptedMediaUrls,
        )
        if (nextUrl != null && switchCurrentMediaSource(player, item, nextUrl)) return
        if (kind != PlaybackErrorKind.TRANSIENT) {
            // The same request would fail the same way: stop now instead of minutes of retries (4.6).
            journal.record(ControlJournal.Category.PLAYER) { "error kind=$kind: stopped" }
            clearRecoveryState()
            player.pause()
            return
        }
        scheduleRecoveryRetry()
    }

    override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
        skipController?.lengthKnown()
        // The queue changed: the next episode may be another one (Q-32).
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
            // An episode loaded ahead and then dropped from the queue keeps no answer (BL-012).
            UpstreamTransfers.shared.itemChanged(answerItemUrl, answerItemUrl, nextItemUrl(), requeued = false)
            scheduleWarmNext()
        }
    }

    /** The URL of the item after the current one, which the player may load ahead. */
    private fun nextItemUrl(): String? {
        val player = mediaLibrarySession?.player ?: return null
        val index = player.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: return null
        return player.getMediaItemAt(index).localConfiguration?.uri?.toString()
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        // The queue follower sets repeat after its edits (Q-31): after the bottom, "next" becomes the
        // top, which may be a PinePods download that must not be preloaded (Q-32).
        scheduleWarmNext()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        // The item left must answer anew when it comes back: from the cache, its old bytes prove
        // nothing about its host (BL-012). The new item keeps what was loaded ahead for it.
        val itemUrl = mediaItem?.localConfiguration?.uri?.toString()
        UpstreamTransfers.shared.itemChanged(
            previous = answerItemUrl,
            current = itemUrl,
            next = nextItemUrl(),
            requeued = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
        )
        answerItemUrl = itemUrl
        scheduleWarmNext()
        PlaybackActivity.openEpisodeId = mediaItem?.mediaId?.toIntOrNull()?.takeIf { it != 0 }
        soundController?.itemChanged(mediaItem, repeat = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        skipController?.itemChanged(mediaItem, reason)
        resumedHereAfterPause = false
        NativeChapters.reset(mediaItem?.mediaId)
        replayDetector.reset()
        val sourceSwitched = isOwnSourceSwitch(switchingToUrl, trackedMediaItem?.mediaId, mediaItem?.mediaId, itemUrl, reason)
        switchingToUrl = null
        if (!sourceSwitched) {
            controlReadJob?.cancel()
            controlReadMediaId = null
            heardMediaId = null
            rewoundFromMs = mediaItem?.mediaId?.toIntOrNull()?.let { lastHeard.rewoundFromMs(heardAccount(), it) }
        }
        val resumePositionMs = mediaItem?.mediaMetadata?.extras
            ?.getLong(PlaybackViewModel.EXTRA_RESUME_POSITION_MS, 0)
            ?: 0
        // An automatic transition keeps playing: the next item gets its control read here (§5.11,
        // simplified: read on arrival rather than 20 s before the end). The player is still at 0 then,
        // the saved position comes at the end of this callback.
        if (mediaLibrarySession?.player?.isPlaying == true) {
            startControlRead(startsAtMs = resumePositionMs.takeIf { reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO })
        }
        if (mediaLibrarySession?.player?.isPlaying == true) startReplayCheck()
        journal.record(ControlJournal.Category.PLAYER) {
            "transition id=${ControlJournalFormat.mediaId(mediaItem?.mediaId)} " +
                "reason=${ControlJournalFormat.transitionReason(reason)}"
        }
        val previous = trackedMediaItem
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && previous != null) {
            val durationMs = previous.mediaMetadata.extras
                ?.getLong(PlaybackViewModel.EXTRA_DURATION_MS, 0)
                ?.takeIf { it > 0 }
            persistProgressForItem(
                item = previous,
                positionMs = durationMs ?: 0,
                durationMs = durationMs,
                cause = ProgressCause.COMPLETE,
            )
        }
        if (previous?.mediaId != mediaItem?.mediaId) {
            clearRecoveryState()
            mediaLibrarySession?.player?.loadAfterFailedItem()
        }
        if (previous?.mediaId != mediaItem?.mediaId && mediaItem?.mediaId != engagedMediaId) {
            engagedMediaId = if (mediaLibrarySession?.player?.isPlaying == true) mediaItem?.mediaId else null
            if (engagedMediaId != null) {
                PlaybackSessions.playing(engagedMediaId)
                returnToLists(engagedMediaId)
            }
        }
        trackedMediaItem = mediaItem
        if (mediaItem == null) {
            if (keepCompletedContextOnEmptyTransition) {
                keepCompletedContextOnEmptyTransition = false
            } else {
                contextWriteJob?.cancel()
                contextWriteJob = ioScope.launch {
                    database.offlineCacheDao().clearCurrentPlaybackContext()
                }
            }
        } else {
            persistPlaybackContext(completed = false)
        }
        if (mediaItem != null && playbackPreferences.downloadWholeEpisodeOnPlayback) {
            // Automatic: the stream cache fills the rest on Wi-Fi and becomes the download (P-04).
            fillStreamCache(mediaItem)
        }
        streamCache.playingKey = mediaItem?.localConfiguration?.let { it.customCacheKey ?: it.uri.toString() }
        // A queued item built before its episode finished downloading still names the network.
        if (mediaItem != null) switchToDownloadedFileIfReady()
        if (resumePositionMs > 0 && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
            // The app restores the saved position: not a user seek (S-01, §5.2).
            appSeekPending = true
            mediaLibrarySession?.player?.seekTo(resumePositionMs)
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        journal.record(ControlJournal.Category.PLAYER) {
            "discontinuity ${oldPosition.positionMs}->${newPosition.positionMs}ms " +
                "reason=${ControlJournalFormat.discontinuityReason(reason)}"
        }
        if (reason == Player.DISCONTINUITY_REASON_SEEK && appSeekPending) {
            appSeekPending = false
            return
        }
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            // A seek interrupts the sound anyway: the moment to move to a finished download.
            switchToDownloadedFileIfReady()
            // A user seek leaves "from the beginning": a fragment elsewhere is not a replay (§5.13).
            replayDetector.reset()
            val sameItem = oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId
            val chosen = !sameItem || isSeekIntent(oldPosition.positionMs, newPosition.positionMs, rewoundFromMs)
            if (chosen && sameItem) rewoundFromMs = null
            if (sameItem) placeChosen()
            if (chosen) {
                persistProgress(ProgressCause.SEEK, newPosition.positionMs)
            } else {
                recordIfAheadOfRow(newPosition.positionMs)
            }
            persistPlaybackContext(completed = false, explicitPositionMs = newPosition.positionMs)
        }
    }

    /**
     * P-04: once the download of the streamed episode is complete, playback moves to the file on
     * a pause or a seek, so the stream stops spending traffic and a rewind no longer re-downloads.
     */
    private fun switchToDownloadedFileIfReady() {
        val item = mediaLibrarySession?.player?.currentMediaItem ?: return
        val scheme = item.localConfiguration?.uri?.scheme
        if (scheme != "http" && scheme != "https") return
        val episodeId = item.mediaId.toIntOrNull()?.takeIf { it > 0 } ?: return
        ioScope.launch {
            val localUri = downloadManager.localUriIfReady(episodeId) ?: return@launch
            playerScope.launch {
                val player = mediaLibrarySession?.player ?: return@launch
                val current = player.currentMediaItem ?: return@launch
                // The same address: an earlier call has not moved it to the file yet.
                if (current.mediaId != item.mediaId || current.localConfiguration?.uri != item.localConfiguration?.uri) return@launch
                val itemIndex = player.currentMediaItemIndex
                if (itemIndex == C.INDEX_UNSET) return@launch
                val positionMs = player.currentPosition.coerceAtLeast(0)
                val shouldPlay = player.playWhenReady
                journal.record(ControlJournal.Category.PLAYER) { "source switched to download" }
                switchingToUrl = localUri.toString()
                player.replaceMediaItem(itemIndex, current.buildUpon().setUri(localUri).setCustomCacheKey(null).build())
                streamCache.playingKey = localUri.toString()
                appSeekPending = true
                player.seekTo(itemIndex, positionMs)
                player.prepare()
                if (shouldPlay) player.play()
            }
        }
    }

    private fun switchCurrentMediaSource(
        player: Player,
        item: MediaItem,
        targetUrl: String,
    ): Boolean {
        val targetUri = targetUrl.toUri()
        if (targetUri.scheme != "https" && targetUri.scheme != "http") return false
        val extras = item.mediaMetadata.extras
        val fallbackUrl = extras?.getString(PlaybackViewModel.EXTRA_FALLBACK_MEDIA_URL)
        val updatedExtras = Bundle().apply {
            extras?.let(::putAll)
            putBoolean(
                PlaybackViewModel.EXTRA_USING_FALLBACK_MEDIA_SOURCE,
                targetUrl == fallbackUrl,
            )
            // A switch follows a failure of this play, so the status says so.
            putBoolean(PlaybackViewModel.EXTRA_FALLBACK_BY_MEMORY, false)
        }
        val replacement = item.buildUpon()
            .setUri(targetUri)
            // Each source has its own cache entry: the server's copy carries other tags than the host's.
            .setCustomCacheKey(
                StreamCacheKeys.forUrl(item.mediaId.toIntOrNull() ?: 0, targetUrl, sessionStore.load()?.serverUrl),
            )
            .setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setExtras(updatedExtras)
                    .build(),
            )
            .build()
        val itemIndex = player.currentMediaItemIndex
        if (itemIndex == C.INDEX_UNSET) return false
        val resumePositionMs = player.currentPosition.coerceAtLeast(0)
        val shouldPlay = player.playWhenReady
        journal.record(ControlJournal.Category.PLAYER) {
            "source switched ${sourceLabel(item)} -> ${sourceLabel(replacement)} at ${resumePositionMs / 1_000}s"
        }
        switchingToUrl = targetUri.toString()
        player.replaceMediaItem(itemIndex, replacement)
        streamCache.playingKey = replacement.localConfiguration?.let { it.customCacheKey ?: it.uri.toString() }
        // Same place on the new source: not a user seek (S-01).
        appSeekPending = true
        player.seekTo(itemIndex, resumePositionMs)
        player.prepare()
        if (shouldPlay) player.play()
        return true
    }

    private fun scheduleRecoveryRetry() {
        val player = mediaLibrarySession?.player ?: return
        val item = player.currentMediaItem ?: return
        if (!player.playWhenReady || !item.isRemoteMedia()) return
        if (recoveryRetryJob?.isActive == true) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (recoveryStartedElapsedMs == 0L) recoveryStartedElapsedMs = now
        val validated = isNetworkValidated()
        if (recoveryGivesUp(recoveryAttempt, validated, now - recoveryStartedElapsedMs)) {
            // About four minutes on a working network, half an hour without internet (P-10, DEC-081):
            // stop and leave the error visible instead of draining the battery. Play tries again.
            journal.record(ControlJournal.Category.PLAYER) {
                "recovery gave up after $recoveryAttempt attempts, ${(now - recoveryStartedElapsedMs) / 1_000}s validated=$validated"
            }
            clearRecoveryState()
            player.pause()
            return
        }
        val expectedMediaId = item.mediaId
        val delayMs = recoveryRetryDelayMs(recoveryAttempt)
        recoveryAttempt += 1
        journal.record(ControlJournal.Category.PLAYER) {
            "recovery attempt $recoveryAttempt in ${delayMs / 1_000}s validated=$validated"
        }
        recoveryRetryJob = playerScope.launch {
            delay(delayMs)
            recoveryRetryJob = null
            val activePlayer = mediaLibrarySession?.player ?: return@launch
            if (!recoveryPending || !activePlayer.playWhenReady) return@launch
            if (activePlayer.currentMediaItem?.mediaId != expectedMediaId) return@launch
            retryCurrentSource(clearAttemptedSources = true)
        }
    }

    private fun retryCurrentSourceForNewNetwork() {
        val player = mediaLibrarySession?.player ?: return
        if (!recoveryPending || !player.playWhenReady) return
        if (player.playbackState == Player.STATE_READY && player.playerError == null) {
            clearRecoveryState()
            return
        }
        // A new route or the internet back on this one starts a fresh count: attempts made offline must not
        // use up the eight a working network gets (DEC-081, review of 14.12.2026).
        // The start time stays: a flapping network must not make the retries endless (P-10).
        recoveryAttempt = 0
        retryCurrentSource(clearAttemptedSources = true)
    }

    private fun retryCurrentSource(clearAttemptedSources: Boolean) {
        val player = mediaLibrarySession?.player ?: return
        val item = player.currentMediaItem ?: return
        if (!item.isRemoteMedia() || !player.playWhenReady) return
        recoveryRetryJob?.cancel()
        recoveryRetryJob = null
        if (clearAttemptedSources) attemptedMediaUrls.clear()
        val resumePositionMs = player.currentPosition.coerceAtLeast(0)
        player.prepare()
        // The same place on the same source: not a user seek (S-01, BL-103).
        appSeekPending = true
        player.seekTo(resumePositionMs)
        player.play()
        switchToDownloadedFileIfReady()
    }

    private fun clearRecoveryState() {
        recoveryRetryJob?.cancel()
        recoveryRetryJob = null
        attemptedMediaUrls.clear()
        recoveryPending = false
        recoveryAttempt = 0
        recoveryStartedElapsedMs = 0L
    }

    /** Which kind of source an item plays, never its address: host, server (PinePods) or file. */
    private fun sourceLabel(item: MediaItem): String {
        val uri = item.localConfiguration?.uri ?: return "none"
        if (!item.isRemoteMedia()) return "file"
        val server = sessionStore.load()?.serverUrl
        return if (server != null && MediaSourceResolver.isPinePodsMediaRequest(server, uri.toString())) "server" else "host"
    }

    private fun MediaItem.isRemoteMedia(): Boolean = localConfiguration?.uri?.scheme.let {
        it == "https" || it == "http"
    }

    /**
     * Control read at the start of playback (SYNC.md §5.10): another device may have listened
     * further or rewound since this one last saw the episode. Playback starts at once from local
     * data; an answer within [START_WINDOW_MS] moves to the server position with "Go back", a
     * later one only offers it. Once per item and engagement.
     */
    private fun startControlRead(startsAtMs: Long? = null) {
        val player = mediaLibrarySession?.player ?: return
        val item = player.currentMediaItem ?: return
        if (item.mediaId == controlReadMediaId) return
        controlReadMediaId = item.mediaId
        heardMediaId = null
        // Negative: an RSS-only episode, which has no server to ask but may need the rewind.
        val episodeId = item.mediaId.toIntOrNull()?.takeIf { it != 0 } ?: return
        val startPositionMs = startsAtMs ?: player.currentPosition.coerceAtLeast(0)
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: item.mediaMetadata.extras?.getLong(PlaybackViewModel.EXTRA_DURATION_MS, 0)?.takeIf { it > 0 }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val sessionAtStart = PlaybackSessions.currentFor(episodeId)
        // Taken once: this read is the one for the resume after this device's own pause.
        val resumedHere = resumedHereAfterPause
        resumedHereAfterPause = false
        val account = heardAccount()
        val leftByRewindMs = rewoundFromMs
        val seeksAtStart = userSeeks
        controlReadJob?.cancel()
        // Not ioScope: that one is serial, and a slow read must not hold up progress writes.
        controlReadJob = playerScope.launch(Dispatchers.IO) {
            fun elapsedMs() = android.os.SystemClock.elapsedRealtime() - startedAt
            suspend fun <T> Deferred<T>.soon(): T? =
                withTimeoutOrNull((REWIND_WAIT_MS - elapsedMs()).coerceAtLeast(1_000)) { await() }
            suspend fun settle(action: StartReadAction) {
                val rowMs = if (episodeId > 0) appGraph.syncRepository.progress(episodeId)?.positionMs else null
                withContext(Dispatchers.Main) { applyControlRead(item.mediaId, action, seeksAtStart, rowMs) }
            }

            val session = sessionStore.load()?.takeIf { episodeId > 0 }
            val repository = appGraph.syncRepository
            val local = if (episodeId > 0) repository.progress(episodeId) else null
            // An undelivered intent from before this playback is newer than anything the server has.
            val pendingAtStart = local?.dirty == true && local.intentSession != sessionAtStart

            // The first ticks of this very playback say nothing about the break before it.
            val touched = local?.observed?.takeIf { local.intentSession != sessionAtStart }
            val localAgeMs = lastHeard.ageMs(account, episodeId, touched)
            val localPlaceMs = if (episodeId > 0) local?.positionMs else lastHeard.placeMs(account, episodeId)
            val rewindMs = if (local?.completed == true) 0L else playbackPreferences.rewindAfterBreakSeconds * 1_000L
            val mayRewind = rewindMs > 0 && (localAgeMs == null || localAgeMs > BREAK_MS)

            val skip = podcastIdOf(item)?.let(appGraph::podcastSkipOf) ?: PodcastSkip()
            fun start(length: Long?, serverPlaceMs: Long?, serverAgeMs: Long?) = BreakStart(
                startMs = skip.startPosition(startPositionMs, length),
                localPlaceMs = localPlaceMs?.let { skip.startPosition(it, length) },
                serverPlaceMs = serverPlaceMs,
                localAgeMs = localAgeMs,
                serverAgeMs = serverAgeMs,
                rewindMs = rewindMs,
                leftByRewindMs = leftByRewindMs,
                introEndMs = skip.startPosition(0, length),
            )
            suspend fun history(): Long? = session?.let {
                runCatching { serverAgeMs(controlReadApi.listened(it), setOf(episodeId), syncClock.wallTimeMs()) }.getOrNull()
            }

            val ticket = if (session != null) repository.reserveTicket() else null
            val read = async {
                session?.let {
                    withTimeoutOrNull(CONTROL_READ_TIMEOUT_MS) { runCatching { controlReadApi.episode(it, episodeId) }.getOrNull() }
                }
            }
            // Asked together with the place, so that the rewind waits for one answer, not for three.
            val soonNeeded = mayRewind && startPositionMs > 0
            val history = if (soonNeeded) async { history() } else null
            val feedChapters = if (soonNeeded) async { feedChapterStarts(session, episodeId) } else null

            // Without an own time there is nothing to decide alone.
            val decidesAlone = mayRewind && localAgeMs != null
            var server = if (decidesAlone) read.soon() else read.await()
            var decided = !mayRewind
            if (decided) withContext(Dispatchers.Main) { startDecided(item.mediaId) }
            var rewound = false
            if (server == null) {
                if (!decided) {
                    val action = rewindAfterBreak(StartReadAction.None, start(durationMs, null, null), chapterStarts(item, feedChapters?.soon()))
                    settle(action)
                    rewound = action is StartReadAction.Rewind
                    decided = true
                }
                server = read.await() ?: return@launch
            }
            if (ticket != null) repository.observeProgress(ticket, server)
            // A place inside the skipped intro is the start on both sides, not somewhere to jump to (DEC-083).
            val length = durationMs ?: server.durationSeconds?.let { it * 1_000L }
            val serverPlaceMs = (server.listenSeconds * 1_000).let { if (it > 0) skip.startPosition(it, length) else it }
            var action = decideStartRead(
                startPositionMs = skip.startPosition(startPositionMs, length),
                serverPositionMs = serverPlaceMs,
                serverCompleted = server.completed,
                localPendingAtStart = pendingAtStart,
                elapsedSinceStartMs = elapsedMs(),
                durationMs = length,
                // A late answer after the rewind may only offer: no second jump.
                resumedHere = resumedHere || rewound,
                rewoundFromMs = leftByRewindMs,
            )
            if (!decided && !server.completed && elapsedMs() <= START_WINDOW_MS && (startPositionMs > 0 || serverPlaceMs > 0)) {
                val ageMs = (history ?: async { history() }).soon()
                val chapters = (feedChapters ?: async { feedChapterStarts(session, episodeId) }).soon()
                action = rewindAfterBreak(action, start(length, serverPlaceMs, ageMs), chapterStarts(item, chapters))
            }
            settle(action)
            if (session != null) reportMissingDuration(session, episodeId, server.durationSeconds)
        }
    }

    private fun feedChapterStarts(session: ru.e1173.nookast.auth.AuthSession?, episodeId: Int): List<Long> =
        session?.let { runCatching { EpisodeChapters.fetch(it, episodeId) }.getOrNull() }.orEmpty().map { it.startTimeMs }

    /** Where the chapters start, from the same sources and in the same order as Now Playing shows them. */
    private fun chapterStarts(item: MediaItem, fromFeed: List<Long>?): List<Long> = fromFeed.orEmpty()
        .ifEmpty { NativeChapters.state.value.takeIf { it.mediaId == item.mediaId }?.chapters.orEmpty().map { it.startTimeMs } }
        .ifEmpty {
            item.mediaMetadata.extras?.getString(PlaybackViewModel.EXTRA_DESCRIPTION)
                ?.let(::descriptionChapterList).orEmpty().map { it.positionMs }
        }

    /** When the server knows no length for the episode, it gets the one the player decoded. */
    private suspend fun reportMissingDuration(session: ru.e1173.nookast.auth.AuthSession, episodeId: Int, serverSeconds: Long?) {
        if ((serverSeconds ?: 0L) > 0L) return
        // The player knows the length once the media is prepared; a few seconds at most.
        var durationMs = 0L
        for (attempt in 0 until 20) {
            durationMs = withContext(Dispatchers.Main) {
                mediaLibrarySession?.player?.takeIf { it.currentMediaItem?.mediaId == episodeId.toString() }
                    ?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
            }
            if (durationMs > 0L) break
            kotlinx.coroutines.delay(500)
        }
        if (durationMs <= 0L) return
        runCatching { controlReadApi.reportDuration(session, episodeId, (durationMs / 1_000).toInt()) }
            .onSuccess { journal.record(ControlJournal.Category.PLAYER) { "duration reported " } }
    }

    private fun applyControlRead(mediaId: String, decided: StartReadAction, seeksAtStart: Int, rowMs: Long?) {
        val player = mediaLibrarySession?.player ?: return
        if (player.currentMediaItem?.mediaId != mediaId) return
        val action = when {
            // The listener chose a place meanwhile: nothing goes back from it.
            userSeeks == seeksAtStart -> decided
            else -> afterPlaceChosen(decided)
        }
        journal.record(ControlJournal.Category.PLAYER) { "control-read $action" }
        val fromMs = player.currentPosition
        when (action) {
            StartReadAction.None -> Unit
            is StartReadAction.Jump -> {
                rewoundFromMs = null
                if (action.toMs == action.serverMs) {
                    // Recorded as a seek: backwards it becomes a REWIND to the server position, so this
                    // session's first ticks cannot undo the other device's rewind.
                    player.seekTo(action.toMs)
                } else {
                    // The other device's place is recorded the same way, the step back from it is not.
                    replayDetector.reset()
                    persistProgress(ProgressCause.SEEK, action.serverMs)
                    rewindTo(player, action.toMs, leftMs = action.serverMs)
                }
                ControlReadEvents.publish(mediaId, jumped = true, serverMs = action.toMs, targetMs = fromMs)
            }
            is StartReadAction.Offer ->
                ControlReadEvents.publish(mediaId, jumped = false, serverMs = action.toMs, targetMs = action.toMs)
            is StartReadAction.Rewind -> if (fromMs > action.toMs) {
                rewindTo(player, action.toMs, leftMs = placeLeft(fromMs, rewoundFromMs, rowMs))
                val id = ControlReadEvents.publish(mediaId, jumped = true, serverMs = action.toMs, targetMs = fromMs, rewoundMs = action.byMs)
                rewindEventId = id
                // Once playback is past the place, "Go back" would be a rewind for every device.
                val untilThere = ((fromMs - action.toMs) / player.playbackParameters.speed).toLong()
                playerScope.launch {
                    delay(minOf(REWIND_MESSAGE_MS, untilThere))
                    ControlReadEvents.consume(id)
                }
            }
        }
        startDecided(mediaId)
    }

    /** The app's own step back: the progress stays at [leftMs], here and on the server (§5.10a). */
    private fun rewindTo(player: Player, positionMs: Long, leftMs: Long) {
        rewoundFromMs = leftMs
        appSeekPending = true
        player.seekTo(positionMs)
        persistPlaybackContext(completed = false, explicitPositionMs = positionMs)
    }

    private fun heardAccount(): String =
        sessionStore.load()?.let { ru.e1173.nookast.core.sync.AccountIdentity.of(it).fingerprint } ?: "local"

    /** From here on the episode counts as heard now; before, that would hide the break from the decision. */
    private fun startDecided(mediaId: String) {
        if (mediaLibrarySession?.player?.currentMediaItem?.mediaId != mediaId) return
        heardMediaId = mediaId
        markHeard(mediaId)
    }

    /** The listener chose a place in this episode: that ends the break, even before Play. */
    private fun placeChosen() {
        rewindEventId?.let(ControlReadEvents::consume)
        rewindEventId = null
        if (followSeekPending) {
            followSeekPending = false
            return
        }
        userSeeks++
        mediaLibrarySession?.player?.currentMediaItem?.mediaId?.let(::markHeard)
    }

    /**
     * A step forward inside the part gone back over is not recorded, but the row may have gone back since
     * (another device, "mark as unplayed"): ahead of the row it is a choice like any other.
     */
    private fun recordIfAheadOfRow(positionMs: Long) {
        val mediaId = mediaLibrarySession?.player?.currentMediaItem?.mediaId ?: return
        val episodeId = mediaId.toIntOrNull()?.takeIf { it > 0 } ?: return
        val seek = userSeeks
        // After the writes already started: a place just taken from another device may be among them.
        ioScope.launch {
            val rowMs = appGraph.syncRepository.progress(episodeId)?.positionMs ?: return@launch
            if (rowMs >= positionMs) return@launch
            playerScope.launch {
                // A later seek speaks for itself.
                if (userSeeks != seek || mediaLibrarySession?.player?.currentMediaItem?.mediaId != mediaId) return@launch
                rewoundFromMs = null
                persistProgress(ProgressCause.SEEK, positionMs)
            }
        }
    }

    private fun noteHeard(force: Boolean = false) {
        val player = mediaLibrarySession?.player ?: return
        val mediaId = player.currentMediaItem?.mediaId?.takeIf { it == heardMediaId } ?: return
        val caughtUp = rewoundFromMs?.let { player.currentPosition >= it } == true
        if (caughtUp) rewoundFromMs = null
        // An RSS-only episode compares its next start with this place, so there it must be fresh.
        val intervalMs = if (mediaId.startsWith("-")) HEARD_RSS_INTERVAL_MS else HEARD_INTERVAL_MS
        if (force || caughtUp || android.os.SystemClock.elapsedRealtime() - heardMarkedElapsedMs >= intervalMs) markHeard(mediaId)
    }

    private fun markHeard(mediaId: String) {
        val episodeId = mediaId.toIntOrNull()?.takeIf { it != 0 } ?: return
        lastHeard.mark(heardAccount(), episodeId, rewoundFromMs, mediaLibrarySession?.player?.currentPosition)
        heardMarkedElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    private suspend fun podcastIdOf(item: MediaItem): Int? {
        val dao = database.offlineCacheDao()
        val byId = item.mediaId.toIntOrNull()?.takeIf { it > 0 }?.let { dao.findEpisodeByPinePodsId(it) }
        return (byId ?: item.mediaMetadata.extras?.getString(PlaybackViewModel.EXTRA_PRIMARY_MEDIA_URL)
            ?.let { dao.findEpisodeByMediaUrl(it) })?.podcastId
    }

    /** §5.13: a played episode that starts from the beginning may be a replay. */
    private fun startReplayCheck() {
        val player = mediaLibrarySession?.player ?: return
        val item = player.currentMediaItem ?: return
        val episodeId = item.mediaId.toIntOrNull()?.takeIf { it > 0 } ?: return
        val positionMs = player.currentPosition
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        // Not ioScope: it needs the main thread, which the final write holds while it waits for that scope.
        playerScope.launch(Dispatchers.IO) {
            val completed = appGraph.syncRepository.progress(episodeId)?.completed == true
            // A start right after the skipped intro is a start from the beginning.
            val introMs = podcastIdOf(item)?.let { appGraph.podcastSkipOf(it).startPosition(0, durationMs) } ?: 0L
            withContext(Dispatchers.Main) {
                replayDetector.onStart(item.mediaId, completed, if (positionMs <= introMs + INTRO_TOLERANCE_MS) 0L else positionMs, durationMs)
            }
        }
    }

    private fun checkReplay(player: Player) {
        val item = player.currentMediaItem ?: return
        if (!replayDetector.onPlayed(item.mediaId, PROGRESS_INTERVAL_MS)) return
        val episodeId = item.mediaId.toIntOrNull() ?: return
        val positionMs = player.currentPosition
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        ioScope.launch {
            if (syncStore.recordReplay(episodeId, positionMs, durationMs)) {
                journal.record(ControlJournal.Category.PLAYER) { "replay episode=$episodeId unplayed" }
                SyncWorkScheduler.enqueueImmediate(this@PlaybackService)
            }
        }
    }

    private fun persistProgress(cause: ProgressCause, explicitPositionMs: Long? = null) {
        val player = mediaLibrarySession?.player ?: return
        val item = player.currentMediaItem ?: return
        val positionMs = (explicitPositionMs ?: player.currentPosition).coerceAtLeast(0)
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it >= 0 }
        persistProgressForItem(item, positionMs, durationMs, cause)
    }

    private fun currentProgressMutation(
        cause: ProgressCause,
        explicitPositionMs: Long? = null,
    ): ProgressMutation? {
        val player = mediaLibrarySession?.player ?: return null
        val item = player.currentMediaItem ?: return null
        val positionMs = (explicitPositionMs ?: player.currentPosition).coerceAtLeast(0)
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it >= 0 }
        return progressMutationForItem(item, positionMs, durationMs, cause)
    }

    private fun persistProgressForItem(
        item: MediaItem,
        positionMs: Long,
        durationMs: Long?,
        cause: ProgressCause,
    ) {
        // docs/SYNC.md §5.2 (S-01, S40): positions the app set itself are not user intents. Passive
        // writes need a session that really played this item.
        val passive = cause == ProgressCause.PERIODIC || cause == ProgressCause.PAUSE ||
            cause == ProgressCause.STOP
        if (passive && engagedMediaId != item.mediaId) return
        val mutation = progressMutationForItem(item, positionMs, durationMs, cause)
        if (mutation != null) {
            progressWriter.write(mutation)
        } else {
            val playbackId = item.mediaId.toIntOrNull()?.takeIf { it < 0 } ?: return
            progressWriter.writeRssOnly(playbackId, positionMs, durationMs, cause)
        }
    }

    private fun progressMutationForItem(
        item: MediaItem,
        positionMs: Long,
        durationMs: Long?,
        cause: ProgressCause,
    ): ProgressMutation? {
        val episodeId = item.mediaId.toIntOrNull()?.takeIf { it > 0 } ?: return null
        return ProgressMutation(
            episodeId = episodeId,
            positionMs = positionMs.coerceAtLeast(0),
            durationMs = durationMs,
            cause = cause,
            recordedAtEpochMs = System.currentTimeMillis(),
        )
    }

    private fun persistFinalProgressSynchronously() {
        // Once per stop (P-12): onTaskRemoved and onDestroy both come here; playback that goes on
        // after a swipe re-arms it in onIsPlayingChanged.
        if (finalProgressWritten) return
        finalProgressWritten = true
        // Paused, it was heard when the pause began, not now.
        if (mediaLibrarySession?.player?.isPlaying == true) noteHeard(force = true)
        // Only a position the user was listening to up to now (review 3.6, finding 1): a paused or
        // merely restored item already wrote its PAUSE, and its player position may be older than
        // an observation adopted since (a rewind on another device). Sending it would undo that.
        val player = mediaLibrarySession?.player
        val listening = player != null && player.playWhenReady &&
            player.currentMediaItem?.mediaId != null && player.currentMediaItem?.mediaId == engagedMediaId
        val mutation = if (listening) currentProgressMutation(ProgressCause.STOP) else null
        val context = capturePlaybackContext(completed = false)
        contextWriteJob?.cancel()
        // Bounded: the process may be killed right after, and the main thread must not hang (P-12).
        runBlocking(Dispatchers.IO) { reporting("final write", appGraph.syncErrors::record) { withTimeoutOrNull(FINAL_WRITE_TIMEOUT_MS) {
            // The writes already in line go first, or an older tick would land over this one.
            withTimeoutOrNull(FINAL_WRITE_TIMEOUT_MS / 2) { ioScope.coroutineContext[Job]?.children?.forEach { it.join() } }
            if (mutation != null) syncStore.recordProgress(mutation)
            if (context != null) {
                val entity = context.toEntity()
                database.offlineCacheDao().upsertCurrentPlaybackContext(entity)
                if (listening && mutation == null && entity.pinePodsEpisodeId == null) {
                    syncStore.stageDeferredProgress(
                        episodeCacheKey = entity.episodeCacheKey,
                        positionMs = entity.positionMs,
                        durationMs = entity.durationMs,
                        cause = ProgressCause.STOP,
                        createdAtEpochMs = entity.updatedAtEpochMs,
                    )
                }
            }
        } } }
        if (mutation != null) SyncWorkScheduler.enqueueImmediate(this)
    }

    private fun persistPlaybackContext(
        completed: Boolean,
        explicitPositionMs: Long? = null,
    ) {
        val snapshot = capturePlaybackContext(completed, explicitPositionMs) ?: return
        contextWriteJob?.cancel()
        contextWriteJob = ioScope.launch {
            database.offlineCacheDao().upsertCurrentPlaybackContext(snapshot.toEntity())
        }
    }

    private fun capturePlaybackContext(
        completed: Boolean,
        explicitPositionMs: Long? = null,
    ): PlaybackContextSnapshot? {
        val player = mediaLibrarySession?.player ?: return null
        val item = player.currentMediaItem ?: return null
        val episodeId = item.mediaId.toIntOrNull()?.takeIf { it != 0 } ?: return null
        val extras = item.mediaMetadata.extras
        val mediaUrl = extras?.getString(PlaybackViewModel.EXTRA_PRIMARY_MEDIA_URL)
            ?.takeIf(String::isNotBlank)
            ?: item.localConfiguration?.uri?.toString().orEmpty()
        if (mediaUrl.isBlank()) return null
        return PlaybackContextSnapshot(
            episodeId = episodeId,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            podcastName = item.mediaMetadata.artist?.toString().orEmpty(),
            artworkUrl = item.artworkSourceUrl(),
            mediaUrl = mediaUrl,
            description = extras?.getString(PlaybackViewModel.EXTRA_DESCRIPTION).orEmpty(),
            publishedAt = extras?.getString(PlaybackViewModel.EXTRA_PUBLISHED_AT).orEmpty(),
            positionMs = (explicitPositionMs ?: player.currentPosition).coerceAtLeast(0),
            durationMs = player.duration.takeIf { it != C.TIME_UNSET && it >= 0 }
                ?: extras?.getLong(PlaybackViewModel.EXTRA_DURATION_MS, 0)?.takeIf { it > 0 },
            completed = completed || finishedInPlace?.holdsCurrent == true,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
    }

    private suspend fun PlaybackContextSnapshot.toEntity(): CurrentPlaybackContextEntity {
        val cached = database.offlineCacheDao().findEpisodeByMediaUrl(mediaUrl)
        val cacheKey = cached?.cacheKey ?: episodeId.takeIf { it > 0 }
            ?.let(::pinePodsEpisodeCacheKey)
            ?: "rss:local:${episodeId.toLong().absoluteValue}"
        return CurrentPlaybackContextEntity(
            episodeCacheKey = cacheKey,
            pinePodsEpisodeId = cached?.pinePodsEpisodeId ?: episodeId.takeIf { it > 0 },
            podcastId = cached?.podcastId,
            episodeTitle = title.ifBlank { cached?.title.orEmpty() },
            podcastName = podcastName.ifBlank { cached?.podcastName.orEmpty() },
            artworkUrl = artworkUrl.ifBlank { cached?.artworkUrl.orEmpty() },
            mediaUrl = cached?.mediaUrl?.takeIf(String::isNotBlank) ?: mediaUrl,
            description = description.ifBlank { cached?.description.orEmpty() },
            publishedAt = publishedAt.ifBlank { cached?.publishedAt.orEmpty() },
            positionMs = positionMs,
            durationMs = durationMs,
            completed = completed,
            updatedAtEpochMs = updatedAtEpochMs,
        )
    }

    /**
     * Shows the interrupted episode after a cold start without preparing it: no buffering over
     * a metered network, and no pause() that would swallow a Play that arrives meanwhile (P-03).
     * Play on an idle player prepares it; Play on an empty player uses [resumptionItems].
     */
    private fun restorePlaybackContext(player: ExoPlayer) {
        ioScope.launch {
            // Read before the item is loaded: a new item clears it.
            val finished = itemFactory.finishedEntry(playbackPreferences.finishedInPlaceId)
            val (entry, positionMs) = finished?.let { it to (it.durationSeconds ?: 0) * 1_000L }
                ?: itemFactory.currentEntry() ?: return@launch
            val session = sessionStore.load()
            if (!itemFactory.isPlayable(entry, session)) return@launch
            val restoredItem = itemFactory.mediaItem(entry, positionMs, session)
            playerScope.launch {
                if (player.mediaItemCount != 0) return@launch
                player.setMediaItem(restoredItem, positionMs)
                if (finished != null) {
                    finishedInPlace?.restore()
                    persistPlaybackContext(completed = true)
                }
            }
        }
    }

    private val foregroundObserver = object : androidx.lifecycle.DefaultLifecycleObserver {
        override fun onStart(owner: androidx.lifecycle.LifecycleOwner) = followServerNowPlaying()
    }
    private var followServerJob: Job? = null

    /**
     * Now Playing follows the listener across devices (user, 9.11.2026: the phone kept showing an
     * episode the car had finished, at the morning mark). While nothing plays here, the server's
     * history is read; when something was listened elsewhere after this device last listened, the
     * newest unfinished episode is loaded at the server position, not played. A position this device
     * has not delivered yet is newer than anything the server knows and keeps the local episode.
     */
    private fun followServerNowPlaying() {
        val player = mediaLibrarySession?.player ?: return
        if (player.isPlaying || followServerJob?.isActive == true) return
        val currentId = player.currentMediaItem?.mediaId?.toIntOrNull()
        followServerJob = playerScope.launch(Dispatchers.IO) {
            // After a cold start the restored item arrives a moment later.
            delay(FOLLOW_SERVER_DELAY_MS)
            val session = sessionStore.load() ?: return@launch
            val context = database.offlineCacheDao().getCurrentPlaybackContext()
            val localId = currentId ?: context?.pinePodsEpisodeId
            val local = localId?.takeIf { it > 0 }?.let { appGraph.syncRepository.progress(it) }
            val rows = runCatching { controlReadApi.listened(session) }.getOrNull() ?: return@launch
            val chosen = ru.e1173.nookast.core.sync.ServerNowPlaying.choose(
                rows,
                localListenedAtEpochMs = context?.updatedAtEpochMs ?: 0L,
                localDirty = local?.dirty == true,
            ) ?: return@launch
            val entry = itemFactory.findEntry(chosen.episodeId) ?: chosen.toEntry()
            if (!itemFactory.isPlayable(entry, session)) return@launch
            val positionMs = itemFactory.startPositionMs(entry, chosen.positionSeconds * 1_000)
            val item = itemFactory.mediaItem(entry, positionMs, session)
            withContext(Dispatchers.Main) {
                if (player.isPlaying) return@withContext
                val same = player.currentMediaItem?.mediaId == item.mediaId
                if (same && (player.currentPosition - positionMs).absoluteValue < FOLLOW_SERVER_TOLERANCE_MS) return@withContext
                journal.record(ControlJournal.Category.PLAYER) { "follow server episode=${chosen.episodeId} same=$same" }
                // Recorded as a seek, but nothing was heard here: the break counts from the other device.
                lastHeard.markHeardElsewhere(heardAccount(), chosen.episodeId, chosen.listenedAtEpochMs)
                followSeekPending = same
                if (same) player.seekTo(positionMs) else player.setMediaItem(item, positionMs)
                persistPlaybackContext(completed = false)
            }
        }
    }

    /**
     * Seek back and forward by the intervals from Settings (plan 4.2) in the notification, on the
     * lock screen and in car shells that show media button preferences.
     * The icon is the app's own seek drawable, identical to the in-app buttons (user, 26.10.2026);
     * the platform icon stays as the fallback for shells that only know the standard set.
     */
    private fun seekButtons(): List<CommandButton> = listOf(
        CommandButton.Builder(seekBackIcon(playbackPreferences.seekBackSeconds))
            .setCustomIconResId(seekIconRes(forward = false, playbackPreferences.seekBackSeconds))
            .setSessionCommand(SEEK_BACK_COMMAND)
            .setDisplayName(getString(R.string.seek_back_seconds, playbackPreferences.seekBackSeconds))
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(seekForwardIcon(playbackPreferences.seekForwardSeconds))
            .setCustomIconResId(seekIconRes(forward = true, playbackPreferences.seekForwardSeconds))
            .setSessionCommand(SEEK_FORWARD_COMMAND)
            .setDisplayName(getString(R.string.seek_forward_seconds, playbackPreferences.seekForwardSeconds))
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
    )

    private fun MediaSession.ControllerInfo.isOwnApp(): Boolean =
        packageName == this@PlaybackService.packageName && uid == android.os.Process.myUid()

    private fun <T> ioFuture(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        libraryScope.launch {
            runCatching { block() }
                .onSuccess { future.set(it) }
                .onFailure { future.setException(it) }
        }
        return future
    }

    private fun libraryTitles() = MediaLibraryTree.FolderTitles(
        root = getString(R.string.library_root),
        continueListening = getString(R.string.library_continue),
        queue = getString(R.string.library_queue),
        downloads = getString(R.string.library_downloads),
    )

    /** Children of a library node, or null for an unknown node. */
    private suspend fun libraryChildren(parentId: String): List<MediaItem>? {
        val entries = when (parentId) {
            MediaLibraryTree.ROOT_ID -> return MediaLibraryTree.rootChildren(libraryTitles())
            MediaLibraryTree.RECENT_ROOT_ID, MediaLibraryTree.CONTINUE_ID ->
                listOfNotNull(itemFactory.currentEntry()?.first)
            MediaLibraryTree.QUEUE_ID -> itemFactory.queueEntries()
            MediaLibraryTree.DOWNLOADS_ID -> itemFactory.downloadedEntries()
            else -> return null
        }
        val session = sessionStore.load()
        return entries
            .filter { itemFactory.isPlayable(it, session) }
            .map { MediaLibraryTree.episodeItem(it, ArtworkContentProvider::uriFor) }
    }

    /** Rebuilds requested items from Room by ID; controller-supplied URIs are ignored. */
    private suspend fun resolvePlayableItems(requested: List<MediaItem>): List<MediaItem> {
        val session = sessionStore.load()
        return requested.mapNotNull { item ->
            val entry = item.mediaId.toIntOrNull()?.let { itemFactory.findEntry(it) }
                ?.takeIf { itemFactory.isPlayable(it, session) }
                ?: return@mapNotNull null
            itemFactory.mediaItem(entry, itemFactory.resumePositionMs(entry), session)
        }
    }

    private suspend fun resolvePlaybackRequest(
        requested: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): MediaSession.MediaItemsWithStartPosition {
        val session = sessionStore.load()
        val requestedEntries = requested.mapNotNull { item ->
            item.mediaId.toIntOrNull()?.let { itemFactory.findEntry(it) }
                ?.takeIf { itemFactory.isPlayable(it, session) }
        }
        if (requestedEntries.isEmpty()) {
            throw UnsupportedOperationException("No locally known playable episode requested")
        }
        val queue = itemFactory.queueEntries().filter { itemFactory.isPlayable(it, session) }
        val (entries, expandedIndex) = MediaLibraryTree.expandToQueue(requestedEntries, queue) { a, b ->
            a.episodeId == b.episodeId
        }
        val index = when {
            entries !== requestedEntries -> expandedIndex
            startIndex == C.INDEX_UNSET -> 0
            else -> startIndex.coerceIn(0, entries.lastIndex)
        }
        val items = entries.map { entry ->
            itemFactory.mediaItem(entry, itemFactory.resumePositionMs(entry), session)
        }
        // Expanded within the queue: the episode resumes where it stopped. One episode outside the
        // queue (followed by the queue, Q-31) keeps the position the controller asked for.
        val expandedWithinQueue = entries !== requestedEntries &&
            queue.any { it.episodeId == requestedEntries.singleOrNull()?.episodeId }
        val position = if (startPositionMs == C.TIME_UNSET || expandedWithinQueue) {
            itemFactory.startPositionMs(
                entries[index],
                items[index].mediaMetadata.extras?.getLong(PlaybackViewModel.EXTRA_RESUME_POSITION_MS, 0) ?: 0,
            )
        } else {
            startPositionMs
        }
        return MediaSession.MediaItemsWithStartPosition(items, index, position)
    }

    /** What Play resumes after the process died: the interrupted episode, within its queue. */
    private suspend fun resumptionItems(): MediaSession.MediaItemsWithStartPosition {
        val session = sessionStore.load()
        val finished = itemFactory.finishedEntry(playbackPreferences.finishedInPlaceId)
        val (current, positionMs) = (finished?.let { it to itemFactory.startPositionMs(it, 0L) } ?: itemFactory.currentEntry())
            ?.takeIf { itemFactory.isPlayable(it.first, session) }
            ?: run {
                val first = itemFactory.queueEntries()
                    .firstOrNull { itemFactory.isPlayable(it, session) }
                    ?: throw UnsupportedOperationException("Nothing to resume")
                first to itemFactory.startPositionMs(first, itemFactory.resumePositionMs(first))
            }
        val queue = itemFactory.queueEntries().filter { itemFactory.isPlayable(it, session) }
        val (entries, index) = MediaLibraryTree.expandToQueue(listOf(current), queue) { a, b ->
            a.episodeId == b.episodeId
        }
        val items = entries.mapIndexed { itemIndex, entry ->
            val resume = if (itemIndex == index) positionMs else itemFactory.resumePositionMs(entry)
            itemFactory.mediaItem(entry, resume, session)
        }
        return MediaSession.MediaItemsWithStartPosition(items, index, positionMs)
    }

    private companion object {
        const val RESUME_AFTER_IGNITION_MS = 12 * 60 * 60 * 1_000L
        const val PAUSE_BEFORE_DARK_MS = 10_000L
        const val SESSION_ID = "nookast-playback"
        const val PROGRESS_INTERVAL_MS = 5_000L
        private const val HEARD_INTERVAL_MS = 60_000L
        private const val HEARD_RSS_INTERVAL_MS = 10_000L

        /** «Go back» after a rewind; also shorter, so that it never points behind the playback. */
        private const val REWIND_MESSAGE_MS = 10_000L
        const val INTRO_TOLERANCE_MS = 5_000L

        /** Q-32: the next episode is checked this long after a start, so the two do not compete. */
        private const val NEXT_WARM_DELAY_MS = 15_000L

        /** Q-32: and once more in the last minutes of this one. */
        private const val NEXT_WARM_BEFORE_END_MS = 5L * 60 * 1_000

        /** Q-32: what Media3 buffers of the next item ahead, in microseconds. */
        private const val NEXT_PRELOAD_US = 30_000_000L

        /** A pause longer than this starts a new playback session on resume. */
        const val LONG_PAUSE_MS = 60_000L
        const val FINAL_WRITE_TIMEOUT_MS = 1_500L
        const val PINEPODS_API_KEY_HEADER = "Api-Key"
    }
}

/** Controller identity for the control journal: package, uid and trust, never user data. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private fun describeController(controller: MediaSession.ControllerInfo): String =
    "${controller.packageName} uid=${controller.uid} trusted=${controller.isTrusted}"

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private fun describeParams(params: LibraryParams?): String =
    if (params == null) {
        "params=null"
    } else {
        "recent=${params.isRecent} offline=${params.isOffline} suggested=${params.isSuggested} " +
            "extras=${ControlJournalFormat.bundleKeys(params.extras)}"
    }

private data class PlaybackContextSnapshot(
    val episodeId: Int,
    val title: String,
    val podcastName: String,
    val artworkUrl: String,
    val mediaUrl: String,
    val description: String,
    val publishedAt: String,
    val positionMs: Long,
    val durationMs: Long?,
    val completed: Boolean,
    val updatedAtEpochMs: Long,
)

/** A completed episode comes back only as [finishedId], the one left finished in the player (DEC-105). */
internal fun restorablePlaybackEpisodeId(context: CurrentPlaybackContextEntity, finishedId: Int = 0): Int? {
    val id = context.pinePodsEpisodeId
        ?: runCatching { rssLocalPlaybackId(context.episodeCacheKey) }.getOrNull()
    return id?.takeIf { !context.completed || it == finishedId }
}

private fun seekPlayerBy(player: Player, deltaMs: Long) {
    val target = (player.currentPosition + deltaMs).coerceAtLeast(0)
    val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
    player.seekTo(if (durationMs != null) target.coerceAtMost(durationMs) else target)
}

/** The URI without [name]: keeps the stream key out of player errors and logs. */
private fun Uri.withoutQueryParameter(name: String): Uri {
    if (getQueryParameter(name) == null) return this
    val builder = buildUpon().clearQuery()
    queryParameterNames.filter { it != name }.forEach { key ->
        getQueryParameters(key).forEach { value -> builder.appendQueryParameter(key, value) }
    }
    return builder.build()
}

/** Seek by the Settings intervals as session commands: System UI shows only those in its slots. */
private const val FOLLOW_SERVER_DELAY_MS = 1_500L
private const val FOLLOW_SERVER_TOLERANCE_MS = 15_000L

private const val SEEK_BACK_ACTION = "ru.e1173.nookast.SEEK_BACK"
private const val SEEK_FORWARD_ACTION = "ru.e1173.nookast.SEEK_FORWARD"
private val SEEK_BACK_COMMAND by lazy { SessionCommand(SEEK_BACK_ACTION, Bundle.EMPTY) }
private val SEEK_FORWARD_COMMAND by lazy { SessionCommand(SEEK_FORWARD_ACTION, Bundle.EMPTY) }

/** The closest platform icon for a seek interval; other values get the generic one. */
internal fun seekBackIcon(seconds: Int): Int = when (seconds) {
    5 -> CommandButton.ICON_SKIP_BACK_5
    10 -> CommandButton.ICON_SKIP_BACK_10
    15 -> CommandButton.ICON_SKIP_BACK_15
    30 -> CommandButton.ICON_SKIP_BACK_30
    else -> CommandButton.ICON_SKIP_BACK
}

internal fun seekForwardIcon(seconds: Int): Int = when (seconds) {
    5 -> CommandButton.ICON_SKIP_FORWARD_5
    10 -> CommandButton.ICON_SKIP_FORWARD_10
    15 -> CommandButton.ICON_SKIP_FORWARD_15
    30 -> CommandButton.ICON_SKIP_FORWARD_30
    else -> CommandButton.ICON_SKIP_FORWARD
}
