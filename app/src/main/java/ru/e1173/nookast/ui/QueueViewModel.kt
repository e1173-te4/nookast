package ru.e1173.nookast.ui

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import ru.e1173.nookast.R
import ru.e1173.nookast.app.actionErrorHandler
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.app.survivingStorageErrors
import ru.e1173.nookast.core.session.SessionRepository
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.podcastFreshnessOf
import ru.e1173.nookast.data.feedsReadLately
import ru.e1173.nookast.data.local.QueueEpisodeEntity
import ru.e1173.nookast.data.local.DashboardCacheEntity
import ru.e1173.nookast.data.local.DashboardContinueLocalEntry
import ru.e1173.nookast.data.local.PodcastMutationKind
import ru.e1173.nookast.data.local.PodcastOutboxEntity
import ru.e1173.nookast.data.local.PodcastSubscriptionEntity
import ru.e1173.nookast.data.local.OfflinePodcastCacheRepository
import ru.e1173.nookast.data.local.toPodcastDetails
import ru.e1173.nookast.data.local.ProgressOutboxEntity
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.data.local.SavedEpisodeOutboxEntity
import ru.e1173.nookast.data.remote.QueueClient
import ru.e1173.nookast.data.remote.DashboardClient
import ru.e1173.nookast.data.remote.DashboardSnapshot
import ru.e1173.nookast.data.remote.dashboardSnapshotFromCacheJson
import ru.e1173.nookast.data.remote.toCacheJson
import ru.e1173.nookast.data.remote.PodcastDetails
import ru.e1173.nookast.data.remote.PodcastDetailsClient
import ru.e1173.nookast.data.remote.PublicRssFeedClient
import ru.e1173.nookast.data.remote.PublicRssFetchResult
import ru.e1173.nookast.data.remote.RssFeedValidators
import ru.e1173.nookast.data.remote.PodcastFeedClient
import ru.e1173.nookast.data.remote.FeedChangeRefused
import ru.e1173.nookast.data.remote.ServerFeedError
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ru.e1173.nookast.core.errors.bestEffort
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.data.remote.QueueLoadException
import ru.e1173.nookast.data.remote.SyncErrorCategory
import ru.e1173.nookast.core.sync.HiddenEpisodes
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.core.sync.SyncRepository
import ru.e1173.nookast.core.sync.reporting
import ru.e1173.nookast.offline.EpisodeDownloadState
import ru.e1173.nookast.offline.LocalDownloadedEpisode
import ru.e1173.nookast.player.PlaybackPreferences
import ru.e1173.nookast.player.QueueInsertionPosition
import ru.e1173.nookast.player.QueueSwipeAction
import ru.e1173.nookast.player.PlaybackStorage
import ru.e1173.nookast.player.ArtworkBitmapRepository
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation
import ru.e1173.nookast.sync.QueueMutation
import ru.e1173.nookast.sync.SyncWorkScheduler

