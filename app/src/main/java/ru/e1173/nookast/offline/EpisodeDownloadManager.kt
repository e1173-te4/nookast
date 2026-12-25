package ru.e1173.nookast.offline

import androidx.core.net.toUri
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.local.QueueListEntry
import ru.e1173.nookast.data.remote.MediaSourceCandidates
import ru.e1173.nookast.data.remote.MediaSourceResolver
import ru.e1173.nookast.player.PlaybackViewModel
import ru.e1173.nookast.player.artworkSourceUrl

enum class EpisodeDownloadState {
    NOT_DOWNLOADED,
    QUEUED,
    DOWNLOADING,
    DOWNLOADED,
    FAILED,
}

data class EpisodeDownloadProgress(
    val state: EpisodeDownloadState,
    val fraction: Float?,
)

/** What «Delete all downloads» would take away. */
data class RemovableDownloads(
    val count: Int,
    val bytes: Long,
    /** The open episode has a download too, and it stays. */
    val keepsOpen: Boolean = false,
)

data class LocalDownloadedEpisode(
    val episodeId: Int,
    val title: String,
    val podcastName: String,
    val artworkUrl: String,
    val fileBytes: Long,
    val completedAtEpochMs: Long,
    // From the episode cache, so the Dashboard row reads like the others (user, 29.10.2026).
    val publishedAt: String = "",
    val durationSeconds: Int? = null,
    val listenedSeconds: Double? = null,
    val completed: Boolean = false,
)

/**
 * The record of every download on the device. One instance per process ([ru.e1173.nookast.app.AppGraph.downloads]):
 * every change of the record happens under its lock (P-04, P-09), and a job may only write the
 * result of the record it was started for ([isCurrentJob]).
 */
