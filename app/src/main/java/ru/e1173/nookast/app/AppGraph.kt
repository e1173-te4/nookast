package ru.e1173.nookast.app

import android.content.Context
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.Flow
import ru.e1173.nookast.NookastApplication
import ru.e1173.nookast.core.errors.StorageErrors
import ru.e1173.nookast.core.errors.survivingStorageErrors
import ru.e1173.nookast.core.session.SessionRepository
import ru.e1173.nookast.core.session.SessionStore
import ru.e1173.nookast.core.sync.PinePodsSyncApi
import ru.e1173.nookast.core.sync.PlaybackSessions
import ru.e1173.nookast.core.sync.SyncEngine
import ru.e1173.nookast.core.sync.SyncRepositories
import ru.e1173.nookast.core.sync.SyncRepository
import ru.e1173.nookast.core.sync.SyncScheduler
import ru.e1173.nookast.data.LibraryRefresher
import ru.e1173.nookast.data.local.SyncDatabase
import ru.e1173.nookast.diagnostics.ControlJournal
import ru.e1173.nookast.offline.ServerDownloads
import ru.e1173.nookast.player.ArtworkBitmapRepository
import ru.e1173.nookast.player.LegacyMetadataBroadcast

/**
 * Manual dependency graph (ADR-0003): one instance of each process-wide service, created lazily.
 * ViewModels, the playback service and workers obtain dependencies here instead of constructing
 * their own clients, stores and databases.
 */
class AppGraph(context: Context) {
    private val appContext = context.applicationContext

    val database: SyncDatabase by lazy { SyncDatabase.open(appContext) }

    val session: SessionRepository by lazy { SessionRepository(SessionStore(appContext)) }

    val controlJournal: ControlJournal by lazy { ControlJournal(appContext) }

    val signalJournal: ControlJournal by lazy { ControlJournal(appContext, "signals") }

    val legacyMetadataBroadcast: LegacyMetadataBroadcast by lazy {
        LegacyMetadataBroadcast(appContext, controlJournal)
    }

    /** Synchronization redesign (docs/SYNC.md): one repository, engine and scheduler per process. */
    val syncRepository: SyncRepository by lazy { SyncRepositories.of(database) }

    /** Synchronization errors nothing else shows: to the control journal and the device report. */
    val syncErrors: ru.e1173.nookast.core.sync.SyncErrorLog by lazy {
        ru.e1173.nookast.core.sync.SyncErrorLog { controlJournal.record(ControlJournal.Category.SYNC, it) }
    }