data class QueueUiState(
    val entries: List<QueueListEntry> = emptyList(),
    val isRefreshing: Boolean = false,
    val error: QueueLoadError? = null,
    val lastUpdatedEpochMs: Long? = null,
    val pendingProgressCount: Int = 0,
    val pendingQueueCount: Int = 0,
    val syncError: SyncErrorCategory? = null,
    val downloadStates: Map<Int, EpisodeDownloadState> = emptyMap(),
    val downloadProgress: Map<Int, Float?> = emptyMap(),
    val aheadCacheBytes: Long = 0,
    val offlineDownloadBytes: Long = 0,
    val aheadCacheClearPending: Boolean = false,
    val podcastDetails: Map<Int, PodcastDetails> = emptyMap(),
    val podcastDetailsLoading: Set<Int> = emptySet(),
    val podcasts: List<PodcastSubscriptionEntity> = emptyList(),
    // Pills over the covers in Podcasts: only shows that are not [PodcastFreshness.ACTIVE].
    val podcastFreshness: Map<Int, ru.e1173.nookast.data.PodcastFreshness> = emptyMap(),
    // Feeds the server keeps failing to read (PinePods 0.9.1+ «Feed problems»), by podcast id.
    val serverFeedProblems: Map<Int, ru.e1173.nookast.data.remote.ServerFeedProblem> = emptyMap(),
    // Podcasts whose feed the phone itself read lately: a server problem with them is the server's alone.
    val feedsReadByPhone: Set<Int> = emptySet(),
    // Podcasts whose feed the server is reading now at the user's request, and those whose last such read failed.
    val podcastFeedRefreshing: Set<Int> = emptySet(),
    val podcastFeedRefreshFailed: Set<Int> = emptySet(),
    /** False when the server does not search podcasts (0.9.3): they are added by feed link. */
    val searchEnabled: Boolean = true,
    /** Which number the podcast tiles show, as chosen on the server; null on a server without the setting. */
    val podcastCount: ru.e1173.nookast.data.remote.PodcastCountDisplay? = null,
    val podcastsRefreshing: Boolean = false,
    val podcastsError: QueueLoadError? = null,
    val pendingPodcastCount: Int = 0,
    val pendingSavedEpisodeCount: Int = 0,
    val savedEpisodeOverrides: Map<Int, Boolean> = emptyMap(),
    /** «Not listening» (BL-071) as Room has it. */
    val hiddenEpisodes: HiddenEpisodes = HiddenEpisodes(),
    /** The user's server labels by episode (BL-081). */
    val episodeLabels: Map<Int, List<ru.e1173.nookast.core.sync.EpisodeLabel>> = emptyMap(),
    val podcastDetailsById: Map<Int, PodcastDetails> = emptyMap(),
    val podcastDetailsByIdLoading: Set<Int> = emptySet(),
    val podcastActionsInProgress: Set<Int> = emptySet(),
    val podcastActionErrors: Map<Int, QueueLoadError> = emptyMap(),
    val pendingPodcastEpisodeProgress: Map<Int, ProgressOutboxEntity> = emptyMap(),
    val podcastEpisodeProgressUpdatedAt: Map<Int, Long> = emptyMap(),
    /** Changes whenever the Room catalog has newer artwork metadata. */
    val artworkRevisionEpochMs: Long = 0,
    val dashboard: DashboardSnapshot? = null,
    val dashboardRefreshing: Boolean = false,
    val dashboardError: QueueLoadError? = null,
    val localDownloads: List<LocalDownloadedEpisode> = emptyList(),
    val dashboardContinueEntries: List<DashboardContinueLocalEntry> = emptyList(),
    /** The Dashboard has read its disk cache, continue list and downloads: until then it stays
     *  hidden instead of showing empty sections that then jump (user, 29.10.2026). */
    val dashboardLocalReady: Boolean = false,
) {
    val hasRunningDownloads: Boolean
        get() = downloadStates.values.any { it == EpisodeDownloadState.QUEUED || it == EpisodeDownloadState.DOWNLOADING }

    /** The last pass left something undelivered, could not read the queue, or failed inside the app. */
    val syncNeedsAttention: Boolean get() = syncError != null || error != null
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class QueueViewModel(
    application: Application,
) : AndroidViewModel(application) {
    /** What a screen starts: a storage error is told to the user and does not close the app (BL-055). */
    private val actionScope = viewModelScope + application.actionErrorHandler("library")
    private val clock: Clock = Clock.systemUTC()

    // What the Dashboard waits for before it shows (see QueueUiState.dashboardLocalReady).
    private var dashboardCacheRead = false
    private var dashboardContinueRead = false
    private var localDownloadsRead = false
    private val database = SyncDatabase.open(application)
    private val syncStore = SyncStore(database)
    private val offlinePodcastCache = OfflinePodcastCacheRepository(
        podcastDao = syncStore.podcastDao,
        offlineCacheDao = database.offlineCacheDao(),
        promoteDeferredIntents = syncStore::promoteDeferredEpisodeIntents,
    )
    private val sessionStore = application.appGraph.session
    private val notices = application.appGraph.undoNotices
    private val podcastDetailsClient = PodcastDetailsClient()
    private val publicRssFeedClient = PublicRssFeedClient()
    private val podcastFeedClient = PodcastFeedClient()
    private val libraryRefresher = application.appGraph.libraryRefresher
    private val dashboardClient = DashboardClient()
    private val downloadManager = application.appGraph.downloads
    private val playbackPreferences = PlaybackPreferences(application)
    private val playbackStorage = PlaybackStorage(application)
    private val artworkRepository = ArtworkBitmapRepository.get(application)
    private var refreshJob: Job? = null
    private val podcastDetailsJobs = mutableMapOf<Int, Job>()
    private val podcastDetailsByIdJobs = mutableMapOf<Int, Job>()
    private val focusedPodcastIds = MutableStateFlow<List<Int>>(emptyList())
    private val focusedEpisodeIds = MutableStateFlow<List<Int>>(emptyList())
    private var podcastCatalogJob: Job? = null
    private var dashboardJob: Job? = null
    private var downloadStatesRefreshJob: Job? = null
    private val syncMutex = Mutex()
    private val connectivityManager = application.getSystemService(
        Context.CONNECTIVITY_SERVICE,
    ) as ConnectivityManager
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // A validated network wakes the process scheduler; nothing to do here (I7).
            getApplication<Application>().appGraph.syncScheduler.requestSync()
        }
    }

    private val _state = MutableStateFlow(QueueUiState())
    val state: StateFlow<QueueUiState> = _state.asStateFlow()

    init {
        actionScope.launch {
            // Most passes run without this screen: its errors appear and go away with them.
            application.appGraph.syncScheduler.status.collect { status ->
                _state.update {
                    it.copy(
                        error = loadErrorAfterPass(it.error, status),
                        syncError = it.syncError.takeUnless { status.succeeded },
                    )
                }
            }
        }
        actionScope.launch {
            combine(
                syncStore.queueDao.observeQueueEntries(),
                syncStore.queueDao.observeQueueState(),
                database.syncV8Dao().observeDirtyProgressCount(),
                database.syncV8Dao().observeQueueIntentCount(),
            ) { entries, queueState, pendingProgress, pendingQueue ->
                QueueSnapshot(entries, queueState?.fetchedAtEpochMs, pendingProgress, pendingQueue)
            }.survivingStorageErrors(application, "library").collect { snapshot ->
                _state.update {
                    it.copy(
                        entries = snapshot.entries,
                        lastUpdatedEpochMs = snapshot.lastUpdatedEpochMs,
                        pendingProgressCount = snapshot.pendingProgressCount,
                        pendingQueueCount = snapshot.pendingQueueCount,
                    )
                }
                refreshDownloadStates(snapshot.entries)
            }
        }
        actionScope.launch {
            val options = application.appGraph.serverOptions
            launch(Dispatchers.IO) { sessionStore.state.collect { state -> state.session?.let(options::show) } }
            options.values.collect { values -> _state.update { it.copy(searchEnabled = values.searchEnabled, podcastCount = values.podcastCount) } }
        }
        actionScope.launch {
            application.appGraph.syncRepository.observeHiddenEpisodes().survivingStorageErrors(application, "library")
                .collect { hidden -> _state.update { it.copy(hiddenEpisodes = hidden) } }
        }
        actionScope.launch {
            application.appGraph.syncRepository.observeEpisodeLabels().survivingStorageErrors(application, "library")
                .collect { labels -> _state.update { it.copy(episodeLabels = labels) } }
        }
        actionScope.launch {
            database.syncV8Dao().observeDirtyProgress().survivingStorageErrors(application, "library").collect { pending ->
                _state.update {
                    it.copy(
                        pendingPodcastEpisodeProgress = pending.associate { row ->
                            row.episodeId to ProgressOutboxEntity(
                                episodeId = row.episodeId,
                                positionMs = row.positionMs,
                                durationMs = row.durationMs,
                                completed = row.completed,
                                cause = row.cause,
                                localSequence = row.intentCounter,
                                recordedAtEpochMs = row.updatedAtEpochMs,
                            )
                        },
                    )
                }
            }
        }
        actionScope.launch {
            // Every playback tick writes a row; reading two columns, off the main thread and at most
            // once a second keeps that from rebuilding the UI state every 5 s (N-07).
            syncStore.progressDao.observeProgressUpdateTimes()
                .debounce(PROGRESS_TIMES_DEBOUNCE_MS)
                .map { rows -> rows.associate { it.episodeId to it.updatedAtEpochMs } }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .survivingStorageErrors(application, "library")
                .collect { times ->
                    _state.update { it.copy(podcastEpisodeProgressUpdatedAt = times) }
                }
        }
        actionScope.launch {
            combine(
                syncStore.podcastDao.observeSubscriptions(),
                database.offlineCacheDao().observeLatestPublished(),
                database.offlineCacheDao().observeRssRefreshStates(),
            ) { podcasts, latest, states -> podcastFreshnessOf(podcasts, latest, states) to feedsReadLately(states) }
                .batched(CATALOG_BATCH_MS) { _, _ -> false }
                .flowOn(kotlinx.coroutines.Dispatchers.Default).survivingStorageErrors(application, "library").collect { (freshness, readByPhone) ->
                _state.update { it.copy(podcastFreshness = freshness, feedsReadByPhone = readByPhone) }
            }
        }
        actionScope.launch {
            combine(
                syncStore.podcastDao.observeSubscriptions(),
                syncStore.podcastDao.observePendingCount(),
            ) { podcasts, pendingCount -> podcasts to pendingCount }
                // A subscription added or removed and a change waiting for the server are the listener's own.
                .batched(CATALOG_BATCH_MS) { (shown, waiting), (next, waitingNow) ->
                    waiting != waitingNow || shown.size != next.size || shown.indices.any { shown[it].podcastId != next[it].podcastId }
                }
                .survivingStorageErrors(application, "library")
                .collect { (podcasts, pendingCount) ->
                    ru.e1173.nookast.diagnostics.PerfCounters.listUpdates.incrementAndGet()
                    _state.update {
                        it.copy(
                            podcasts = podcasts,
                            pendingPodcastCount = pendingCount,
                            artworkRevisionEpochMs = podcasts.maxOfOrNull {
                                podcast -> podcast.refreshedAtEpochMs
                            } ?: 0L,
                            dashboard = it.dashboard?.withPodcastArtwork(podcasts),
                        )
                    }
                }
        }
        actionScope.launch {
            // Podcast covers are fetched to the disk cache in the background, so scrolling the
            // podcast list only decodes local files instead of waiting for each cover's network
            // request as it comes into view (APK-2.1). Nothing is held in memory.
            syncStore.podcastDao.observeSubscriptions()
                .map { podcasts -> podcasts.map(PodcastSubscriptionEntity::artworkUrl).filter(String::isNotBlank).toSet() }
                .distinctUntilChanged()
                .debounce(ARTWORK_PREFETCH_DEBOUNCE_MS)
                .survivingStorageErrors(application, "library")
                .collect { urls ->
                    withContext(Dispatchers.IO) {
                        val permits = Semaphore(ARTWORK_PREFETCH_CONCURRENCY)
                        coroutineScope {
                            urls.forEach { url ->
                                launch { permits.withPermit { bestEffort { artworkRepository.isUsable(url) } } }
                            }
                        }
                    }
                }
        }
        actionScope.launch {
            // Only podcasts the UI is showing: the selected one and those of focused episodes
            // (current and pending). Catalog refreshes write podcast after podcast; debounce
            // coalesces those bursts instead of rebuilding state on every write.
            val episodePodcastIds = focusedEpisodeIds.flatMapLatest { ids ->
                if (ids.isEmpty()) {
                    flowOf(emptyList())
                } else {
                    combine(ids.map { offlinePodcastCache.observePodcastIdForEpisode(it) }) {
                        it.filterNotNull()
                    }
                }
            }
            var previousDetails: Map<Int, PodcastDetails> = emptyMap()
            combine(focusedPodcastIds, episodePodcastIds) { selected, ofEpisodes ->
                (selected + ofEpisodes).toSet()
            }
                .distinctUntilChanged()
                .flatMapLatest { ids -> offlinePodcastCache.observePodcastDetails(ids) }
                .debounce(PODCAST_DETAILS_DEBOUNCE_MS)
                .map { cached ->
                    buildPodcastDetailsSnapshot(cached, previousDetails).also { previousDetails = it.byPodcastId }
                }
                // Unchanged podcasts keep their previous instances, so this check and the state
                // comparison on the main thread are identity checks. Comparing fresh copies deep
                // (hundreds of episodes for each of hundreds of episode keys) froze the UI for
                // seconds on every catalog write (ANR, APK-2.1).
                .distinctUntilChanged { old, new -> old.byPodcastId == new.byPodcastId }
                .flowOn(Dispatchers.Default)
                .survivingStorageErrors(application, "library")
                .collect { snapshot ->
                _state.update { current ->
                    current.copy(
                        podcastDetails = snapshot.byEpisodeId,
                        podcastDetailsById = snapshot.byPodcastId,
                    )
                }
            }
        }
        actionScope.launch {
            syncStore.dashboardDao.observe().survivingStorageErrors(application, "library").collect { cached ->
                val dashboard = withContext(Dispatchers.Default) {
                    cached?.payloadJson?.let(::dashboardSnapshotFromCacheJson)
                }
                if (cached != null && dashboard == null) {
                    dashboardCacheRead = true
                    markDashboardReady()
                    return@collect
                }
                dashboardCacheRead = true
                _state.update { it.copy(dashboard = dashboard) }
                markDashboardReady()
            }
        }
        actionScope.launch {
            syncStore.dashboardDao.observeContinueEntries().survivingStorageErrors(application, "library").collect { entries ->
                dashboardContinueRead = true
                _state.update { it.copy(dashboardContinueEntries = entries) }
                markDashboardReady()
            }
        }
        actionScope.launch {
            syncStore.savedEpisodeDao.observeAll().survivingStorageErrors(application, "library").collect { pending ->
                _state.update { current ->
                    current.copy(
                        pendingSavedEpisodeCount = pending.size,
                        savedEpisodeOverrides = current.savedEpisodeOverrides +
                            pending.associate { it.episodeId to it.desiredSaved },
                    )
                }
            }
        }
        connectivityManager.registerDefaultNetworkCallback(networkCallback)
        refreshStorageStats()
        actionScope.launch {
            // Asks only while something is on its way, not for the whole life of the screen.
            _state.map { it.hasRunningDownloads }.distinctUntilChanged().collectLatest { running ->
                while (running) {
                    delay(750)
                    refreshDownloadStates(_state.value.entries)
                }
            }
        }
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        val session = sessionStore.load() ?: return
        refreshJob = actionScope.launch {
            synchronizeAndRefresh(showSpinner = true)
        }
    }

    fun removeFromQueue(episodeId: Int) {
        val index = _state.value.entries.indexOfFirst { it.episodeId == episodeId }
        enqueueQueueMutation(
            QueueMutation.Remove(
                episodeId = episodeId,
                operationId = UUID.randomUUID().toString(),
            ),
        ) {
            if (index >= 0) notices.show(R.string.queue_removed) { returnToQueue(episodeId, index) }
        }
    }

    /** «Undo» of a removal: back to the place it had. */
    private fun returnToQueue(episodeId: Int, index: Int) {
        actionScope.launch {
            // Queued again meanwhile: that place is the newer choice.
            if (episodeId in withContext(Dispatchers.IO) { localQueue() }) return@launch
            enqueueQueueMutation(QueueMutation.Add(episodeId, destinationIndex = index, operationId = UUID.randomUUID().toString()))
        }
    }

    /** «Undo» of a swipe into the queue; what has started to play since stays there. */
    private fun takeBackFromQueue(episodeId: Int) {
        actionScope.launch {
            val current = withContext(Dispatchers.IO) { database.offlineCacheDao().getCurrentPlaybackContext()?.pinePodsEpisodeId }
            if (current != episodeId) enqueueQueueMutation(QueueMutation.Remove(episodeId, UUID.randomUUID().toString()))
        }
    }

    private suspend fun localQueue(): List<Int> = getApplication<Application>().appGraph.syncRepository.localQueue()

    fun moveInQueue(episodeId: Int, delta: Int) {
        val currentIndex = _state.value.entries.indexOfFirst { it.episodeId == episodeId }
        if (currentIndex < 0) return
        val ids = _state.value.entries.map(QueueListEntry::episodeId)
        val destination = (currentIndex + delta).coerceIn(0, ids.lastIndex)
        if (destination != currentIndex) moveInQueueBelow(episodeId, (ids - episodeId).take(destination))
    }

    /**
     * Puts the episode right under [above], the rows over it on screen. Not an index, and not compared with the
     * queue here: either may be older than what the user sees (S104, S105).
     */
    fun moveInQueueBelow(episodeId: Int, above: List<Int>) =
        enqueueQueueMutation(QueueMutation.Move(episodeId = episodeId, above = above, operationId = UUID.randomUUID().toString()))

    fun addStartedEpisodeToQueue(entry: QueueListEntry?) {
        entry ?: return
        if (!playbackPreferences.autoAddStartedEpisodeToQueue) return
        enqueueEpisodeIfMissing(entry, playbackPreferences.playbackStartQueuePosition)
    }

    fun addEpisodeToQueue(entry: QueueListEntry) {
        enqueueEpisodeIfMissing(entry, playbackPreferences.manualQueuePosition)
    }

    /** By a swipe in the inbox, where the row leaves the list and a slip of the thumb is easy. */
    fun addEpisodeToQueueUndoable(entry: QueueListEntry) {
        enqueueEpisodeIfMissing(entry, playbackPreferences.manualQueuePosition) {
            notices.show(R.string.queue_added) { takeBackFromQueue(entry.episodeId) }
        }
    }

    fun addEpisodesToQueue(
        entries: List<QueueListEntry>,
        onLocalCommit: (Boolean) -> Unit,
    ) {
        val unique = entries.distinctBy(QueueListEntry::episodeId)
        if (unique.isEmpty()) {
            onLocalCommit(true)
            return
        }
        actionScope.launch {
            val position = playbackPreferences.manualQueuePosition
            val ordered = if (position == QueueInsertionPosition.FIRST) {
                unique.asReversed()
            } else {
                unique
            }
            // After the current one, several episodes keep their order: each lands after the one before.
            val afterCurrent = if (position == QueueInsertionPosition.AFTER_CURRENT) withContext(Dispatchers.IO) { afterCurrentIndex() } else 0
            val committed = try {
                withContext(Dispatchers.IO) {
                    ordered.forEachIndexed { index, entry ->
                        val now = clock.millis()
                        val destination = when (position) {
                            QueueInsertionPosition.AFTER_CURRENT -> afterCurrent + index
                            QueueInsertionPosition.FIRST -> 0
                            QueueInsertionPosition.LAST -> null
                        }
                        if (entry.episodeId > 0) {
                            syncStore.cacheEpisodeAndEnqueueIfMissing(
                                episode = entry.toEpisodeCache(now),
                                mutation = QueueMutation.Add(
                                    episodeId = entry.episodeId,
                                    destinationIndex = destination,
                                    operationId = UUID.randomUUID().toString(),
                                ),
                                createdAtEpochMs = now,
                            )
                        } else {
                            val cacheKey = requireNotNull(
                                offlinePodcastCache.findRssOnlyEpisode(entry.episodeId)?.cacheKey,
                            )
                            syncStore.stageDeferredQueue(
                                episodeCacheKey = cacheKey,
                                desiredQueued = true,
                                destinationIndex = destination,
                                createdAtEpochMs = now,
                            )
                        }
                    }
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (committed) SyncWorkScheduler.enqueueImmediate(getApplication())
            onLocalCommit(committed)
            if (committed) synchronizeAndRefresh(showSpinner = false, refreshRemote = false)
        }
    }

    fun downloadEpisode(entry: QueueListEntry) {
        actionScope.launch {
            val state = withContext(Dispatchers.IO) {
                val podcastId = entry.episodeId.takeIf { it > 0 }
                    ?.let { id -> offlinePodcastCache.episodesByPinePodsIds(listOf(id))[id]?.podcastId }
                downloadManager.enqueue(entry, podcastId = podcastId)
            }
            _state.update {
                it.copy(
                    downloadStates = it.downloadStates + (entry.episodeId to state),
                    downloadProgress = it.downloadProgress + (entry.episodeId to null),
                )
            }
            refreshStorageStats()
        }
    }

    /**
     * A download started elsewhere (the player's own, for an episode outside the queue): once the manager
     * has it, put it in [QueueUiState.downloadStates], so the 750 ms poll follows it and the dock shows
     * progress and then «downloaded». The enqueue runs on its own coroutine, hence the short wait; a
     * FAILED left by an earlier try is not its answer, so the wait goes on until the new one shows.
     */
    fun followDownload(episodeId: Int) {
        if (episodeId <= 0) return
        actionScope.launch {
            var progress = withContext(Dispatchers.IO) { downloadManager.progress(episodeId) }
            var tries = 1
            while (progress.state !in FOLLOWED_DOWNLOAD_STATES && tries < FOLLOW_DOWNLOAD_TRIES) {
                delay(250)
                progress = withContext(Dispatchers.IO) { downloadManager.progress(episodeId) }
                tries++
            }
            _state.update {
                it.copy(
                    downloadStates = it.downloadStates + (episodeId to progress.state),
                    downloadProgress = it.downloadProgress + (episodeId to progress.fraction),
                )
            }
        }
    }

    fun removeEpisodeDownload(episodeId: Int) {
        actionScope.launch {
            withContext(Dispatchers.IO) { downloadManager.remove(episodeId) }
            _state.update {
                it.copy(
                    downloadStates = it.downloadStates +
                        (episodeId to EpisodeDownloadState.NOT_DOWNLOADED),
                    downloadProgress = it.downloadProgress - episodeId,
                )
            }
            refreshStorageStats()
        }
    }

    /** The episode in the player; before the player restores it on a cold start, the saved one counts. */
    private suspend fun openEpisodeId(): Int? = ru.e1173.nookast.player.PlaybackActivity.openEpisodeId
        ?: database.offlineCacheDao().getCurrentPlaybackContext()
            ?.let { ru.e1173.nookast.player.restorablePlaybackEpisodeId(it, playbackPreferences.finishedInPlaceId) }

    /** What «Delete all downloads» would take: the question names it before anything is deleted. */
    suspend fun removableDownloads(): ru.e1173.nookast.offline.RemovableDownloads = withContext(Dispatchers.IO) {
        downloadManager.removable(openEpisodeId())
    }

    /** Every download on the device but the open episode's (DEC-105). */
    fun removeAllDownloads() {
        actionScope.launch {
            val removed = withContext(Dispatchers.IO) {
                val saved = openEpisodeId()
                downloadManager.removeAllButOpen { ru.e1173.nookast.player.PlaybackActivity.openEpisodeId ?: saved }
            }
            _state.update {
                it.copy(
                    downloadStates = it.downloadStates + removed.associateWith { EpisodeDownloadState.NOT_DOWNLOADED },
                    downloadProgress = it.downloadProgress - removed.toSet(),
                )
            }
            refreshStorageStats()
        }
    }

    fun markEpisodePlayed(entry: QueueListEntry) {
        val durationMs = (entry.durationSeconds ?: 0).toLong().coerceAtLeast(0L) * 1_000L
        val now = clock.millis()
        actionScope.launch {
            withContext(Dispatchers.IO) {
                if (entry.episodeId > 0) {
                    syncStore.recordCompletionAndRemoveFromQueue(
                        progress = ProgressMutation(
                            episodeId = entry.episodeId,
                            positionMs = durationMs,
                            durationMs = durationMs.takeIf { it > 0L },
                            cause = ProgressCause.COMPLETE,
                            recordedAtEpochMs = now,
                        ),
                        removal = QueueMutation.Remove(
                            episodeId = entry.episodeId,
                            operationId = UUID.randomUUID().toString(),
                        ),
                        createdAtEpochMs = now,
                    )
                } else {
                    val cacheKey = offlinePodcastCache.findRssOnlyEpisode(entry.episodeId)?.cacheKey
                        ?: return@withContext
                    syncStore.stageDeferredCompletionAndQueueRemoval(
                        episodeCacheKey = cacheKey,
                        positionMs = durationMs,
                        durationMs = durationMs.takeIf { it > 0L },
                        createdAtEpochMs = now,
                    )
                }
            }
            if (entry.episodeId > 0) SyncWorkScheduler.enqueueImmediate(getApplication())
        }
    }

    fun markEpisodesPlayed(
        entries: List<QueueListEntry>,
        onLocalCommit: (Boolean) -> Unit = {},
    ) {
        val unique = entries.distinctBy(QueueListEntry::episodeId)
        if (unique.isEmpty()) {
            onLocalCommit(true)
            return
        }
        val queuedIds = _state.value.entries.mapTo(hashSetOf(), QueueListEntry::episodeId)
        val now = clock.millis()
        actionScope.launch {
            val committed = try {
                withContext(Dispatchers.IO) {
                    unique.forEach { entry ->
                        val durationMs = (entry.durationSeconds ?: 0)
                            .toLong()
                            .coerceAtLeast(0L) * 1_000L
                        if (entry.episodeId <= 0) {
                            val cacheKey = requireNotNull(
                                offlinePodcastCache.findRssOnlyEpisode(entry.episodeId)?.cacheKey,
                            )
                            syncStore.stageDeferredCompletionAndQueueRemoval(
                                episodeCacheKey = cacheKey,
                                positionMs = durationMs,
                                durationMs = durationMs.takeIf { it > 0L },
                                createdAtEpochMs = now,
                            )
                        } else if (entry.episodeId in queuedIds) {
                            syncStore.recordCompletionAndRemoveFromQueue(
                                progress = ProgressMutation(
                                    episodeId = entry.episodeId,
                                    positionMs = durationMs,
                                    durationMs = durationMs.takeIf { it > 0L },
                                    cause = ProgressCause.COMPLETE,
                                    recordedAtEpochMs = now,
                                ),
                                removal = QueueMutation.Remove(
                                    episodeId = entry.episodeId,
                                    operationId = UUID.randomUUID().toString(),
                                ),
                                createdAtEpochMs = now,
                            )
                        } else {
                            syncStore.recordProgress(
                                ProgressMutation(
                                    episodeId = entry.episodeId,
                                    positionMs = durationMs,
                                    durationMs = durationMs.takeIf { it > 0L },
                                    cause = ProgressCause.COMPLETE,
                                    recordedAtEpochMs = now,
                                ),
                            )
                        }
                    }
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (committed && unique.any { it.episodeId > 0 }) {
                SyncWorkScheduler.enqueueImmediate(getApplication())
            }
            onLocalCommit(committed)
        }
    }

    fun markEpisodesUnplayed(
        entries: List<QueueListEntry>,
        onLocalCommit: (Boolean) -> Unit = {},
    ) {
        val unique = entries.distinctBy(QueueListEntry::episodeId)
        if (unique.isEmpty()) {
            onLocalCommit(true)
            return
        }
        val now = clock.millis()
        actionScope.launch {
            val committed = try {
                withContext(Dispatchers.IO) {
                    unique.forEach { entry ->
                        val durationMs = entry.durationSeconds
                            ?.coerceAtLeast(0)
                            ?.toLong()
                            ?.times(1_000L)
                        if (entry.episodeId > 0) {
                            syncStore.recordProgress(
                                ProgressMutation(
                                    episodeId = entry.episodeId,
                                    positionMs = 0,
                                    durationMs = durationMs,
                                    cause = ProgressCause.UNCOMPLETE,
                                    recordedAtEpochMs = now,
                                ),
                            )
                        } else {
                            val cacheKey = requireNotNull(
                                offlinePodcastCache.findRssOnlyEpisode(entry.episodeId)?.cacheKey,
                            )
                            syncStore.stageDeferredProgress(
                                episodeCacheKey = cacheKey,
                                positionMs = 0,
                                durationMs = durationMs,
                                cause = ProgressCause.UNCOMPLETE,
                                createdAtEpochMs = now,
                            )
                        }
                    }
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (committed && unique.any { it.episodeId > 0 }) {
                SyncWorkScheduler.enqueueImmediate(getApplication())
            }
            onLocalCommit(committed)
        }
    }

    fun hideEpisode(episodeId: Int) = changeHidden {
        val undo = hideEpisode(episodeId)
        undo?.also { notices.show(R.string.episode_hidden_message) { changeHidden { undoHide(it) } } } != null
    }

    fun hideEpisodes(episodeIds: List<Int>) = changeHidden {
        val undos = hideEpisodes(episodeIds)
        if (undos.isNotEmpty()) {
            val message = if (undos.size == 1) R.string.episode_hidden_message else R.string.episodes_hidden_message
            notices.show(message) { changeHidden { undoHide(undos) } }
        }
        undos.isNotEmpty()
    }

    fun unhideEpisode(episodeId: Int) = changeHidden { unhideEpisode(episodeId) }

    private fun changeHidden(change: suspend SyncRepository.() -> Boolean) {
        actionScope.launch {
            val repository = getApplication<Application>().appGraph.syncRepository
            if (!withContext(Dispatchers.IO) { repository.change() }) return@launch
            SyncWorkScheduler.enqueueImmediate(getApplication())
            synchronizeAndRefresh(showSpinner = false, refreshRemote = false)
        }
    }

    fun toggleSavedEpisode(episodeId: Int, currentlySaved: Boolean) {
        val desiredSaved = !currentlySaved
        val now = clock.millis()
        _state.update { current ->
            current.copy(
                savedEpisodeOverrides = current.savedEpisodeOverrides +
                    (episodeId to desiredSaved),
            )
        }
        actionScope.launch {
            withContext(Dispatchers.IO) {
                if (episodeId > 0) {
                    syncStore.stageSavedEpisode(
                        SavedEpisodeOutboxEntity(
                            episodeId = episodeId,
                            desiredSaved = desiredSaved,
                            sequence = 0, // SyncStore gives the real number
                            createdAtEpochMs = now,
                        ),
                    )
                } else {
                    val cacheKey = offlinePodcastCache.findRssOnlyEpisode(episodeId)?.cacheKey
                        ?: return@withContext
                    syncStore.stageDeferredSaved(
                        episodeCacheKey = cacheKey,
                        desiredSaved = desiredSaved,
                        createdAtEpochMs = now,
                    )
                }
            }
            if (episodeId > 0) {
                SyncWorkScheduler.enqueueImmediate(getApplication())
                synchronizeAndRefresh(showSpinner = false, refreshRemote = false)
            }
        }
    }

    fun loadPodcastDetails(episodeId: Int) {
        focusedEpisodeIds.focus(episodeId)
        if (episodeId <= 0) return
        if (podcastDetailsJobs[episodeId]?.isActive == true) return
        val session = sessionStore.load() ?: return
        podcastDetailsJobs[episodeId] = actionScope.launch {
            val shouldRefresh = withContext(Dispatchers.IO) {
                offlinePodcastCache.isEpisodePodcastRefreshDue(episodeId, clock.millis())
            }
            if (!shouldRefresh) {
                podcastDetailsJobs.remove(episodeId)
                return@launch
            }
            _state.update { it.copy(podcastDetailsLoading = it.podcastDetailsLoading + episodeId) }
            bestEffort {
                withContext(Dispatchers.IO) {
                    podcastDetailsClient.fetch(session, episodeId).also { fetched ->
                        offlinePodcastCache.upsertPinePodsDetails(fetched, clock.millis())
                    }
                }
            }
            _state.update { current ->
                current.copy(podcastDetailsLoading = current.podcastDetailsLoading - episodeId)
            }
            podcastDetailsJobs.remove(episodeId)
        }
    }

    fun refreshPodcastCatalog() {
        startPodcastCatalogRefresh(forceRss = true)
    }

    /** The refresh that failed without internet, again: without re-reading every feed, as a pull does. */
    fun retryPodcastCatalog() {
        startPodcastCatalogRefresh(forceRss = false)
    }

    /**
     * Points a subscription at another RSS address (user, 6.11.2026). The phone reads the new feed
     * first, so a typo is caught before the server is touched; then the server saves it and reads it
     * at once (PinePods 0.9.1+), and says whether it could.
     */
    fun changeFeedUrl(podcastId: Int, rawUrl: String, onResult: (FeedUrlChangeResult) -> Unit) {
        val url = rawUrl.trim()
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "https" && parsed.scheme != "http")) {
            onResult(FeedUrlChangeResult.InvalidUrl)
            return
        }
        val session = sessionStore.load() ?: run {
            onResult(FeedUrlChangeResult.Offline)
            return
        }
        actionScope.launch {
            val result = withContext(Dispatchers.IO) {
                val feed = try {
                    when (val fetched = publicRssFeedClient.fetch(url, RssFeedValidators(null, null))) {
                        is PublicRssFetchResult.Modified -> fetched.feed
                        is PublicRssFetchResult.NotModified -> null
                    }
                } catch (error: QueueLoadException) {
                    return@withContext if (error.reason == QueueLoadError.NETWORK) {
                        FeedUrlChangeResult.DeviceCannotRead(offline = true)
                    } else {
                        FeedUrlChangeResult.DeviceCannotRead(offline = false)
                    }
                }
                try {
                    podcastFeedClient.changeFeedUrl(session, podcastId, url)
                    val problem = podcastFeedClient.refreshNow(session, podcastId)
                    if (problem != null) {
                        FeedUrlChangeResult.ServerCannotRead(problem.kind)
                    } else {
                        FeedUrlChangeResult.Saved(feed?.title.orEmpty(), feed?.episodes?.size ?: 0)
                    }
                } catch (error: FeedChangeRefused) {
                    FeedUrlChangeResult.Refused(error.serverMessage)
                } catch (error: QueueLoadException) {
                    if (error.reason == QueueLoadError.NETWORK) FeedUrlChangeResult.Offline else FeedUrlChangeResult.Refused("")
                }
            }
            if (result is FeedUrlChangeResult.Saved) {
                _state.update { it.copy(serverFeedProblems = it.serverFeedProblems - podcastId) }
            }
            if (result is FeedUrlChangeResult.Saved || result is FeedUrlChangeResult.ServerCannotRead) {
                // The new address reaches the local subscription, its RSS cache and details.
                startPodcastCatalogRefresh(forceRss = true)
            }
            onResult(result)
        }
    }

    /** [onlyMissing]: a library that was never read. Home names podcasts and plays them, and after the first sign-in nothing else asks. */
    fun refreshPodcastCatalogIfStale(onlyMissing: Boolean = false) {
        if (podcastCatalogJob?.isActive == true) return
        actionScope.launch {
            val shouldRefresh = withContext(Dispatchers.IO) {
                offlinePodcastCache.isCatalogRefreshDue(clock.millis()) &&
                    (!onlyMissing || database.podcastDao().getSubscriptions().isEmpty() || database.offlineCacheDao().hasUnreadPodcast())
            }
            if (shouldRefresh) startPodcastCatalogRefresh(forceRss = false)
        }
    }

    private fun startPodcastCatalogRefresh(forceRss: Boolean) {
        if (podcastCatalogJob?.isActive == true) return
        val session = sessionStore.load() ?: return
        podcastCatalogJob = actionScope.launch {
            _state.update { it.copy(podcastsRefreshing = true, podcastsError = null) }
            // One refresh shared with the background worker (N-04); the catalog rows land in Room
            // first and the list updates from there while per-podcast details follow.
            val result = runCatching {
                libraryRefresher.refresh(session, forceRss) {
                    _state.update { it.copy(podcastsError = null) }
                }
            }
            runCatching { withContext(Dispatchers.IO) { podcastFeedClient.problems(session) } }
                .onSuccess { problems -> _state.update { it.copy(serverFeedProblems = problems.associateBy { p -> p.podcastId }) } }
            // As with Home: a cancelled read has nothing to say.
            currentCoroutineContext().ensureActive()
            _state.update {
                it.copy(
                    podcastsRefreshing = false,
                    podcastsError = result.exceptionOrNull().toQueueLoadError(),
                )
            }
        }
    }

    /**
     * Refreshes Home. Opening the screen again within [DASHBOARD_FRESH_MS] of the last refresh does
     * nothing, and a refresh over data already shown is quiet (user, 9.11.2026: «Updating…» on every
     * visit, even after a second on another screen).
     */
    fun refreshDashboard(force: Boolean = false) {
        if (dashboardJob?.isActive == true) return
        val shown = _state.value.dashboard
        // After a failure the data is not fresh, however recent: the retry on the status line has to work.
        if (!force && shown != null && _state.value.dashboardError == null && clock.millis() - shown.refreshedAtEpochMs < DASHBOARD_FRESH_MS) return
        val session = sessionStore.load() ?: return
        dashboardJob = actionScope.launch {
            _state.update { it.copy(dashboardRefreshing = force || it.dashboard == null, dashboardError = null) }
            val previous = _state.value.dashboard
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    dashboardClient.fetch(
                        session = session,
                        cached = previous,
                        refreshedAtEpochMs = clock.millis(),
                        serverVersion = getApplication<Application>().appGraph.syncRepository.serverVersion(),
                    )
                }
            }
            // A cancelled read has nothing to say, and the next one may be on its way.
            currentCoroutineContext().ensureActive()
            val enrichedDashboard = result.getOrNull()?.withPodcastArtwork(_state.value.podcasts)
            enrichedDashboard?.let { dashboard ->
                // A full disk must not leave Home refreshing for ever.
                bestEffort {
                    withContext(Dispatchers.IO) {
                        syncStore.dashboardDao.upsert(
                            DashboardCacheEntity(
                                payloadJson = dashboard.toCacheJson(),
                                refreshedAtEpochMs = dashboard.refreshedAtEpochMs,
                            ),
                        )
                    }
                }
                currentCoroutineContext().ensureActive()
            }
            _state.update { current ->
                val savedIds = enrichedDashboard?.savedEpisodeIds
                val reconciledOverrides = if (savedIds == null) {
                    current.savedEpisodeOverrides
                } else {
                    current.savedEpisodeOverrides.filterNot { (episodeId, desiredSaved) ->
                        (episodeId in savedIds) == desiredSaved
                    }
                }
                current.copy(
                    dashboard = enrichedDashboard ?: current.dashboard,
                    dashboardRefreshing = false,
                    dashboardError = result.exceptionOrNull().toQueueLoadError(),
                    savedEpisodeOverrides = reconciledOverrides,
                )
            }
            refreshStorageStats()
        }
    }

    fun loadPodcastDetailsById(podcastId: Int) {
        if (podcastId <= 0) return
        focusedPodcastIds.focus(podcastId)
        refreshPodcastDownloadStates(podcastId)
        if (podcastDetailsByIdJobs[podcastId]?.isActive == true) return
        val session = sessionStore.load()
        val subscription = _state.value.podcasts.firstOrNull { it.podcastId == podcastId }
            ?: return
        podcastDetailsByIdJobs[podcastId] = actionScope.launch {
            val (shouldRefreshPinePods, shouldRefreshRss) = withContext(Dispatchers.IO) {
                offlinePodcastCache.isPodcastRefreshDue(podcastId, clock.millis()) to
                    offlinePodcastCache.isRssRefreshDue(podcastId, clock.millis())
            }
            if ((!shouldRefreshPinePods || session == null) && !shouldRefreshRss) {
                podcastDetailsByIdJobs.remove(podcastId)
                return@launch
            }
            _state.update {
                it.copy(podcastDetailsByIdLoading = it.podcastDetailsByIdLoading + podcastId)
            }
            bestEffort {
                withContext(Dispatchers.IO) {
                    if (shouldRefreshPinePods && session != null) {
                        runCatching {
                            podcastDetailsClient.fetchByPodcastId(session, podcastId)
                        }.getOrNull()?.let { fetched ->
                            offlinePodcastCache.upsertPinePodsDetails(fetched, clock.millis())
                        }
                    }
                    if (shouldRefreshRss) {
                        offlinePodcastCache.refreshPublicRss(
                            subscription = subscription,
                            client = publicRssFeedClient,
                            force = false,
                            refreshedAtEpochMs = clock.millis(),
                        )
                    }
                }
            }
            _state.update { current ->
                current.copy(
                    podcastDetailsByIdLoading = current.podcastDetailsByIdLoading - podcastId,
                )
            }
            refreshPodcastDownloadStates(podcastId)
            podcastDetailsByIdJobs.remove(podcastId)
        }
    }

    /**
     * The server reads this podcast's feed now (PinePods 0.9.1+), then the page reloads from it.
     * A pull asks for the cheap conditional read (`feed_problems/{id}/refresh`); «Refresh from
     * feed» asks for a full read (`refresh_podcast_details`, never with `reset_edits`). Online only:
     * nothing local changes, so there is nothing for the outbox.
     */
    fun refreshPodcastFromFeed(podcastId: Int, full: Boolean) {
        if (podcastId <= 0 || podcastId in _state.value.podcastFeedRefreshing) return
        val session = sessionStore.load() ?: return
        _state.update {
            it.copy(
                podcastFeedRefreshing = it.podcastFeedRefreshing + podcastId,
                podcastFeedRefreshFailed = it.podcastFeedRefreshFailed - podcastId,
            )
        }
        actionScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val problem = if (full) {
                        podcastFeedClient.refreshDetails(session, podcastId)
                        null
                    } else {
                        podcastFeedClient.refreshNow(session, podcastId)
                    }
                    offlinePodcastCache.upsertPinePodsDetails(podcastDetailsClient.fetchByPodcastId(session, podcastId), clock.millis())
                    problem
                }
            }
            _state.update { current ->
                val problems = outcome.getOrNull().let { problem ->
                    when {
                        outcome.isFailure -> current.serverFeedProblems
                        problem == null -> current.serverFeedProblems - podcastId
                        else -> current.serverFeedProblems + (podcastId to problem)
                    }
                }
                current.copy(
                    podcastFeedRefreshing = current.podcastFeedRefreshing - podcastId,
                    podcastFeedRefreshFailed = if (outcome.isFailure) current.podcastFeedRefreshFailed + podcastId else current.podcastFeedRefreshFailed,
                    serverFeedProblems = problems,
                )
            }
            refreshPodcastDownloadStates(podcastId)
        }
    }

    fun unsubscribePodcast(podcastId: Int) {
        if (podcastId <= 0 || podcastId in _state.value.podcastActionsInProgress) return
        _state.update {
            it.copy(
                podcastActionsInProgress = it.podcastActionsInProgress + podcastId,
                podcastActionErrors = it.podcastActionErrors - podcastId,
            )
        }
        actionScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val now = clock.millis()
                    syncStore.stagePodcastRemoval(
                        PodcastOutboxEntity(
                            operationId = UUID.randomUUID().toString(),
                            kind = PodcastMutationKind.REMOVE,
                            podcastId = podcastId,
                            sequence = 0, // SyncStore gives the real number
                            createdAtEpochMs = now,
                        ),
                    )
                }
            }
            _state.update { current ->
                current.copy(
                    podcastDetailsById = current.podcastDetailsById - podcastId,
                    podcastActionsInProgress = current.podcastActionsInProgress - podcastId,
                    podcastActionErrors = result.exceptionOrNull().toQueueLoadError()?.let {
                        current.podcastActionErrors + (podcastId to it)
                    } ?: (current.podcastActionErrors - podcastId),
                )
            }
            if (result.isSuccess) {
                SyncWorkScheduler.enqueueImmediate(getApplication())
                synchronizeAndRefresh(showSpinner = false, refreshRemote = false)
            }
        }
    }

    fun markPodcastPlayed(podcastId: Int) {
        if (podcastId <= 0 || podcastId in _state.value.podcastActionsInProgress) return
        val session = sessionStore.load() ?: return
        _state.update {
            it.copy(
                podcastActionsInProgress = it.podcastActionsInProgress + podcastId,
                podcastActionErrors = it.podcastActionErrors - podcastId,
            )
        }
        actionScope.launch {
            val result = runCatching {
                val episodes = withContext(Dispatchers.IO) {
                    podcastDetailsClient.fetchAllEpisodes(session, podcastId)
                }
                val now = clock.millis()
                val queuedIds = _state.value.entries.mapTo(mutableSetOf()) { it.episodeId }
                val queuedEpisodes = episodes.filter { it.episodeId in queuedIds }
                val progress = episodes.map { episode ->
                    val durationMs = episode.durationSeconds.toLong() * 1_000L
                    ProgressMutation(
                        episodeId = episode.episodeId,
                        positionMs = durationMs,
                        durationMs = durationMs,
                        cause = ProgressCause.COMPLETE,
                        recordedAtEpochMs = now,
                    )
                }
                val removals = queuedEpisodes.asSequence()
                    .map { episode ->
                        QueueMutation.Remove(
                            episodeId = episode.episodeId,
                            operationId = UUID.randomUUID().toString(),
                        )
                    }
                    .toList()
                withContext(Dispatchers.IO) {
                    syncStore.recordPodcastCompletion(podcastId, progress, removals, now)
                }
                episodes
            }
            _state.update { current ->
                val completedDetails = result.getOrNull()?.let { episodes ->
                    current.podcastDetailsById[podcastId]?.copy(
                        episodesPlayed = current.podcastDetailsById[podcastId]?.episodeCount,
                        recentEpisodes = episodes.map { episode ->
                            episode.copy(
                                listenedSeconds = episode.durationSeconds.toDouble(),
                                completed = true,
                            )
                        },
                    )
                }
                current.copy(
                    podcastDetailsById = if (completedDetails == null) {
                        current.podcastDetailsById
                    } else {
                        current.podcastDetailsById + (podcastId to completedDetails)
                    },
                    podcastActionsInProgress = current.podcastActionsInProgress - podcastId,
                    podcastActionErrors = result.exceptionOrNull().toQueueLoadError()?.let {
                        current.podcastActionErrors + (podcastId to it)
                    } ?: (current.podcastActionErrors - podcastId),
                )
            }
            if (result.isSuccess) {
                SyncWorkScheduler.enqueueImmediate(getApplication())
                synchronizeAndRefresh(showSpinner = false, refreshRemote = false)
            }
        }
    }

    fun requestAheadCacheClear() {
        playbackStorage.requestAheadCacheClear()
        refreshStorageStats()
    }

    private fun markDashboardReady() {
        if (dashboardCacheRead && dashboardContinueRead && localDownloadsRead && !_state.value.dashboardLocalReady) {
            _state.update { it.copy(dashboardLocalReady = true) }
        }
    }

    fun refreshStorageStats() {
        actionScope.launch {
            var swept = emptyList<Int>()
            val (snapshot, localDownloads) = withContext(Dispatchers.IO) {
                var downloads = downloadManager.completedEpisodes()
                var cached = offlinePodcastCache.episodesByPinePodsIds(downloads.map { it.episodeId }.filter { it > 0 })
                // Played automatic downloads leave the device a day later (user, 29.10.2026).
                val played = cached.filterValues { it.completed }.keys
                swept = downloadManager.sweepPlayedAutoDownloads(played)
                if (swept.isNotEmpty()) {
                    downloads = downloadManager.completedEpisodes()
                    cached = cached.filterKeys { id -> downloads.any { it.episodeId == id } }
                }
                playbackStorage.snapshot() to downloads.map { episode ->
                    cached[episode.episodeId]?.let { row ->
                        episode.copy(
                            publishedAt = row.publishedAt,
                            durationSeconds = row.durationSeconds.takeIf { it > 0 },
                            listenedSeconds = row.listenedSeconds,
                            completed = row.completed,
                        )
                    } ?: episode
                }
            }
            _state.update {
                it.copy(
                    aheadCacheBytes = snapshot.aheadCacheBytes,
                    offlineDownloadBytes = snapshot.offlineDownloadBytes,
                    aheadCacheClearPending = snapshot.aheadCacheClearPending,
                    localDownloads = localDownloads,
                )
            }
            localDownloadsRead = true
            markDashboardReady()
            if (swept.isNotEmpty()) refreshDownloadStates(_state.value.entries, swept)
        }
    }

    private fun refreshPodcastDownloadStates(podcastId: Int) {
        actionScope.launch {
            val episodeIds = withContext(Dispatchers.IO) {
                offlinePodcastCache.episodeIds(podcastId)
            }
            refreshDownloadStates(_state.value.entries, episodeIds)
        }
    }

    private fun refreshDownloadStates(
        entries: List<QueueListEntry>,
        additionalEpisodeIds: Collection<Int> = emptyList(),
    ) {
        downloadStatesRefreshJob?.cancel()
        downloadStatesRefreshJob = actionScope.launch {
            val ids = withContext(Dispatchers.Default) {
                buildSet {
                    addAll(entries.map(QueueListEntry::episodeId))
                    addAll(_state.value.downloadStates.keys)
                    addAll(additionalEpisodeIds)
                }
            }
            val progress = withContext(Dispatchers.IO) {
                ids.associateWith(downloadManager::progress)
            }
            // Merge, not replace: an id added while this read ran (followDownload) must stay followed.
            _state.update {
                it.copy(
                    downloadStates = it.downloadStates + progress.mapValues { item -> item.value.state },
                    downloadProgress = it.downloadProgress + progress.mapValues { item -> item.value.fraction },
                )
            }
        }
    }

    private fun enqueueQueueMutation(mutation: QueueMutation, onWritten: () -> Unit = {}) {
        actionScope.launch {
            val written = withContext(Dispatchers.IO) {
                syncStore.enqueueQueueMutation(mutation, clock.millis())
            }
            if (written) onWritten()
            SyncWorkScheduler.enqueueImmediate(getApplication())
            synchronizeAndRefresh(showSpinner = false, refreshRemote = false)
        }
    }

    /** The queue index right after the episode playing now, or the top when it is not in the queue. */
    private suspend fun afterCurrentIndex(): Int {
        val current = database.offlineCacheDao().getCurrentPlaybackContext()?.pinePodsEpisodeId ?: return 0
        return queueIndexAfter(_state.value.entries.map(QueueListEntry::episodeId), current)
    }

    private fun enqueueEpisodeIfMissing(
        entry: QueueListEntry,
        position: QueueInsertionPosition,
        onWritten: () -> Unit = {},
    ) {
        // Public-RSS-only episodes are playable/downloadable immediately, but a queue mutation
        // must never masquerade as a PinePods operation before the real server ID is known.
        actionScope.launch {
            val now = clock.millis()
            val destination = when (position) {
                QueueInsertionPosition.AFTER_CURRENT -> withContext(Dispatchers.IO) { afterCurrentIndex() }
                QueueInsertionPosition.FIRST -> 0
                QueueInsertionPosition.LAST -> null
            }
            val inserted = withContext(Dispatchers.IO) {
                if (entry.episodeId > 0) {
                    syncStore.cacheEpisodeAndEnqueueIfMissing(
                        episode = entry.toEpisodeCache(now),
                        mutation = QueueMutation.Add(
                            episodeId = entry.episodeId,
                            destinationIndex = destination,
                            operationId = UUID.randomUUID().toString(),
                        ),
                        createdAtEpochMs = now,
                    )
                } else {
                    val cacheKey = offlinePodcastCache.findRssOnlyEpisode(entry.episodeId)?.cacheKey
                        ?: return@withContext false
                    syncStore.stageDeferredQueue(
                        episodeCacheKey = cacheKey,
                        desiredQueued = true,
                        destinationIndex = destination,
                        createdAtEpochMs = now,
                    )
                }
            }
            if (!inserted) return@launch
            onWritten()
            if (entry.episodeId > 0) {
                SyncWorkScheduler.enqueueImmediate(getApplication())
                synchronizeAndRefresh(showSpinner = false, refreshRemote = false)
            }
        }
    }

    private suspend fun synchronizeAndRefresh(
        showSpinner: Boolean,
        refreshRemote: Boolean = true,
    ) = syncMutex.withLock {
        sessionStore.load() ?: return@withLock
        if (!refreshRemote) {
            // A local change: the process scheduler delivers it (docs/SYNC.md §9, I7).
            getApplication<Application>().appGraph.syncScheduler.requestSync()
            return@withLock
        }
        if (showSpinner) _state.update { it.copy(isRefreshing = true, error = null) }
        val graph = getApplication<Application>().appGraph
        val report = reporting("refresh", graph.syncErrors::record) { graph.syncEngine.syncNow() }
        _state.update { current ->
            current.copy(
                isRefreshing = false,
                error = syncLoadError(report),
                // A change waiting for its next attempt keeps its error.
                syncError = report?.let(::legacySyncCategory) ?: current.syncError.takeIf { report?.held == true },
            )
        }
        refreshStorageStats()
    }

    fun clearLocalState(onFinished: () -> Unit) {
        refreshJob?.cancel()
        // «Undo» would write the old account's episode into the next one's queue.
        notices.clear()
        podcastDetailsJobs.values.forEach { it.cancel() }
        podcastDetailsJobs.clear()
        podcastDetailsByIdJobs.values.forEach { it.cancel() }
        podcastDetailsByIdJobs.clear()
        downloadStatesRefreshJob?.cancel()
        podcastCatalogJob?.cancel()
        dashboardJob?.cancel()
        _state.update { it.copy(dashboardRefreshing = false, podcastsRefreshing = false) }
        SyncWorkScheduler.cancelAll(getApplication())
        getApplication<Application>().appGraph.serverDownloads.clear()
        actionScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val repository = getApplication<Application>().appGraph.syncRepository
                    repository.onDatabaseClearing()
                    database.clearAllTables()
                    repository.onDatabaseCleared()
                    // The feed cache belongs to the account being cleared.
                    feedCacheFile(getApplication()).delete()
                    downloadManager.clearAll()
                    // Cached episodes are keyed by the old server's ids.
                    ru.e1173.nookast.player.PlaybackStorage(getApplication()).clearForAccountReset()
                }
            } finally {
                // The next read falls back on what is shown, which must not be the old account's.
                _state.update { it.copy(dashboard = null, savedEpisodeOverrides = emptyMap()) }
                onFinished()
            }
        }
    }

    override fun onCleared() {
        // The app was closed: «Undo» of an old action would only surprise when it is opened again.
        notices.clear()
        podcastDetailsJobs.values.forEach { it.cancel() }
        podcastDetailsByIdJobs.values.forEach { it.cancel() }
        dashboardJob?.cancel()
        bestEffort { connectivityManager.unregisterNetworkCallback(networkCallback) }
    }
}