class EpisodeDownloadManager internal constructor(
    context: Context,
    private val session: () -> AuthSession?,
    private val isOnServer: (episodeId: Int) -> Boolean,
    private val cleanupState: () -> CleanupPreferences,
    private val jobs: DownloadJobs,
    private val onError: (place: String, error: Throwable) -> Unit,
) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** Cache fills of this process. A record without its fill is left over from a killed process. */
    private val fills: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    /** [allowMetered] false: automatic downloads wait for an unmetered network (P-04). */
    fun enqueue(entry: QueueListEntry, allowMetered: Boolean = true, podcastId: Int? = null): EpisodeDownloadState {
        // The podcast decides which cleanup rules apply (DEC-064); the record keeps it from the start.
        if (podcastId != null && entry.episodeId != 0) rememberPodcastId(entry.episodeId, podcastId)
        val session = this.session()
        val sources = downloadSources(
            session = session,
            episodeId = entry.episodeId,
            rssMediaUrl = entry.mediaUrl,
            onServer = isOnServer(entry.episodeId),
        )
        return enqueue(
            episodeId = entry.episodeId,
            sources = sources,
            title = entry.episodeTitle.orEmpty(),
            podcastName = entry.podcastName.orEmpty(),
            artworkUrl = entry.artworkUrl.orEmpty(),
            allowMetered = allowMetered,
        )
    }

    /** The podcast a download belongs to, as the download record knows it. */
    fun podcastIdOf(episodeId: Int): Int? =
        preferences.getInt(podcastIdKey(episodeId), 0).takeIf { it > 0 }

    @Synchronized
    fun rememberPodcastId(episodeId: Int, podcastId: Int) {
        if (podcastId > 0) preferences.edit { putInt(podcastIdKey(episodeId), podcastId) }
    }

    fun enqueue(item: MediaItem, allowMetered: Boolean = true): EpisodeDownloadState {
        val episodeId = item.mediaId.toIntOrNull() ?: return EpisodeDownloadState.FAILED
        val extras = item.mediaMetadata.extras
        val primary = extras?.getString(PlaybackViewModel.EXTRA_PRIMARY_MEDIA_URL)
            ?: item.localConfiguration?.uri?.toString()
        val fallback = extras?.getString(PlaybackViewModel.EXTRA_FALLBACK_MEDIA_URL)
        val pinePods = extras?.getString(PlaybackViewModel.EXTRA_PINEPODS_MEDIA_URL)
        val serverUrl = session()?.serverUrl
        // The server copy's stream takes its key only in the query, which the player adds at
        // request time; the system DownloadManager would store and log it, so a download started
        // from Now Playing for such an episode goes to the RSS origin instead (user, 27.10.2026:
        // «Скачать» did nothing — the keyless request failed silently).
        val streamPrimary = serverUrl != null && primary != null &&
            MediaSourceResolver.isPinePodsStreamRequest(serverUrl, primary)
        // The stored copy is now fetched inside the app (X-01), so it stays first: it is the fastest
        // source. The RSS origin is the fallback, and PinePods' on-demand download after it.
        val sources = if (streamPrimary) {
            MediaSourceCandidates(primaryUrl = primary, fallbackUrl = fallback ?: pinePods, pinePodsUrl = pinePods)
        } else {
            MediaSourceCandidates(primaryUrl = primary, fallbackUrl = fallback, pinePodsUrl = pinePods)
        }
        return enqueue(
            episodeId = episodeId,
            sources = sources,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            podcastName = item.mediaMetadata.artist?.toString().orEmpty(),
            artworkUrl = item.artworkSourceUrl(),
            allowMetered = allowMetered,
        )
    }

    @Synchronized
    fun completedEpisodes(): List<LocalDownloadedEpisode> = preferences.all.keys
        .asSequence()
        .filter { it.startsWith(COMPLETED_PREFIX) }
        .mapNotNull { it.removePrefix(COMPLETED_PREFIX).toIntOrNull() }
        .distinct()
        .mapNotNull { episodeId ->
            val uri = localUriIfReady(episodeId) ?: return@mapNotNull null
            val path = uri.path ?: return@mapNotNull null
            val file = File(path).takeIf(File::isFile) ?: return@mapNotNull null
            LocalDownloadedEpisode(
                episodeId = episodeId,
                title = preferences.getString(titleKey(episodeId), null).orEmpty(),
                podcastName = preferences.getString(podcastKey(episodeId), null).orEmpty(),
                artworkUrl = preferences.getString(artworkKey(episodeId), null).orEmpty(),
                fileBytes = file.length().coerceAtLeast(0),
                completedAtEpochMs = preferences.getLong(completedAtKey(episodeId), 0),
            )
        }
        .sortedWith(
            compareByDescending<LocalDownloadedEpisode> { it.completedAtEpochMs }
                .thenByDescending { it.episodeId },
        )
        .toList()

    fun state(episodeId: Int): EpisodeDownloadState {
        return progress(episodeId).state
    }

    fun progress(episodeId: Int): EpisodeDownloadProgress {
        localUriIfReady(episodeId)?.let {
            return EpisodeDownloadProgress(EpisodeDownloadState.DOWNLOADED, 1f)
        }
        val downloadId = preferences.getLong(downloadIdKey(episodeId), NO_DOWNLOAD_ID)
        if (downloadId == NO_DOWNLOAD_ID) {
            return EpisodeDownloadProgress(EpisodeDownloadState.NOT_DOWNLOADED, null)
        }
        if (downloadId == IN_APP_DOWNLOAD_ID) {
            if (isAbandonedFill(episodeId)) return EpisodeDownloadProgress(EpisodeDownloadState.NOT_DOWNLOADED, null)
            if (preferences.getBoolean(inAppFailedKey(episodeId), false)) {
                return EpisodeDownloadProgress(EpisodeDownloadState.FAILED, null)
            }
            val fraction = EpisodeDownloadWorker.progress[episodeId]
            return if (fraction != null) {
                EpisodeDownloadProgress(EpisodeDownloadState.DOWNLOADING, fraction)
            } else {
                EpisodeDownloadProgress(EpisodeDownloadState.QUEUED, null)
            }
        }
        // Started by the system DownloadManager of an app version before 3.11 and never finished: a tap
        // starts it again here (P-13).
        return EpisodeDownloadProgress(EpisodeDownloadState.FAILED, null)
    }

    @Synchronized
    fun remove(episodeId: Int): Boolean {
        if (episodeId == 0) return false
        val downloadId = preferences.getLong(downloadIdKey(episodeId), NO_DOWNLOAD_ID)
        if (downloadId == IN_APP_DOWNLOAD_ID) {
            jobs.cancel(episodeId)
            ru.e1173.nookast.player.EpisodeStreamCache.active?.cancel(episodeId)
            fills.remove(episodeId)
        }
        val path = preferences.getString(pathKey(episodeId), null)
        path?.let { EpisodeTransfer.deletePartial(File(it)) }
        val fileDeleted = path
            ?.let(::File)
            ?.let { file -> !file.exists() || file.delete() }
            ?: true
        preferences.edit { ALL_PREFIXES.forEach { remove("$it$episodeId") } }
        return fileDeleted
    }

    /**
     * Spares the storage (user, 29.10.2026): an episode the player saved because «download started
     * episodes» is on is deleted a day after it was played. [played] are the downloaded episodes
     * marked played now; manual downloads are never touched. Returns the deleted episode ids.
     */
    @Synchronized
    fun sweepPlayedAutoDownloads(played: Set<Int>, nowMs: Long = System.currentTimeMillis()): List<Int> {
        val removed = mutableListOf<Int>()
        completedEpisodes().forEach { episode ->
            val id = episode.episodeId
            if (preferences.getString(sourceKey(id), null) != SOURCE_CACHE) return@forEach
            val playedAt = preferences.getLong(playedAtKey(id), 0L).takeIf { it > 0L }
            when (playedAutoDownloadAction(id in played, playedAt, nowMs)) {
                PlayedAutoDownloadAction.KEEP -> Unit
                PlayedAutoDownloadAction.MARK -> preferences.edit { putLong(playedAtKey(id), nowMs) }
                PlayedAutoDownloadAction.FORGET -> preferences.edit { remove(playedAtKey(id)) }
                PlayedAutoDownloadAction.DELETE -> { remove(id); removed += id }
            }
        }
        return removed
    }

    /**
     * The server merged [old] into [new] (PinePods 0.9.1+): a finished download follows the new id,
     * so lists keyed by the server's ids find the file again. The file keeps its name. Skipped while
     * the transfer runs (its worker still reports under [old]) or when [new] has its own download.
     */
    @Synchronized
    fun remapEpisodeId(old: Int, new: Int): Boolean {
        if (old == new || old <= 0 || new <= 0) return false
        if (!preferences.getBoolean(completedKey(old), false)) return false
        if (preferences.contains(pathKey(new)) || preferences.contains(downloadIdKey(new))) return false
        val all = preferences.all
        preferences.edit {
            ALL_PREFIXES.forEach { prefix ->
                val value = all["$prefix$old"] ?: return@forEach
                when (value) {
                    is String -> putString("$prefix$new", value)
                    is Long -> putLong("$prefix$new", value)
                    is Boolean -> putBoolean("$prefix$new", value)
                    is Int -> putInt("$prefix$new", value)
                }
                remove("$prefix$old")
            }
        }
        return true
    }

    fun localUriIfReady(episodeId: Int): Uri? {
        val path = preferences.getString(pathKey(episodeId), null) ?: return null
        val file = File(path)
        val expectedBytes = preferences.getLong(expectedBytesKey(episodeId), UNKNOWN_BYTES)
            .takeIf { it > 0 }
        if (isCompletedFileUsable(
                markedComplete = preferences.getBoolean(completedKey(episodeId), false),
                fileLength = file.takeIf(File::isFile)?.length() ?: 0L,
                expectedBytes = expectedBytes,
            )
        ) {
            return Uri.fromFile(file)
        }
        return null
    }

    /** Everything the listener can remove but the open episode: how many, and how much space comes back. */
    @Synchronized
    fun removable(openEpisodeId: Int?): RemovableDownloads {
        val all = recordedIds()
        val ids = all.filter { it != openEpisodeId }
        val bytes = ids.sumOf { id ->
            val file = preferences.getString(pathKey(id), null)?.let(::File) ?: return@sumOf 0L
            file.length() + EpisodeTransfer.partOf(file).length()
        }
        return RemovableDownloads(ids.size, bytes, keepsOpen = ids.size < all.size)
    }

    /**
     * «Delete all downloads»: finished, running and failed ones leave, but not the episode that is
     * open in the player. [openEpisodeId] is asked before each one, because another episode may be
     * opened meanwhile. Unlike [clearAll] it keeps the account's other records. Returns the removed ids.
     */
    fun removeAllButOpen(openEpisodeId: () -> Int?): List<Int> = recordedIds().filter { id ->
        synchronized(this) {
            if (id == openEpisodeId()) false else { remove(id); true }
        }
    }

    private fun recordedIds(): List<Int> = preferences.all.keys
        .mapNotNull { key ->
            RECORD_PREFIXES.firstOrNull(key::startsWith)?.let { key.removePrefix(it).toIntOrNull() }
        }
        .distinct()

    @Synchronized
    fun clearAll() {
        jobs.cancelAll()
        preferences.all.keys
            .filter { it.startsWith(PATH_PREFIX) }
            .mapNotNull { preferences.getString(it, null) }
            .map(::File)
            .forEach { file ->
                EpisodeTransfer.deletePartial(file)
                file.delete()
            }
        fills.clear()
        preferences.edit { clear() }
    }

    /**
     * The file was renamed into place, by the worker [jobId] or by the player's cache fill (null). A job
     * whose download was removed or started again since then changes nothing.
     */
    @Synchronized
    internal fun completeInApp(episodeId: Int, file: File, expectedBytes: Long?, jobId: String? = null) {
        if (preferences.getString(pathKey(episodeId), null) != file.absolutePath) {
            // Removed while it was being renamed: nothing points at the file any more.
            file.delete()
            return
        }
        if (!isCurrentJob(episodeId, jobId)) return
        fills.remove(episodeId)
        preferences.edit {
            putBoolean(completedKey(episodeId), true)
            remove(inAppFailedKey(episodeId))
            remove(jobKey(episodeId))
            if (expectedBytes != null) putLong(expectedBytesKey(episodeId), expectedBytes)
            putLong(completedAtKey(episodeId), System.currentTimeMillis())
        }
    }

    /** Jobs of app versions before 1.2.8 left no id in the record; they are taken as they are. */
    private fun isCurrentJob(episodeId: Int, jobId: String?): Boolean =
        if (jobId == null) episodeId in fills else preferences.getString(jobKey(episodeId), jobId) == jobId

    private fun isAbandonedFill(episodeId: Int): Boolean =
        preferences.getString(sourceKey(episodeId), null) == SOURCE_CACHE && episodeId !in fills

    /**
     * Marks [episodeId] as being filled from the player's stream cache (EpisodeStreamCache) and
     * returns the destination file, or null when it is already downloaded or downloading.
     */
    @Synchronized
    internal fun beginCacheFill(
        episodeId: Int,
        uri: Uri,
        title: String,
        podcastName: String,
        artworkUrl: String,
    ): File? {
        // Removed by the cleanup for being played (DEC-064): it streams, it is not filled again.
        if (cleanupState().isCleaned(episodeId)) return null
        val current = state(episodeId)
        // Queued too: a worker already owns the record and the file (P-09).
        if (current in OWNED_STATES) return null
        val directory = appContext.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)
            ?: File(appContext.filesDir, "podcasts")
        if (!directory.exists() && !directory.mkdirs()) return null
        val destination = File(directory, "$episodeId.${extension(uri)}")
        preferences.edit {
            putLong(downloadIdKey(episodeId), IN_APP_DOWNLOAD_ID)
            putString(pathKey(episodeId), destination.absolutePath)
            putString(sourceKey(episodeId), SOURCE_CACHE)
            remove(fallbackKey(episodeId))
            putString(titleKey(episodeId), title)
            putString(podcastKey(episodeId), podcastName)
            putString(artworkKey(episodeId), artworkUrl)
            putBoolean(completedKey(episodeId), false)
            remove(inAppFailedKey(episodeId))
            remove(jobKey(episodeId))
            remove(expectedBytesKey(episodeId))
            remove(completedAtKey(episodeId))
        }
        fills += episodeId
        return destination
    }

    /** A cache fill stopped before the end: forget the marker; the cached part stays for next time. */
    @Synchronized
    internal fun cancelCacheFill(episodeId: Int) {
        fills.remove(episodeId)
        if (preferences.getString(sourceKey(episodeId), null) != SOURCE_CACHE) return
        if (preferences.getBoolean(completedKey(episodeId), false)) return
        preferences.edit {
            remove(downloadIdKey(episodeId))
            remove(pathKey(episodeId))
            remove(sourceKey(episodeId))
        }
    }

    /** The in-app transfer gave up: try the other source, as for a failed system download. */
    @Synchronized
    internal fun failInApp(episodeId: Int, jobId: String) {
        if (preferences.getLong(downloadIdKey(episodeId), NO_DOWNLOAD_ID) != IN_APP_DOWNLOAD_ID) return
        if (!isCurrentJob(episodeId, jobId)) return
        if (switchToFallback(episodeId)) return
        preferences.edit { putBoolean(inAppFailedKey(episodeId), true) }
    }

    /**
     * At the start of the process, before anything asks for a download: a record that waits for a job
     * WorkManager no longer has would show «queued» for ever and refuse every new tap (BL-054).
     */
    internal fun settleInterrupted() {
        preferences.all.keys.filter { it.startsWith(DOWNLOAD_ID_PREFIX) }
            .mapNotNull { it.removePrefix(DOWNLOAD_ID_PREFIX).toIntOrNull() }
            .filter { progress(it).state == EpisodeDownloadState.QUEUED }
            .forEach { episodeId ->
                // Under the lock: a record seen here has its job already handed to WorkManager.
                val job = synchronized(this) { preferences.getString(jobKey(episodeId), null) }
                // Outside the lock: it waits for WorkManager.
                if (jobs.isPending(episodeId)) return@forEach
                synchronized(this) {
                    val same = preferences.getString(jobKey(episodeId), null) == job
                    if (same && progress(episodeId).state == EpisodeDownloadState.QUEUED) {
                        preferences.edit { putBoolean(inAppFailedKey(episodeId), true) }
                    }
                }
            }
    }

    internal fun titleOf(episodeId: Int): String = preferences.getString(titleKey(episodeId), null).orEmpty()

    /**
     * Restarts a failed transfer from the other source. For an RSS failure that is
     * PinePods' `/api/episodes/{id}/download`: the server fetches the episode into a temporary file,
     * sends it and deletes it at once, so no server download is left behind to clean up.
     */
    private fun switchToFallback(episodeId: Int): Boolean {
        val fallbackUrl = preferences.getString(fallbackKey(episodeId), null)
            ?.takeIf(String::isNotBlank)
            ?: return false
        val session = this.session()
        val fallbackSource = if (session != null && MediaSourceResolver.isPinePodsMediaRequest(
                session.serverUrl,
                fallbackUrl,
            )
        ) {
            SOURCE_PINEPODS
        } else {
            SOURCE_RSS
        }
        if (preferences.getString(sourceKey(episodeId), null) == fallbackSource) return false
        preferences.getString(pathKey(episodeId), null)?.let(::File)?.delete()
        return enqueueRequest(
            episodeId = episodeId,
            mediaUrl = fallbackUrl,
            fallbackUrl = null,
            title = preferences.getString(titleKey(episodeId), null).orEmpty(),
            podcastName = preferences.getString(podcastKey(episodeId), null).orEmpty(),
            artworkUrl = preferences.getString(artworkKey(episodeId), null).orEmpty(),
            source = fallbackSource,
            allowMetered = preferences.getBoolean(meteredKey(episodeId), true),
        ) == EpisodeDownloadState.QUEUED
    }

    @Synchronized
    private fun enqueue(
        episodeId: Int,
        sources: MediaSourceCandidates,
        title: String,
        podcastName: String,
        artworkUrl: String,
        allowMetered: Boolean,
    ): EpisodeDownloadState {
        require(episodeId != 0)
        // Asked for by hand: no longer an episode the cleanup removed and «download on playback» skips.
        cleanupState().forgetCleaned(episodeId)
        val current = state(episodeId)
        if (current in OWNED_STATES) return current
        preferences.getString(pathKey(episodeId), null)?.let(::File)?.delete()
        clearCompletionMarker(episodeId)

        val previousSource = preferences.getString(sourceKey(episodeId), null)
        val fallbackSource = sourceOf(sources.fallbackUrl)
        val shouldUseFallback = current == EpisodeDownloadState.FAILED &&
            previousSource != null &&
            previousSource != fallbackSource &&
            !sources.fallbackUrl.isNullOrBlank()
        val mediaUrl = if (shouldUseFallback) {
            sources.fallbackUrl
        } else {
            sources.primaryUrl ?: sources.fallbackUrl
        }.orEmpty()
        val source = sourceOf(mediaUrl)
        return enqueueRequest(
            episodeId = episodeId,
            mediaUrl = mediaUrl,
            fallbackUrl = sources.fallbackUrl,
            title = title,
            podcastName = podcastName,
            artworkUrl = artworkUrl,
            source = source,
            allowMetered = allowMetered,
        )
    }

    private fun enqueueRequest(
        episodeId: Int,
        mediaUrl: String,
        fallbackUrl: String?,
        title: String,
        podcastName: String,
        artworkUrl: String,
        source: String,
        allowMetered: Boolean,
    ): EpisodeDownloadState {
        val uri = runCatching { mediaUrl.toUri() }.getOrNull()
            ?.takeIf { it.scheme == "https" || it.scheme == "http" }
            ?: return EpisodeDownloadState.FAILED
        val directory = appContext.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)
            ?: File(appContext.filesDir, "podcasts")
        if (!directory.exists() && !directory.mkdirs()) return EpisodeDownloadState.FAILED
        val destination = File(directory, "$episodeId.${extension(uri)}")
        // A new request never adopts an unverified file as a completed episode.
        if (destination.exists() && !destination.delete()) return EpisodeDownloadState.FAILED

        // Every download runs in the app (X-01 for PinePods, plan 4.4 for RSS): one progress, resume by
        // Range.
        val jobId = UUID.randomUUID()
        preferences.edit {
            putLong(downloadIdKey(episodeId), IN_APP_DOWNLOAD_ID)
            putString(pathKey(episodeId), destination.absolutePath)
            putBoolean(meteredKey(episodeId), allowMetered)
            putString(sourceKey(episodeId), source)
            putString(fallbackKey(episodeId), fallbackUrl)
            putString(titleKey(episodeId), title)
            putString(podcastKey(episodeId), podcastName)
            putString(artworkKey(episodeId), artworkUrl)
            putString(jobKey(episodeId), jobId.toString())
            putBoolean(completedKey(episodeId), false)
            remove(inAppFailedKey(episodeId))
            remove(expectedBytesKey(episodeId))
            remove(completedAtKey(episodeId))
        }
        return try {
            jobs.enqueue(episodeId, uri.toString(), destination, allowMetered, jobId)
            EpisodeDownloadState.QUEUED
        } catch (error: Exception) {
            // No job: the record must say so, or it would wait for ever.
            onError("download", error)
            preferences.edit { putBoolean(inAppFailedKey(episodeId), true) }
            EpisodeDownloadState.FAILED
        }
    }

    private fun extension(uri: Uri): String {
        val extension = uri.lastPathSegment
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it in SAFE_EXTENSIONS }
        return extension ?: "audio"
    }

    private fun sourceOf(url: String?): String {
        val serverUrl = session()?.serverUrl
        return if (serverUrl != null && url != null && MediaSourceResolver.isPinePodsMediaRequest(serverUrl, url)) {
            SOURCE_PINEPODS
        } else {
            SOURCE_RSS
        }
    }

    private fun meteredKey(episodeId: Int) = "$METERED_PREFIX$episodeId"
    private fun inAppFailedKey(episodeId: Int) = "$IN_APP_FAILED_PREFIX$episodeId"
    private fun downloadIdKey(episodeId: Int) = "$DOWNLOAD_ID_PREFIX$episodeId"
    private fun pathKey(episodeId: Int) = "$PATH_PREFIX$episodeId"
    private fun sourceKey(episodeId: Int) = "$SOURCE_PREFIX$episodeId"
    private fun fallbackKey(episodeId: Int) = "$FALLBACK_PREFIX$episodeId"
    private fun titleKey(episodeId: Int) = "$TITLE_PREFIX$episodeId"
    private fun podcastKey(episodeId: Int) = "$PODCAST_PREFIX$episodeId"
    private fun artworkKey(episodeId: Int) = "$ARTWORK_PREFIX$episodeId"
    private fun completedKey(episodeId: Int) = "$COMPLETED_PREFIX$episodeId"
    private fun expectedBytesKey(episodeId: Int) = "$EXPECTED_BYTES_PREFIX$episodeId"
    private fun completedAtKey(episodeId: Int) = "$COMPLETED_AT_PREFIX$episodeId"
    private fun playedAtKey(episodeId: Int) = "$PLAYED_AT_PREFIX$episodeId"
    private fun jobKey(episodeId: Int) = "$JOB_PREFIX$episodeId"
    private fun podcastIdKey(episodeId: Int) = "$PODCAST_ID_PREFIX$episodeId"

    private fun clearCompletionMarker(episodeId: Int) {
        preferences.edit {
            putBoolean(completedKey(episodeId), false)
            remove(expectedBytesKey(episodeId))
            remove(completedAtKey(episodeId))
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "episode_downloads"
        const val DOWNLOAD_ID_PREFIX = "download_id_"
        const val PATH_PREFIX = "path_"
        const val SOURCE_PREFIX = "source_"
        const val FALLBACK_PREFIX = "fallback_"
        const val TITLE_PREFIX = "title_"
        const val PODCAST_PREFIX = "podcast_"
        const val ARTWORK_PREFIX = "artwork_"
        const val COMPLETED_PREFIX = "completed_"
        const val EXPECTED_BYTES_PREFIX = "expected_bytes_"
        const val COMPLETED_AT_PREFIX = "completed_at_"
        const val PLAYED_AT_PREFIX = "played_at_"
        const val PODCAST_ID_PREFIX = "podcast_id_"
        const val NO_DOWNLOAD_ID = -1L

        /** Marks a transfer run by [EpisodeDownloadWorker] instead of DownloadManager. */
        const val IN_APP_DOWNLOAD_ID = -2L
        const val IN_APP_FAILED_PREFIX = "in_app_failed_"
        const val METERED_PREFIX = "allow_metered_"

        /** The WorkManager id of the job that owns the record. */
        const val JOB_PREFIX = "job_"

        /** Every per-episode key; [remapEpisodeId] moves them all. */
        val ALL_PREFIXES = listOf(
            DOWNLOAD_ID_PREFIX, PATH_PREFIX, SOURCE_PREFIX, FALLBACK_PREFIX, TITLE_PREFIX, PODCAST_PREFIX,
            ARTWORK_PREFIX, COMPLETED_PREFIX, EXPECTED_BYTES_PREFIX, COMPLETED_AT_PREFIX, PLAYED_AT_PREFIX,
            IN_APP_FAILED_PREFIX, METERED_PREFIX, PODCAST_ID_PREFIX, JOB_PREFIX,
        )

        /** Any of these means the episode has a download here, finished or not. */
        val RECORD_PREFIXES = listOf(PATH_PREFIX, DOWNLOAD_ID_PREFIX, COMPLETED_PREFIX)

        /** Somebody already fills or has filled the file. */
        val OWNED_STATES = setOf(EpisodeDownloadState.QUEUED, EpisodeDownloadState.DOWNLOADING, EpisodeDownloadState.DOWNLOADED)
        const val UNKNOWN_BYTES = -1L
        const val SOURCE_PINEPODS = "pinepods"
        const val SOURCE_RSS = "rss"
        const val SOURCE_CACHE = "stream-cache"
        val SAFE_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "opus", "mp4", "webm")
    }
}
