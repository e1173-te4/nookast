package ru.e1173.nookast.player

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Request
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.core.network.HttpClients
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.MediaSourceResolver
import ru.e1173.nookast.offline.EpisodeDownloadManager

/**
 * How the episode's host answered a one-byte request. [blocked]: the connection itself failed or the
 * host refused this region (403/451); [partial]: a 206 with the range asked; [contentLength] is -1
 * when unknown.
 */
internal data class ProbeAnswer(
    val ok: Boolean,
    val contentLength: Long,
    val blocked: Boolean = !ok,
    val partial: Boolean = ok,
)

/** What to check and warm: the URL the episode would start from and where in it. */
internal data class PrefetchTarget(
    val url: String,
    val key: String?,
    val durationMs: Long,
    val resumeMs: Long,
    /** PinePods can stand in for this host (a server episode with a host source). */
    val hasFallback: Boolean,
)

/**
 * Episode URLs whose host refused a check a moment ago (Q-32): that start goes to PinePods without
 * waiting for the host to time out. Per URL, not per host: the first hop is often a tracker shared
 * by thousands of podcasts. In memory only and for minutes, unlike [UnreachableHosts]: only a played
 * fallback marks a host for hours. A new network forgets every hint.
 */
internal class ProbeHints(
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val ttlMs: Long = TTL_MS,
) {
    private val until = ConcurrentHashMap<String, Long>()

    fun mark(url: String) {
        keyOf(url)?.let { until[it] = now() + ttlMs }
    }

    fun clear(url: String) {
        keyOf(url)?.let(until::remove)
    }

    fun isHinted(url: String): Boolean {
        val host = keyOf(url) ?: return false
        val end = until[host] ?: return false
        if (now() < end) return true
        until.remove(host, end)
        return false
    }

    fun clearAll() = until.clear()

    private fun keyOf(url: String): String? = url.trim().takeIf(String::isNotBlank)

    companion object {
        const val TTL_MS = 10L * 60 * 1_000
        val shared = ProbeHints()
    }
}

/** Whether a quiet prefetch may spend traffic now (Q-32, user 6.12.2026). Checks never need it. */
internal object PrefetchGate {
    fun allowed(metered: Boolean, dataSaver: Boolean, powerSave: Boolean, mobileAllowed: Boolean): Boolean =
        !powerSave && !dataSaver && (!metered || mobileAllowed)

    fun allowed(context: Context, mobileAllowed: Boolean): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val metered = connectivity.isActiveNetworkMetered
        val dataSaver = metered &&
            connectivity.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        val powerSave = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        return allowed(metered, dataSaver, powerSave, mobileAllowed)
    }
}

/**
 * The byte ranges to cache for a start at [resumeMs]: the beginning of the file (headers, ID3 tags
 * the extractor reads first) and about a minute at the resume point, placed by the share of the
 * duration. That is exact for constant bitrate and close for most podcast MP3s; a miss only costs
 * a normal network read. Pairs are start and length.
 */
internal fun prefetchRanges(contentLength: Long, durationMs: Long, resumeMs: Long): List<Pair<Long, Long>> {
    val window = PrefetchCore.WINDOW_BYTES
    val head = PrefetchCore.HEAD_BYTES
    if (contentLength in 1..(head + window)) return listOf(0L to contentLength)
    if (contentLength <= 0 || durationMs <= 0 || resumeMs <= 0) return listOf(0L to window)
    val offset = (contentLength.toDouble() * resumeMs.coerceAtMost(durationMs) / durationMs).toLong()
    val end = ((offset - PrefetchCore.BACK_MARGIN_BYTES).coerceAtLeast(0) + window).coerceAtMost(contentLength)
    val start = (end - window).coerceAtLeast(0)
    return if (start <= head) listOf(0L to end) else listOf(0L to head, start to end - start)
}

/** The full length from a `Content-Range: bytes 0-0/N` answer, else from `Content-Length`; -1 unknown. */
internal fun contentLengthOf(contentRange: String?, contentLength: String?): Long {
    if (contentRange != null) return contentRange.substringAfterLast('/', "").trim().toLongOrNull() ?: -1L
    return contentLength?.trim()?.toLongOrNull() ?: -1L
}

/**
 * Checks a host and caches where the episode will start (Q-32). The check is a one-byte request
 * through the media connection pool, so it also opens DNS, TCP and TLS for the Play that follows.
 * Bytes go only to host sources: PinePods' on-demand download fetches the whole file for each request
 * and ignores Range (BL-011), so it is never touched here.
 */