private data class PodcastDetailsSnapshot(
    val byPodcastId: Map<Int, PodcastDetails>,
    val byEpisodeId: Map<Int, PodcastDetails>,
)

/** Most recently focused first; old entries drop out so the observed set stays small. */
private fun MutableStateFlow<List<Int>>.focus(id: Int) {
    update { current -> (listOf(id) + (current - id)).take(MAX_FOCUSED_IDS) }
}

private const val MAX_FOCUSED_IDS = 6
private const val DASHBOARD_FRESH_MS = 5 * 60_000L
private const val PODCAST_DETAILS_DEBOUNCE_MS = 300L

/** How long [QueueViewModel.followDownload] waits for the player's enqueue: 20 × 250 ms. */
private const val FOLLOW_DOWNLOAD_TRIES = 20

/** What [QueueViewModel.followDownload] takes for the new download's answer. */
private val FOLLOWED_DOWNLOAD_STATES = setOf(EpisodeDownloadState.QUEUED, EpisodeDownloadState.DOWNLOADING, EpisodeDownloadState.DOWNLOADED)

private fun buildPodcastDetailsSnapshot(
    cachedPodcasts: List<ru.e1173.nookast.data.local.CachedPodcastDetails>,
    previous: Map<Int, PodcastDetails>,
): PodcastDetailsSnapshot {
    val byPodcastId = cachedPodcasts.mapNotNull { cached ->
        cached.toPodcastDetails()?.let { details ->
            val kept = previous[details.podcastId]?.takeIf { it == details } ?: details
            details.podcastId to kept
        }
    }.toMap()
    val byEpisodeId = buildMap {
        byPodcastId.values.forEach { details ->
            details.recentEpisodes.forEach { episode -> put(episode.episodeId, details) }
        }
    }
    return PodcastDetailsSnapshot(byPodcastId = byPodcastId, byEpisodeId = byEpisodeId)
}