    /** Storage errors of the player and the screens: recorded beside the synchronization errors (BL-055). */
    val storageErrors: StorageErrors by lazy {
        StorageErrors(
            record = { place, error -> syncErrors.record(place, error) },
            notifyLostAction = {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(appContext, ru.e1173.nookast.R.string.storage_error_action_lost, android.widget.Toast.LENGTH_LONG).show()
                }
            },
        )
    }

    /** The one download manager: its lock protects the record only when everyone shares it (P-09). */
    val downloads: ru.e1173.nookast.offline.EpisodeDownloadManager by lazy {
        ru.e1173.nookast.offline.EpisodeDownloadManager(
            appContext,
            session = { session.load() },
            isOnServer = { serverDownloads.isOnServer(it) },
            cleanupState = { downloadCleanupState },
            jobs = ru.e1173.nookast.offline.WorkManagerDownloadJobs(appContext),
            onError = { place, error -> syncErrors.record(place, error) },
        )
    }

    val syncEngine: SyncEngine by lazy {
        SyncEngine(
            repository = syncRepository,
            api = PinePodsSyncApi(networkValidated = { syncScheduler.networkValidated() }),
            session = { session.load() },
            activeSession = PlaybackSessions::currentFor,
            soundRun = { PlaybackSessions.soundRun },
            onEpisodeIdsMerged = { aliases ->
                aliases.forEach { (old, new) ->
                    downloads.remapEpisodeId(old, new)
                    serverDownloads.remapEpisodeId(old, new)
                    downloadCleanupState.remapEpisodeId(old, new)
                }
            },
            deviceDownloadIds = {
                downloads.completedEpisodes().map { it.episodeId }
            },
            marks = PreferenceSyncMarks(appContext),
            onError = { place, error -> syncErrors.record(place, error) },
        )
    }

    /** The one library refresh for the podcast screen and the background worker (N-04). */
    val libraryRefresher: LibraryRefresher by lazy {
        LibraryRefresher(database, ArtworkBitmapRepository.get(appContext), quarantined = { syncRepository.quarantined }, options = serverOptions)
    }

    /** What the server decides for the app: whether it searches podcasts, which number the tiles show (DEC-095). */
    val serverOptions: ru.e1173.nookast.data.ServerOptions by lazy { ru.e1173.nookast.data.ServerOptions(appContext) }

    /** Episodes stored on the PinePods server and the cleanup of temporary ones (DEC-023). */
    val serverDownloads: ServerDownloads by lazy {
        ServerDownloads(
            appContext,
            session = { session.load() },
            progressCounter = { episodeId -> database.syncV8Dao().progress(episodeId)?.intentCounter ?: 0L },
        )
    }

    internal val downloadCleanupState: ru.e1173.nookast.offline.CleanupPreferences by lazy {
        ru.e1173.nookast.offline.CleanupPreferences(appContext)
    }

    /**
     * On-device download cleanup (DEC-064). Played state comes from the server when it answers,
     * else from Room; it only ever deletes files on the phone.
     */
    internal val downloadCleanup: ru.e1173.nookast.offline.DownloadCleanupRunner by lazy {
        val preferences = ru.e1173.nookast.player.PlaybackPreferences(appContext)
        val api = PinePodsSyncApi(networkValidated = { syncScheduler.networkValidated() })
        ru.e1173.nookast.offline.DownloadCleanupRunner(
            downloads = {
                val local = downloads.completedEpisodes()
                val cached = database.offlineCacheDao().episodesByPinePodsIds(local.map { it.episodeId }.filter { it > 0 })
                    .mapNotNull { row -> row.pinePodsEpisodeId?.let { it to row.podcastId } }.toMap()
                local.map { download ->
                    // The download record first, then the episode cache; the server fills the rest.
                    val podcastId = downloads.podcastIdOf(download.episodeId) ?: cached[download.episodeId]?.takeIf { it > 0 }
                    ru.e1173.nookast.offline.CleanupCandidate(download.episodeId, podcastId, download.completedAtEpochMs)
                }
            },
            deleteLocal = { episodeId -> downloads.remove(episodeId) },
            rememberPodcastId = { episodeId, podcastId ->
                downloads.rememberPodcastId(episodeId, podcastId)
            },
            defaults = {
                ru.e1173.nookast.offline.CleanupRules(preferences.deletePlayedDownloads, preferences.deleteDownloadsAfterDays)
            },
            overrides = {
                preferences.cleanupOverrides().mapValues { (_, value) -> ru.e1173.nookast.offline.CleanupOverride(value.first, value.second) }
            },
            state = downloadCleanupState,
            serverPlayed = ru.e1173.nookast.offline.ServerPlayed { episodeId ->
                session.load()?.let { current ->
                    api.episode(current, episodeId)?.let { ru.e1173.nookast.offline.ServerAnswer(it.completed, it.podcastId) }
                }
            },
            localPlayed = { episodeId ->
                // A dirty row holds an unsent intent: newer than the server, it decides alone.
                val progress = database.syncV8Dao().progress(episodeId)
                when {
                    progress != null -> ru.e1173.nookast.offline.LocalPlayed(progress.completed, pending = progress.dirty)
                    else -> ru.e1173.nookast.offline.LocalPlayed(
                        database.offlineCacheDao().episodesByPinePodsIds(listOf(episodeId)).firstOrNull()?.completed ?: false,
                        pending = false,
                    )
                }
            },
            openEpisodeIds = {
                val open = ru.e1173.nookast.player.PlaybackActivity.openEpisodeId
                    // Before the player restores it on a cold start, the saved episode still counts as open.
                    ?: database.offlineCacheDao().getCurrentPlaybackContext()?.pinePodsEpisodeId
                val queue = syncRepository.localQueue()
                // The episode that plays next is about to be opened too.
                val next = queue.getOrNull((open?.let(queue::indexOf) ?: -1) + 1)
                setOfNotNull(open, next)
            },
        )
    }

    /** Each podcast's skipped intro and ending (DEC-083): the player reads the store, the sync carries it. */
    val podcastSkips: ru.e1173.nookast.player.PodcastSkipStore by lazy { ru.e1173.nookast.player.PodcastSkipStore(appContext) }

    val podcastSkipSync: ru.e1173.nookast.player.PodcastSkipSync by lazy {
        ru.e1173.nookast.player.PodcastSkipSync(podcastSkips, PinePodsSyncApi(networkValidated = { syncScheduler.networkValidated() }))
    }

    /** The skips of a podcast of the signed-in account; reads the session, so call it off the main thread at first. */
    fun podcastSkipOf(podcastId: Int): ru.e1173.nookast.player.PodcastSkip =
        session.load()?.let { podcastSkips.get(ru.e1173.nookast.core.sync.AccountIdentity.of(it).fingerprint, podcastId) }
            ?: ru.e1173.nookast.player.PodcastSkip()

    /** Where «Add to Up Next» puts an episode: PinePods 0.9.3 keeps it, the app adds by its copy (BL-006). */
    val queueAddPosition: ru.e1173.nookast.player.QueueAddPositionStore by lazy { ru.e1173.nookast.player.QueueAddPositionStore(appContext) }

    val queueAddPositionSync: ru.e1173.nookast.player.QueueAddPositionSync by lazy {
        ru.e1173.nookast.player.QueueAddPositionSync(queueAddPosition, PinePodsSyncApi(networkValidated = { syncScheduler.networkValidated() }))
    }

    /** The settings that go past the outbox, after a pass of the engine. Blocks on the network. */
    suspend fun syncServerSettings(session: ru.e1173.nookast.auth.AuthSession) {
        podcastSkipSync.deliver(session)
        queueAddPositionSync.sync(session, syncRepository.serverVersion())
    }

    /** Whether one of these settings still waits for the server. */
    fun serverSettingsPending(session: ru.e1173.nookast.auth.AuthSession): Boolean =
        podcastSkipSync.hasPending(session) || queueAddPositionSync.hasPending(session)

    /** «Undo» for the last thing done in any list. */
    val undoNotices = ru.e1173.nookast.ui.UndoNotices()

    val syncScheduler: SyncScheduler by lazy {
        SyncScheduler(
            appContext,
            syncEngine,
            syncRepository,
            otherPending = { session.load()?.let(::serverSettingsPending) == true },
            onError = { place, error -> syncErrors.record(place, error) },
        ) {
            session.load()?.let { syncServerSettings(it) }
            serverDownloads.refreshIfStale()
            serverDownloads.cleanupPlayed { episodeId, markCounter ->
                val progress = database.syncV8Dao().progress(episodeId)
                progress != null && progress.completed && progress.intentCounter > markCounter
            }
        }
    }

    companion object {
        @Volatile
        private var fallback: AppGraph? = null

        /**
         * Graph for contexts whose application is not [NookastApplication] (plain Robolectric
         * applications in unit tests). Production always uses the application-owned graph.
         */
        internal fun fallback(context: Context): AppGraph = fallback ?: synchronized(this) {
            fallback ?: AppGraph(context).also { fallback = it }
        }
    }
}

val Context.appGraph: AppGraph
    get() = (applicationContext as? NookastApplication)?.graph ?: AppGraph.fallback(this)

/**
 * Background work of [place]. The graph is looked up only when an error comes, so a service may use
 * this in a field, before it has a context.
 */
fun Context.storageErrorHandler(place: String): CoroutineExceptionHandler =
    CoroutineExceptionHandler { context, error -> appGraph.storageErrors.handler(place).handleException(context, error) }

/** The same for what the user asked for on a screen: they hear that it may be lost. */
fun Context.actionErrorHandler(place: String): CoroutineExceptionHandler =
    CoroutineExceptionHandler { context, error -> appGraph.storageErrors.actionHandler(place).handleException(context, error) }

/** [survivingStorageErrors] with the error log of the app. */
fun <T> Flow<T>.survivingStorageErrors(context: Context, place: String): Flow<T> =
    survivingStorageErrors(context.appGraph.syncErrors::record, place)