@OptIn(UnstableApi::class)
internal class PrefetchCore(
    private val cache: () -> Cache,
    private val upstream: DataSource.Factory,
    private val probe: (String) -> ProbeAnswer,
    private val networkValidated: () -> Boolean,
    private val prefetchAllowed: () -> Boolean,
    private val hints: ProbeHints,
    private val onReachable: (String) -> Unit,
) {
    private val writers = ConcurrentHashMap<String, CacheWriter>()

    /** Returns whether the host answered on a network Android checked; null when nothing was asked. */
    suspend fun warm(target: PrefetchTarget): Boolean? {
        val scheme = target.url.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https") return null
        // A server source: never probed nor fetched ahead.
        if (target.key != null && !StreamCacheKeys.isHostKey(target.key)) return null
        val answer = probe(target.url)
        currentCoroutineContext().ensureActive()
        // A captive portal answers everything: nothing is learnt or cached off an unchecked network.
        if (!networkValidated()) return null
        if (!answer.ok) {
            // Only a refused connection or a region block, as for the 6-hour mark (isHostBlocked); a
            // missing file, a server error or a slow redirect chain says nothing about the host.
            if (target.hasFallback && answer.blocked) hints.mark(target.url)
            return false
        }
        hints.clear(target.url)
        if (target.hasFallback) onReachable(target.url)
        // Only a real partial answer: bytes of an error page must never land under the episode's key.
        if (!answer.partial || !prefetchAllowed()) return true
        val cacheKey = target.key ?: target.url
        for ((position, length) in prefetchRanges(answer.contentLength, target.durationMs, target.resumeMs)) {
            currentCoroutineContext().ensureActive()
            val source = EpisodeStreamCache.playbackFactory(cache(), upstream).createDataSource() as CacheDataSource
            val spec = DataSpec.Builder().setUri(target.url).setKey(cacheKey).setPosition(position).setLength(length).build()
            val writer = CacheWriter(source, spec, null, null)
            // A cancelled job does not stop a blocking write: the writer it left is stopped here.
            writers.put(cacheKey, writer)?.cancel()
            try {
                writer.cache()
            } catch (_: IOException) {
                // A network hiccup or a cancel: what is cached stays, Play reads the rest.
                return true
            } finally {
                writers.remove(cacheKey, writer)
            }
        }
        return true
    }

    fun cancel(key: String) {
        writers.remove(key)?.cancel()
    }

    fun cancelAll() {
        writers.keys.toList().forEach(::cancel)
    }

    companion object {
        /** The start of the file: an ID3 header with chapters and artwork is often this large. */
        const val HEAD_BYTES = 256L * 1024

        /** About a minute at 128 kbps, as Pocket Casts prefetches its next episode (1 MB). */
        const val WINDOW_BYTES = 1024L * 1024

        /** The resume point is an estimate: start a little before it. */
        const val BACK_MARGIN_BYTES = 64L * 1024
    }
}

/**
 * Quiet preparation of an episode before Play (Q-32, user 6.12.2026): an opened episode card and the
 * next episode in the queue get their host checked and, when [PrefetchGate] allows, about a minute
 * cached at their start point. One job per episode; a new open of the same one replaces it.
 */
@OptIn(UnstableApi::class)
internal class EpisodePrefetcher private constructor(context: Context) {
    private val app = context.applicationContext

    // A quiet helper never takes the app down: any failure only means no warm start.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
    private val unreachableHosts = UnreachableHosts.of(app)
    private val preferences = PlaybackPreferences(app)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val core = PrefetchCore(
        cache = { EpisodeStreamCache.shared(app) },
        upstream = OkHttpDataSource.Factory(HttpClients.media),
        probe = ::probe,
        networkValidated = ::isNetworkValidated,
        prefetchAllowed = { PrefetchGate.allowed(app, preferences.prefetchOnMobile) },
        hints = ProbeHints.shared,
        onReachable = unreachableHosts::markReachable,
    )

