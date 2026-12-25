package ru.e1173.nookast.ui

import android.app.Application
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.app.storageErrorHandler
import ru.e1173.nookast.app.survivingStorageErrors
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.sync.AccountIdentity
import ru.e1173.nookast.data.local.CachedPodcastDetails
import ru.e1173.nookast.data.local.OwnProgress
import ru.e1173.nookast.data.local.PodcastEpisodeCacheEntity
import ru.e1173.nookast.data.local.PodcastSubscriptionEntity
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.local.toPodcastDetails
import ru.e1173.nookast.data.remote.PodcastEpisodeProgress
import ru.e1173.nookast.data.stats.HomeStats
import ru.e1173.nookast.data.stats.HomeStatsClient
import ru.e1173.nookast.data.stats.HomeStatsStore
import ru.e1173.nookast.data.stats.StoredHomeStats
import ru.e1173.nookast.data.stats.programme
import ru.e1173.nookast.data.stats.trials

/** What today's row of «Programme» can start: the podcast's next episode, or one to try on a free day. */
internal data class TodayOffer(
    val podcast: PodcastSubscriptionEntity,
    val entry: QueueListEntry,
    /** Something of the podcast has been played here since the statistics were folded. */
    val started: Boolean = false,
)

internal data class HomeStatsUiState(
    /** The cache has been read, so the sections come at their final size or not at all. */
    val ready: Boolean = false,
    val today: LocalDate = LocalDate.now(),
    val stats: HomeStats? = null,
    val offer: TodayOffer? = null,
    /** The first pass over the history is on its way. */
    val loading: Boolean = false,
)

/** Home's statistics (BL-119). They come from the cache; the server is asked behind them, once a day. */
class HomeStatsViewModel(application: Application) : AndroidViewModel(application) {
    private val backgroundScope = viewModelScope + application.storageErrorHandler("home statistics")
    private val sessionStore = application.appGraph.session
    private val database = application.appGraph.database
    private val store = HomeStatsStore(database.dashboardDao())
    private val client = HomeStatsClient()
    private val today = MutableStateFlow(LocalDate.now())
    private var pass: Job? = null
    private var passAccount: String? = null
    private var failedAt: Long? = null
    private val passing = MutableStateFlow(false)

    private val _state = MutableStateFlow(HomeStatsUiState())
    internal val state: StateFlow<HomeStatsUiState> = _state.asStateFlow()

    init {
        backgroundScope.launch {
            observeState().survivingStorageErrors(application, "home statistics").collect { _state.value = it }
        }
        // Home waits for the first answer; a database that does not give one must not hide Home.
        backgroundScope.launch {
            delay(READY_LIMIT_MS)
            _state.update { it.copy(ready = true) }
        }
    }

    fun setToday(date: LocalDate) {
        today.value = date
    }

    /**
     * Asks the server when the kept statistics are a day old. [homeRefreshedAt] is when Home itself last got an
     * answer: an old one is only the cache, and Home is about to ask first.
     */
    fun refresh(homeRefreshedAt: Long) {
        if (System.currentTimeMillis() - homeRefreshedAt > HOME_FRESH_MS) return
        backgroundScope.launch {
            val session = withContext(Dispatchers.IO) { sessionStore.load() } ?: return@launch
            val account = AccountIdentity.of(session).fingerprint
            if (passAccount == account) {
                if (pass?.isActive == true || failedAt?.let { SystemClock.elapsedRealtime() - it < RETRY_AFTER_MS } == true) return@launch
            } else {
                // Another account waits neither for the pass nor for the failure of the one before.
                pass?.cancel()
                failedAt = null
            }
            passAccount = account
            pass = backgroundScope.launch { pass(session, account) }
        }
    }