private fun QueueListEntry.toEpisodeCache(refreshedAtEpochMs: Long): QueueEpisodeEntity =
    QueueEpisodeEntity(
        episodeId = episodeId,
        episodeTitle = episodeTitle.orEmpty(),
        podcastName = podcastName.orEmpty(),
        artworkUrl = artworkUrl.orEmpty(),
        mediaUrl = mediaUrl.orEmpty(),
        durationSeconds = durationSeconds?.coerceAtLeast(0) ?: 0,
        listenDurationSeconds = listenDurationSeconds?.coerceAtLeast(0.0),
        completed = completed == true,
        description = description.orEmpty(),
        publishedAt = publishedAt.orEmpty(),
        downloaded = downloaded == true,
        refreshedAtEpochMs = refreshedAtEpochMs,
    )

internal const val ACTIVE_QUEUE_SYNC_INTERVAL_MS = 13_000L
private const val PODCAST_METADATA_CONCURRENCY = 4
private const val ARTWORK_PREFETCH_CONCURRENCY = 3
private const val ARTWORK_PREFETCH_DEBOUNCE_MS = 2_000L

/** How often a catalog refresh may hand the screen a new list (BL-102). */
private const val CATALOG_BATCH_MS = 500L
private const val PROGRESS_TIMES_DEBOUNCE_MS = 1_000L

