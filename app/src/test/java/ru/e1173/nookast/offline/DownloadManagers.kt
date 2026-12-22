package ru.e1173.nookast.offline

import android.content.Context
import java.io.File
import java.util.UUID
import ru.e1173.nookast.auth.AuthSession

/** Jobs that wait until a test ends them. */
internal class FakeDownloadJobs : DownloadJobs {
    class Job(val url: String, val destination: File, val id: String)

    val jobs = mutableMapOf<Int, Job>()
    val enqueued = mutableListOf<Job>()
    var refuse = false

    override fun enqueue(episodeId: Int, url: String, destination: File, allowMetered: Boolean, jobId: UUID) {
        check(!refuse) { "no WorkManager" }
        Job(url, destination, jobId.toString()).let { jobs[episodeId] = it; enqueued += it }
    }

    override fun isPending(episodeId: Int) = episodeId in jobs

    override fun cancel(episodeId: Int) {
        jobs.remove(episodeId)
    }

    override fun cancelAll() = jobs.clear()
}

/** A download record over the test's own preferences, without the app's graph. */
internal fun testDownloads(
    context: Context,
    jobs: DownloadJobs = FakeDownloadJobs(),
    errors: MutableList<String> = mutableListOf(),
    session: () -> AuthSession? = { null },
) = EpisodeDownloadManager(
    context,
    session = session,
    isOnServer = { false },
    cleanupState = { CleanupPreferences(context) },
    jobs = jobs,
    onError = { place, error -> errors += "$place ${error.message}" },
)