    /** An episode card opened: learn what the server holds and check where Play would start. */
    fun warmEpisode(entry: QueueListEntry) {
        if (entry.episodeId <= 0) return
        scope.launch {
            val graph = app.appGraph
            val session = graph.session.load()
            // Play waits up to 3 s for this when it was never asked in this run (DEC-023).
            if (session != null) graph.serverDownloads.refreshForPlayback()
            val downloads = EpisodeDownloadManager(app)
            if (downloads.localUriIfReady(entry.episodeId) != null) return@launch
            val factory = PlaybackItemFactory(graph.database, downloads, graph.serverDownloads::isOnServer, unreachableHosts::isUnreachable)
            if (!factory.isPlayable(entry, session)) return@launch
            val item = runCatching { factory.mediaItem(entry, factory.resumePositionMs(entry), session) }.getOrNull() ?: return@launch
            warm(item, session?.serverUrl)
        }
    }

    /**
     * The service's next item in the queue: same checks, so a dead host is known before it is
     * reached. [onDone] gets whether the host answered on a checked network (null: not asked).
     */
    fun warmItem(item: MediaItem, serverUrl: String?, onDone: (Boolean?) -> Unit = {}) {
        scope.launch { onDone(warm(item, serverUrl)) }
    }

    private suspend fun warm(item: MediaItem, serverUrl: String?): Boolean? {
        val config = item.localConfiguration ?: return null
        val extras = item.mediaMetadata.extras
        val primary = extras?.getString(PlaybackViewModel.EXTRA_PRIMARY_MEDIA_URL)
        val fallback = extras?.getString(PlaybackViewModel.EXTRA_FALLBACK_MEDIA_URL)
        val episodeId = item.mediaId.toIntOrNull() ?: return null
        // Started on the server from memory: the host is checked anyway, so a host that answers on
        // this network gets its episodes back.
        val url = primary ?: config.uri.toString()
        // The user's own server is never probed: its on-demand download fetches the whole file.
        if (serverUrl != null && MediaSourceResolver.isPinePodsMediaRequest(serverUrl, url)) return null
        val key = if (url == config.uri.toString()) config.customCacheKey else StreamCacheKeys.forUrl(episodeId, url, serverUrl)
        val hasFallback = fallback != null && serverUrl != null
        val jobKey = key ?: url
        if (jobKey == EpisodeStreamCache.active?.playingKey) return null
        val target = PrefetchTarget(
            url = url,
            key = key,
            durationMs = extras?.getLong(PlaybackViewModel.EXTRA_DURATION_MS) ?: 0L,
            resumeMs = extras?.getLong(PlaybackViewModel.EXTRA_RESUME_POSITION_MS) ?: 0L,
            hasFallback = hasFallback,
        )
        val job = currentCoroutineContext()[Job] ?: return null
        jobs.put(jobKey, job)?.takeIf { it !== job }?.cancel()
        return try {
            core.warm(target)
        } finally {
            jobs.remove(jobKey, job)
        }
    }

    /**
     * The player took [key]: whatever is still being prepared stops, so a start on a weak network
     * has the line to itself (the next episode is warmed again 15 s later).
     */
    fun cancel(key: String?) {
        key ?: return
        jobs.values.toList().forEach(Job::cancel)
        jobs.clear()
        core.cancelAll()
    }

    private fun probe(url: String): ProbeAnswer = try {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        // The probe client shares the media client's connection pool: the connection it opens is
        // the one Play reuses.
        HttpClients.probe(followRedirects = true).newCall(request).execute().use { response ->
            val ok = StreamReachabilityClient.isReachableResponseCode(response.code)
            ProbeAnswer(
                ok = ok,
                contentLength = contentLengthOf(response.header("Content-Range"), response.header("Content-Length")),
                blocked = response.code == 403 || response.code == 451,
                partial = response.code == 206 && response.header("Content-Range") != null,
            )
        }
    } catch (error: IOException) {
        // Only a failed connection counts; OkHttp's whole-call timeout (a slow chain) does not.
        ProbeAnswer(ok = false, contentLength = -1, blocked = isConnectionFailure(error))
    } catch (_: IllegalArgumentException) {
        ProbeAnswer(ok = false, contentLength = -1, blocked = false)
    }

    private fun isNetworkValidated(): Boolean {
        val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    companion object {
        // Holds only the application context (see the constructor), which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: EpisodePrefetcher? = null

        fun of(context: Context): EpisodePrefetcher = instance ?: synchronized(this) {
            instance ?: EpisodePrefetcher(context).also { instance = it }
        }

        /** The instance if one was made: the cache asks without creating one. */
        fun peek(): EpisodePrefetcher? = instance
    }
}