internal fun preferredPodcastArtwork(
    latestEpisodeArtwork: String?,
    catalogArtwork: String?,
    cachedArtwork: String?,
    isUsable: (String) -> Boolean = { true },
    resolveRssArtwork: () -> String?,
): String {
    val pinePodsCandidates = sequenceOf(
        latestEpisodeArtwork,
        catalogArtwork,
        cachedArtwork,
    ).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct().toList()
    pinePodsCandidates.firstOrNull(isUsable)?.let { return it }

    val rssArtwork = resolveRssArtwork()?.trim().orEmpty()
    if (rssArtwork.isNotEmpty() && isUsable(rssArtwork)) return rssArtwork

    // Keep the most promising URL even when the current network cannot validate it;
    // the disk-backed loader can retry it on a later launch instead of erasing metadata.
    return rssArtwork.ifEmpty { pinePodsCandidates.firstOrNull().orEmpty() }
}

internal fun DashboardSnapshot.withPodcastArtwork(
    podcasts: List<PodcastSubscriptionEntity>,
): DashboardSnapshot {
    if (podcasts.isEmpty()) return this
    val byId = podcasts.associateBy(PodcastSubscriptionEntity::podcastId)
    val byName = podcasts.associateBy { it.name.trim().lowercase() }
    fun artwork(podcastId: Int?, podcastName: String, current: String): String {
        val catalog = podcastId?.let(byId::get)
            ?: byName[podcastName.trim().lowercase()]
        return catalog?.artworkUrl?.takeIf(String::isNotBlank) ?: current
    }
    return copy(
        savedEpisodes = savedEpisodes.map { episode ->
            episode.copy(
                artworkUrl = artwork(
                    episode.podcastId,
                    episode.podcastName,
                    episode.artworkUrl,
                ),
            )
        },
    )
}

