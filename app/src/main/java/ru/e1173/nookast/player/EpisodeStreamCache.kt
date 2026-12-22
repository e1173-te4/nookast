package ru.e1173.nookast.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.core.errors.bestEffort
import ru.e1173.nookast.offline.EpisodeDownloadWorker

/**
 * The disk cache of streamed episodes. Every stream reads what is already cached and adds what it
 * fetches, keyed by episode and source ([StreamCacheKeys]), so switching away and back, a restart or
 * a seek never fetch the same bytes twice (user, 22.11.2026; Q-29 relaxes DEC-039 for this cache
 * only). The least recently played episodes leave first once [MAX_BYTES] is reached, and Android may
 * clear the cache directory when storage runs low.
 *
 * «Download started episodes» (user, 28.10.2026) also fills the rest of the file in the background
 * and, once complete, copies it into the downloads folder as an ordinary download and removes it here.
 */
@OptIn(UnstableApi::class)
internal class EpisodeStreamCache(
    private val context: Context,
    private val upstream: DataSource.Factory,
    private val scope: CoroutineScope,
) {
    // One cache per process (only one SimpleCache may hold the directory): the player and the quiet
    // prefetch of an opened episode (Q-32) share it. Opened on first use, on a loader or IO thread.
    private val cache: SimpleCache get() = shared(context)

    /**
     * Whether all of [key] is cached: such an episode plays without its host and starts on its own
     * source (Q-29). A partly cached one would still need the host at the resume point.
     */
    fun hasCached(key: String): Boolean = runCatching {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        length > 0 && cache.getCachedBytes(key, 0, length) == length
    }.getOrDefault(false)

    init {
        // A clear a stopped service never finished, with the cache already opened by the prefetch.
        if (PlaybackPreferences(context).aheadCacheClearRequested) clearIfOpen(context)
    }

    private val jobs = ConcurrentHashMap<Int, Job>()
    private val writers = ConcurrentHashMap<Int, CacheWriter>()

    /** Playback through the cache: cached bytes are read from disk, new ones are written to it. */
    val playbackFactory: DataSource.Factory by lazy { playbackFactory(cache, upstream) }

    /**
     * Fills the rest of [uri] for [episodeId] on an unmetered network, then exports it. A metered
     * network only caches what is played; the fill starts at the next pause or episode on Wi-Fi.
     */
    fun fill(episodeId: Int, uri: Uri, cacheKey: String?, title: String, podcast: String, artworkUrl: String) {
        if (episodeId <= 0 || jobs[episodeId]?.isActive == true) return
        val downloads = context.appGraph.downloads
        if (downloads.localUriIfReady(episodeId) != null) return
        if (isMetered()) return
        val destination = downloads.beginCacheFill(episodeId, uri, title, podcast, artworkUrl) ?: return
        jobs[episodeId] = scope.launch {
            try {
                val source = playbackFactory.createDataSource() as CacheDataSource
                val spec = DataSpec.Builder().setUri(uri).setKey(cacheKey).build()
                val writer = CacheWriter(source, spec, null) { length, cached, _ ->
                    if (length > 0) EpisodeDownloadWorker.progress[episodeId] = (cached.toFloat() / length).coerceIn(0f, 1f)
                }
                writers[episodeId] = writer
                writer.cache()
                val bytes = export(spec, destination)
                downloads.completeInApp(episodeId, destination, bytes)
                cache.removeResource(spec.key ?: uri.toString())
            } catch (error: Exception) {
                // Interrupted (network, pause of the job, removal): the cached part stays and the
                // next fill resumes from it; the half-written export is dropped.
                File(destination.path + ".part").delete()
                downloads.cancelCacheFill(episodeId)
            } finally {
                EpisodeDownloadWorker.progress.remove(episodeId)
                writers.remove(episodeId)
                jobs.remove(episodeId)
            }
        }
    }

    /**
     * The cache key (or URL) of the item the player holds; set by the service on every source change.
     * A quiet prefetch of the same key stops: the player reads it now (Q-32).
     */
    @Volatile
    var playingKey: String? = null
        set(value) {
            field = value
            EpisodePrefetcher.peek()?.cancel(value)
        }

    /**
     * «Clear streaming cache» while the player runs: everything but the episode playing goes. An
     * account reset ([keepPlaying] false) removes everything: episode ids belong to the old server.
     */
    fun clear(keepPlaying: Boolean = true) {
        // On its own thread, not the service scope: a sign-out may stop the service before it ran.
        clearShared(context, keep = playingKey.takeIf { keepPlaying })
    }

    fun cancel(episodeId: Int) {
        writers[episodeId]?.cancel()
        jobs[episodeId]?.cancel()
    }

    private fun export(spec: DataSpec, destination: File): Long {
        val part = File(destination.path + ".part")
        destination.parentFile?.mkdirs()
        val reader = CacheDataSource.Factory().setCache(cache).createDataSource()
        var total = 0L
        reader.open(spec)
        try {
            part.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = reader.read(buffer, 0, buffer.size)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    total += read
                }
            }
        } finally {
            reader.close()
        }
        if (destination.exists()) destination.delete()
        check(part.renameTo(destination)) { "cannot move export" }
        return total
    }

    private fun isMetered(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        return manager?.isActiveNetworkMetered ?: true
    }

    fun release() {
        jobs.values.forEach(Job::cancel)
        writers.values.forEach(CacheWriter::cancel)
        // The cache itself stays open for the process: the prefetch may still use it, and SimpleCache
        // stores its index on every committed span.
    }

    companion object {
        /** The player service's instance, so removing a download can stop its fill. */
        @Volatile
        var active: EpisodeStreamCache? = null

        const val DIRECTORY = "episode-stream-cache"

        @Volatile
        private var sharedCache: SimpleCache? = null

        /** The process's cache; the first call reads the index and blocks, so never on the main thread. */
        fun shared(context: Context): SimpleCache = sharedCache ?: synchronized(this) {
            sharedCache ?: run {
                val app = context.applicationContext
                val directory = File(app.cacheDir, DIRECTORY)
                val database = StandaloneDatabaseProvider(app)
                val preferences = PlaybackPreferences(app)
                if (preferences.aheadCacheClearRequested) {
                    // «Clear streaming cache» or an account reset while the cache was closed.
                    bestEffort { SimpleCache.delete(directory, database) }
                    preferences.aheadCacheClearRequested = false
                }
                SimpleCache(directory, LeastRecentlyUsedCacheEvictor(MAX_BYTES), database).also {
                    sharedCache = it
                    // A clear asked while the cache was being opened.
                    if (preferences.aheadCacheClearRequested) clearShared(app, keep = null)
                }
            }
        }

        /**
         * Clears the cache opened by the prefetch while the player is not running; false when it is
         * not open, and the clear waits for the next opening.
         */
        fun clearIfOpen(context: Context): Boolean = clearShared(context, keep = null)

        /** Removes every episode but [keep] from the open cache; false when it is not open. */
        private fun clearShared(context: Context, keep: String?): Boolean {
            val open = sharedCache ?: return false
            Thread {
                runCatching { open.keys.filter { it != keep }.forEach(open::removeResource) }
                    .onSuccess { PlaybackPreferences(context.applicationContext).aheadCacheClearRequested = false }
            }.start()
            return true
        }

        /** The budget DEC-042 approved for this cache: about five long episodes at 320 kbps. */
        private const val MAX_BYTES = 1024L * 1024L * 1024L

        /** One reading policy for the player and the tests: on a cache error the network is read. */
        fun playbackFactory(cache: Cache, upstream: DataSource.Factory): DataSource.Factory =
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}
