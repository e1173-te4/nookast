package ru.e1173.nookast.player

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.e1173.nookast.data.local.OfflineCacheDao
import ru.e1173.nookast.data.local.SyncStore
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation
import ru.e1173.nookast.sync.QueueMutation

/**
 * Writes what the player reports into Room, in order: [scope] runs one write at a time and keeps an
 * error of one write from the others. The network belongs to the scheduler, [requestSync] wakes it.
 */
internal class PlaybackProgressWriter(
    private val syncStore: SyncStore,
    private val cacheDao: OfflineCacheDao,
    private val scope: CoroutineScope,
    private val requestSync: () -> Unit,
) {
    /** Episodes whose completion already took them out of the queue in this listening. */
    private val removedOnCompletion: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    fun write(mutation: ProgressMutation): Job {
        if (mutation.cause == ProgressCause.SEEK) removedOnCompletion.remove(mutation.episodeId)
        val removesFromQueue = mutation.cause == ProgressCause.COMPLETE && removedOnCompletion.add(mutation.episodeId)
        return scope.launch {
            if (removesFromQueue) {
                try {
                    syncStore.recordCompletionAndRemoveFromQueue(
                        progress = mutation,
                        removal = QueueMutation.Remove(mutation.episodeId, UUID.randomUUID().toString()),
                        createdAtEpochMs = mutation.recordedAtEpochMs,
                    )
                } catch (error: Throwable) {
                    // Nothing was written: the next completion of the episode has to try again.
                    removedOnCompletion.remove(mutation.episodeId)
                    throw error
                }
            } else {
                syncStore.recordProgress(mutation)
            }
            // Ticks only write locally (S-09, S28); the scheduler delivers while playing every 30 s.
            // Pause, stop, seeks and completion wake it at once (§9).
            if (mutation.cause != ProgressCause.PERIODIC) requestSync()
        }
    }

    /** An episode the server does not know yet: the write waits under its RSS key (SYNC §11). */
    fun writeRssOnly(
        playbackId: Int,
        positionMs: Long,
        durationMs: Long?,
        cause: ProgressCause,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Job = scope.launch {
        val cacheKey = cacheDao.findRssOnlyEpisode(playbackId)?.cacheKey ?: return@launch
        if (cause == ProgressCause.COMPLETE) {
            syncStore.stageDeferredCompletionAndQueueRemoval(cacheKey, positionMs.coerceAtLeast(0), durationMs, nowEpochMs)
        } else {
            syncStore.stageDeferredProgress(cacheKey, positionMs.coerceAtLeast(0), durationMs, cause, nowEpochMs)
        }
    }
}
