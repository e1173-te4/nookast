package ru.e1173.nookast.offline

import android.content.Context
import android.system.ErrnoException
import android.system.OsConstants
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.core.network.HttpClients
import ru.e1173.nookast.data.remote.MediaSourceResolver

/**
 * Downloads from the PinePods server run inside the app (finding X-01, 27.10.2026): the system
 * DownloadManager kept the `Api-Key` header in its own database and the stored copy's stream needs
 * the key in the query. Here the key is added at request time on the shared client, whose network
 * interceptor strips it from any redirect to another host, and is never written anywhere.
 *
 * Since APK-3.11 every episode download runs here, RSS included (plan step 4.4): one progress, no
 * system notification, the key only on PinePods requests.
 *
 * [EpisodeTransfer] writes `<destination>.part` and renames it when complete. An RSS host resumes a
 * stopped transfer with `Range`; PinePods answers the whole file without it (N-13), so there a
 * stopped transfer restarts from zero. An RSS host that cannot be reached at all switches to the
 * server at once instead of retrying for minutes.
 */
class EpisodeDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val episodeId = inputData.getInt(KEY_EPISODE_ID, 0)
        val url = inputData.getString(KEY_URL)
        val destination = inputData.getString(KEY_DESTINATION)?.let(::File)
        if (episodeId == 0 || url == null || destination == null) return@withContext Result.failure()
        val manager = applicationContext.appGraph.downloads
        val jobId = id.toString()
        val session = applicationContext.appGraph.session.load()
        val pinePods = session != null && MediaSourceResolver.isPinePodsMediaRequest(session.serverUrl, url)
        val part = EpisodeTransfer.partOf(destination)
        val before = part.length()
        try {
            if (!mayStart(runAttemptCount, resumable = !pinePods, EpisodeTransfer.gained(destination))) throw PermanentDownloadException("stopped too often")
            val bytes = if (pinePods) {
                stayingAlive(episodeId) { transfer(episodeId, request(url, session), destination, pinePods = true) }
            } else {
                transfer(episodeId, request(url, null), destination, pinePods = false)
            }
            manager.completeInApp(episodeId, destination, bytes, jobId)
            Result.success()
        } catch (stopped: CancellationException) {
            throw stopped
        } catch (error: Exception) {
            // A removed or replaced download: its record belongs to nobody or to the next job.
            coroutineContext.ensureActive()
            val gained = if (pinePods) 0L else part.length() - before
            if (retryAfter(error, runAttemptCount, gained) == DownloadRetry.RETRY) {
                // The partial file stays for an RSS resume; PinePods restarts it anyway.
                Result.retry()
            } else {
                applicationContext.appGraph.syncErrors.run {
                    if (error is IOException && !isDiskFull(error)) recordExpected("download", error) else record("download", error)
                }
                EpisodeTransfer.withPartial(destination) { EpisodeTransfer.deletePartial(destination) }
                manager.failInApp(episodeId, jobId)
                Result.failure()
            }
        } finally {
            progress.remove(episodeId)
        }
    }

    private fun request(url: String, session: AuthSession?): Request {
        val requestUrl = url.toHttpUrlOrNull() ?: throw PermanentDownloadException("bad url")
        if (session == null) return Request.Builder().url(requestUrl).build()
        val withKey = if (MediaSourceResolver.isPinePodsStreamRequest(session.serverUrl, url)) {
            val streamKey = applicationContext.appGraph.serverDownloads.streamKey()
                ?: throw IOException("no stream key")
            requestUrl.newBuilder().addQueryParameter("api_key", streamKey).build()
        } else {
            requestUrl
        }
        return Request.Builder().url(withKey).header(HttpClients.API_KEY_HEADER, session.apiKey).build()
    }

    private suspend fun transfer(episodeId: Int, request: Request, destination: File, pinePods: Boolean): Long =
        EpisodeTransfer(
            client = if (pinePods) HttpClients.mediaSlow else HttpClients.media,
            request = request,
            destination = destination,
            resumable = !pinePods,
            onProgress = { progress[episodeId] = it },
        ).run()

    /**
     * Android stops an ordinary job after ten minutes, and PinePods cannot resume (N-13): a long
     * episode on a slow network would start from zero again and again. A transfer that lasts longer
     * than [LONG_TRANSFER_MS], or outlives the visit to the app, is therefore declared long-running,
     * with the quiet notification this takes; shorter ones, and every RSS download, stay without one
     * (plan 4.4). Android 12+ allows it only from the screen or right after it: refused, the transfer
     * asks again when the app is next opened.
     */
    private suspend fun <T> stayingAlive(episodeId: Int, block: suspend () -> T): T = coroutineScope {
        val foreground = launch {
            val lifecycle = ProcessLifecycleOwner.get().lifecycle.currentStateFlow
            suspend fun awaitOnScreen(onScreen: Boolean) = lifecycle.first { it.isAtLeast(Lifecycle.State.STARTED) == onScreen }
            withTimeoutOrNull(LONG_TRANSFER_MS) {
                awaitOnScreen(true)
                awaitOnScreen(false)
            }
            while (!declareLong(episodeId)) {
                delay(DECLARE_AGAIN_MS)
                awaitOnScreen(true)
            }
        }
        try {
            block()
        } finally {
            foreground.cancel()
        }
    }

    private suspend fun declareLong(episodeId: Int): Boolean = try {
        setForeground(DownloadNotification.foregroundInfo(applicationContext, episodeId))
        true
    } catch (refused: IllegalStateException) {
        applicationContext.appGraph.syncErrors.recordExpected("long download", refused)
        false
    }

    private fun isDiskFull(error: Throwable): Boolean = generateSequence(error) { it.cause?.takeIf { next -> next !== it } }
        .take(8)
        .any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

    companion object {
        private const val KEY_EPISODE_ID = "episode_id"
        private const val KEY_URL = "url"
        private const val KEY_DESTINATION = "destination"
        private const val LONG_TRANSFER_MS = 90_000L
        private const val DECLARE_AGAIN_MS = 30_000L
        const val TAG = "nookast-server-episode-download" // kept: jobs from APK-3.9/3.10

        /** Fraction per running episode; in memory only, the UI polls it with the download state. */
        internal val progress = ConcurrentHashMap<Int, Float>()

        fun request(episodeId: Int, url: String, destination: File, allowMetered: Boolean, jobId: UUID): OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<EpisodeDownloadWorker>()
                .setId(jobId)
                .setBackoffCriteria(BackoffPolicy.LINEAR, WorkRequest.DEFAULT_BACKOFF_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                .setInputData(
                    workDataOf(
                        KEY_EPISODE_ID to episodeId,
                        KEY_URL to url,
                        KEY_DESTINATION to destination.absolutePath,
                    ),
                )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (allowMetered) NetworkType.CONNECTED else NetworkType.UNMETERED)
                        .build(),
                )
                .addTag(TAG)
                .build()
    }
}