private data class QueueSnapshot(
    val entries: List<QueueListEntry>,
    val lastUpdatedEpochMs: Long?,
    val pendingProgressCount: Int,
    val pendingQueueCount: Int,
)

internal fun Throwable?.toQueueLoadError(): QueueLoadError? = when (this) {
    null -> null
    is QueueLoadException -> reason
    else -> QueueLoadError.INVALID_RESPONSE
}

/** No report means the pass threw: every network failure is inside a report, so this one is the app's. */
internal fun syncLoadError(report: ru.e1173.nookast.core.sync.SyncReport?): QueueLoadError? = when {
    report == null -> QueueLoadError.APP
    report.stoppedBy == SyncFailure.AUTH -> QueueLoadError.AUTHENTICATION
    else -> report.queueFailure?.toLoadError()
}

internal fun SyncFailure.toLoadError(): QueueLoadError = when (this) {
    SyncFailure.AUTH, SyncFailure.AUTH_SUSPECT -> QueueLoadError.AUTHENTICATION
    SyncFailure.TRANSIENT, SyncFailure.NETWORK_LOGIN -> QueueLoadError.NETWORK
    SyncFailure.PERMANENT -> QueueLoadError.SERVER
    SyncFailure.PROTOCOL -> QueueLoadError.INVALID_RESPONSE
    SyncFailure.INTERNAL -> QueueLoadError.APP
}