    private suspend fun pass(session: AuthSession, account: String) {
        val kept = withContext(Dispatchers.Default) { store.observe().first() }?.takeIf { it.account == account }
        passing.value = kept == null
        if (kept != null && System.currentTimeMillis() - kept.refreshedAtEpochMs in 0 until KEEP_MS) return
        try {
            val fresh = withContext(Dispatchers.IO) { client.fetch(session, LocalDateTime.now(), ZoneId.systemDefault()) }
            failedAt = null
            if (currentAccount() == account) {
                withContext(Dispatchers.Default) { store.save(StoredHomeStats(account, fresh, System.currentTimeMillis())) }
                // The place is kept until the saved statistics come through the database: they end the waiting.
            } else {
                passing.value = false
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // A cancelled pass belongs to the account before and must not speak for the new one.
            currentCoroutineContext().ensureActive()
            passing.value = false
            if (error is SQLiteException) throw error
            // The kept statistics stay, and Home itself tells about the connection.
            failedAt = SystemClock.elapsedRealtime()
        }
    }

    private suspend fun currentAccount(): String? =
        withContext(Dispatchers.IO) { sessionStore.load()?.let { AccountIdentity.of(it).fingerprint } }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeState(): Flow<HomeStatsUiState> = combine(
        store.observe().map { stored -> stored?.takeIf { it.account == currentAccount() }?.stats },
        today,
        database.podcastDao().observeSubscriptions(),
        getApplication<Application>().appGraph.syncRepository.observeHiddenEpisodes().map { it.ids }.distinctUntilChanged(),
    ) { stats, date, podcasts, hidden -> Input(stats, date, podcasts, hidden) }
        .distinctUntilChanged()
        .flatMapLatest { input ->
            observeOffer(input).map { HomeStatsUiState(ready = true, today = input.today, stats = input.stats, offer = it) }
        }
        .distinctUntilChanged()
        .combine(passing) { state, passing -> state.copy(loading = passing && state.stats == null) }
        // Here and not where the pass ends: the place is kept until the statistics are in the state, and only until then.
        .onEach { if (it.stats != null) passing.value = false }
        .flowOn(Dispatchers.Default)

    private data class Input(val stats: HomeStats?, val today: LocalDate, val podcasts: List<PodcastSubscriptionEntity>, val hidden: Set<Int>)

    /** One podcast is watched, never the whole cache: every write to it would read the table again (N-05). */
    private suspend fun observeOffer(input: Input): Flow<TodayOffer?> {
        val day = input.stats?.programme()?.firstOrNull { it.day == input.today.dayOfWeek } ?: return flowOf(null)
        val main = day.main
        val podcast = if (main != null) {
            input.podcasts.named(main.name)
        } else {
            val library = input.podcasts.associateBy { it.podcastId }
            input.stats.trials(input.today).asSequence().mapNotNull { library[it.podcastId] }.take(TRIALS).toList()
                .firstOrNull { podcast -> offer(podcast, database.offlineCacheDao().observeEpisodes(podcast.podcastId).first(), emptyMap(), null, input.hidden) != null }
        } ?: return flowOf(null)
        val dao = database.offlineCacheDao()
        val own = dao.observeOwnProgress(podcast.podcastId).map { rows -> rows.associateBy { it.episodeId } }.distinctUntilChanged()
        return combine(dao.observeEpisodes(podcast.podcastId), own) { episodes, progress -> offer(podcast, episodes, progress, main?.lastEpisodeId, input.hidden) }
    }

    private fun offer(
        podcast: PodcastSubscriptionEntity,
        episodes: List<PodcastEpisodeCacheEntity>,
        own: Map<Int, OwnProgress>,
        lastEpisodeId: Int?,
        hidden: Set<Int>,
    ): TodayOffer? = nextEpisode(
        CachedPodcastDetails(podcast, episodes, details = null).toPodcastDetails()?.recentEpisodes.orEmpty().withOwn(own),
        lastEpisodeId,
        hidden,
    )?.let { TodayOffer(podcast, it.toQueueEntry(0, podcast.name, podcast.artworkUrl), started = own.values.any { it.started }) }

    private companion object {
        const val KEEP_MS = 24L * 60 * 60 * 1000
        const val HOME_FRESH_MS = 60L * 60 * 1000
        const val RETRY_AFTER_MS = 15L * 60 * 1000
        const val READY_LIMIT_MS = 1_000L
        const val TRIALS = 8
    }
}

/** The library's podcast of this name; the history knows podcasts by name alone. */
internal fun List<PodcastSubscriptionEntity>.named(name: String): PodcastSubscriptionEntity? =
    firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) }

/**
 * What was heard here after the podcast was last read decides alone, sent or not: also an episode taken up again. An
 * older row may miss what was finished elsewhere, so finished on either side is finished.
 */
internal fun List<PodcastEpisodeProgress>.withOwn(own: Map<Int, OwnProgress>) = map { episode ->
    val mine = own[episode.episodeId] ?: return@map episode
    episode.copy(completed = mine.completed || (!mine.newer && episode.completed))
}

/**
 * What to play next of [episodes], newest first: the last one listened to while it is unfinished, then
 * the ones released after it, else the newest not played.
 */
internal fun nextEpisode(episodes: List<PodcastEpisodeProgress>, lastEpisodeId: Int?, hidden: Set<Int>): PodcastEpisodeProgress? {
    fun PodcastEpisodeProgress.fits() = !completed && episodeId !in hidden && mediaUrl.isNotBlank()
    val last = episodes.indexOfFirst { it.episodeId == lastEpisodeId }
    return (last downTo 0).firstOrNull { episodes[it].fits() }?.let(episodes::get) ?: episodes.firstOrNull { it.fits() }
}