/** Where downloads run, apart from their record ([EpisodeDownloadManager]). */
internal interface DownloadJobs {
    /** Replaces an earlier job of the episode. */
    fun enqueue(episodeId: Int, url: String, destination: File, allowMetered: Boolean, jobId: UUID)

    /** Whether a job of the episode still waits or runs. Blocks. */
    fun isPending(episodeId: Int): Boolean

    fun cancel(episodeId: Int)

    fun cancelAll()
}

internal class WorkManagerDownloadJobs(private val context: Context) : DownloadJobs {
    private val work get() = WorkManager.getInstance(context)

    override fun enqueue(episodeId: Int, url: String, destination: File, allowMetered: Boolean, jobId: UUID) {
        work.enqueueUniqueWork(
            nameOf(episodeId),
            ExistingWorkPolicy.REPLACE,
            EpisodeDownloadWorker.request(episodeId, url, destination, allowMetered, jobId),
        )
    }

    override fun isPending(episodeId: Int): Boolean =
        work.getWorkInfosForUniqueWork(nameOf(episodeId)).get().any { !it.state.isFinished }

    override fun cancel(episodeId: Int) {
        work.cancelUniqueWork(nameOf(episodeId))
        EpisodeDownloadWorker.progress.remove(episodeId)
    }

    override fun cancelAll() {
        work.cancelAllWorkByTag(EpisodeDownloadWorker.TAG)
        EpisodeDownloadWorker.progress.clear()
    }

    private fun nameOf(episodeId: Int) = "${EpisodeDownloadWorker.TAG}-$episodeId"
}