/** An error lasts until a pass ends differently. */
internal fun loadErrorAfterPass(current: QueueLoadError?, status: ru.e1173.nookast.core.sync.SyncStatus): QueueLoadError? = when {
    status.running -> current
    status.lastFailure == SyncFailure.INTERNAL -> QueueLoadError.APP
    status.queueFailure != null -> status.queueFailure.toLoadError()
    status.lastFailure == SyncFailure.AUTH -> QueueLoadError.AUTHENTICATION
    status.held -> null
    // The scheduler has not finished a pass yet, so it knows nothing about the last refresh.
    status.lastFailure == null && !status.succeeded -> current
    else -> null
}

/** The settings screen still shows the v7 categories; the engine's taxonomy maps onto them. */
private fun legacySyncCategory(report: ru.e1173.nookast.core.sync.SyncReport): SyncErrorCategory? {
    val failure = report.stoppedBy ?: report.troubles.values.firstOrNull() ?: return null
    return when (failure) {
        SyncFailure.AUTH, SyncFailure.AUTH_SUSPECT -> SyncErrorCategory.AUTHENTICATION
        SyncFailure.TRANSIENT, SyncFailure.NETWORK_LOGIN -> SyncErrorCategory.NETWORK
        SyncFailure.PERMANENT, SyncFailure.PROTOCOL -> SyncErrorCategory.SERVER
        // Never in a report: a pass that failed inside the app has none, see [syncLoadError].
        SyncFailure.INTERNAL -> null
    }
}

/** How a change of a podcast's RSS address ended. */
sealed interface FeedUrlChangeResult {
    data class Saved(val title: String, val episodeCount: Int) : FeedUrlChangeResult

    /** Saved, but the server cannot read the new feed (it may not reach that host). */
    data class ServerCannotRead(val kind: ServerFeedError) : FeedUrlChangeResult

    data object InvalidUrl : FeedUrlChangeResult

    /** The phone could not read the new address as a feed; nothing was changed. */
    data class DeviceCannotRead(val offline: Boolean) : FeedUrlChangeResult

    data object Offline : FeedUrlChangeResult

    /** The server refused, with its message (e.g. the feed is already another subscription). */
    data class Refused(val message: String) : FeedUrlChangeResult
}

/** Where «after current» puts a new episode: after [currentEpisodeId] in [queue], else at the top. */
internal fun queueIndexAfter(queue: List<Int>, currentEpisodeId: Int): Int =
    queue.indexOf(currentEpisodeId).let { if (it >= 0) it + 1 else 0 }
