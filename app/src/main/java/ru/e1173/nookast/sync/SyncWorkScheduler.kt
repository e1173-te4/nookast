package ru.e1173.nookast.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.e1173.nookast.app.appGraph
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.core.sync.SyncReport
import ru.e1173.nookast.core.sync.SyncRepository
import ru.e1173.nookast.core.sync.reporting

/**
 * WorkManager is only the insurance of synchronization (docs/SYNC.md §9): the in-process
 * [ru.e1173.nookast.core.sync.SyncScheduler] does the work while the UI is visible or audio plays.
 */
object SyncWorkScheduler {
    fun ensurePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<OutboxSyncWorker>(
            PERIODIC_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
        )
            .setConstraints(networkConstraint)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, MIN_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** After an intent: wake the in-process scheduler (one conflated trigger, no WorkManager). */
    fun enqueueImmediate(context: Context) {
        context.appGraph.syncScheduler.requestSync()
    }

    /**
     * Arms the insurance when the process stops being active with work pending. REPLACE resets a
     * long backoff of an older insurance run (review F10); delivery is idempotent, so replacing a
     * running attempt is safe.
     */
    fun armInsurance(context: Context) {
        val request = OneTimeWorkRequestBuilder<OutboxSyncWorker>()
            .setConstraints(networkConstraint)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, MIN_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /** Sign-out: no background work may refill the database afterwards (S39). */
    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(WORK_TAG)
    }

    private val networkConstraint = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    private const val WORK_TAG = "nookast-outbox-sync"
    private const val IMMEDIATE_WORK_NAME = "nookast-outbox-immediate"
    private const val PERIODIC_WORK_NAME = "nookast-outbox-periodic"
    private const val PERIODIC_INTERVAL_MINUTES = 15L
    private const val MIN_BACKOFF_SECONDS = 10L
}

/** Keeps its class name: WorkManager stores it for scheduled work on users' devices. */
class OutboxSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.appGraph
        val session = graph.session.load() ?: return Result.success()
        val repository = graph.syncRepository
        val delivery = OutboxDelivery(
            pending = { repository.hasPendingIntents() || graph.podcastSkipSync.hasPending(session) },
            pass = graph.syncEngine::syncNow,
            afterPass = { withContext(Dispatchers.IO) { graph.podcastSkipSync.deliver(session) } },
            onError = graph.syncErrors::record,
        )
        return when (delivery.run(runAttemptCount)) {
            SyncWorkerDecision.SUCCESS -> Result.success()
            SyncWorkerDecision.RETRY -> Result.retry()
        }
    }
}

/** One run of the insurance, apart from WorkManager so that it can be tested. */
internal class OutboxDelivery(
    private val pending: suspend () -> Boolean,
    private val pass: suspend () -> SyncReport,
    private val afterPass: suspend () -> Unit,
    private val onError: (String, Throwable) -> Unit,
) {
    suspend fun run(attempt: Int): SyncWorkerDecision {
        // Nothing to deliver: no network work (I13). An unanswered check is not «nothing».
        if (reporting(PLACE, onError, pending) == false) return SyncWorkerDecision.SUCCESS
        val report = reporting(PLACE, onError) {
            pass().also { if (it.stoppedBy == null && !it.quarantined) afterPass() }
        }
        // The same question as before the pass (BL-056): a saved episode or an unsubscribed podcast the
        // server did not take is as undelivered as a position.
        val stillPending = reporting(PLACE, onError, pending) != false
        return syncWorkerDecision(report?.stoppedBy, stillPending, attempt)
    }

    private companion object {
        const val PLACE = "background delivery"
    }
}

/** Whether an action of the user waits for the server: positions, the queue, saved episodes, removed podcasts. */
internal suspend fun SyncRepository.hasPendingIntents(): Boolean =
    dirtyProgress(1).isNotEmpty() || queueIntents().isNotEmpty() ||
        pendingSaved(1).isNotEmpty() || pendingPodcastRemovals(1).isNotEmpty() ||
        deliverableHiddenCount() > 0 || inbox.deliverableCount() > 0

internal enum class SyncWorkerDecision {
    SUCCESS,
    RETRY,
}

internal fun syncWorkerDecision(
    stoppedBy: SyncFailure?,
    pending: Boolean,
    runAttemptCount: Int,
): SyncWorkerDecision = when {
    stoppedBy == SyncFailure.AUTH -> SyncWorkerDecision.SUCCESS
    !pending -> SyncWorkerDecision.SUCCESS
    runAttemptCount < MAX_ATTEMPTS -> SyncWorkerDecision.RETRY
    else -> SyncWorkerDecision.SUCCESS
}

private const val MAX_ATTEMPTS = 8
