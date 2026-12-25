package ru.e1173.nookast.data.local

import androidx.room.withTransaction
import ru.e1173.nookast.core.sync.PlaybackSessions
import ru.e1173.nookast.core.sync.ProgressIntent
import ru.e1173.nookast.core.sync.QueueIntent
import ru.e1173.nookast.core.sync.SyncRepositories
import ru.e1173.nookast.core.sync.HiddenEpisodeUndo
import ru.e1173.nookast.core.sync.SyncRepository
import ru.e1173.nookast.core.sync.anchorBelow
import ru.e1173.nookast.core.sync.anchorForIndex
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation
import ru.e1173.nookast.sync.QueueMutation

/**
 * Entry point of UI and player writes. Since 3.5 every progress and queue intent goes to the
 * synchronization redesign ([SyncRepository], docs/SYNC.md); the signatures stay so callers keep
 * working. The v8 counter numbers and orders everything, deferred RSS and saved-episode intents
 * included, so all of them stay comparable.
 */
class SyncStore(private val database: SyncDatabase) {
    val progressDao: ProgressDao = database.progressDao()
    val queueDao: QueueDao = database.queueDao()
    val podcastDao: PodcastDao = database.podcastDao()
    val dashboardDao: DashboardDao = database.dashboardDao()
    val savedEpisodeDao: SavedEpisodeDao = database.savedEpisodeDao()
    val deferredEpisodeIntentDao: DeferredEpisodeIntentDao = database.deferredEpisodeIntentDao()
    val v8: SyncRepository = SyncRepositories.of(database)

    suspend fun recordProgress(mutation: ProgressMutation): Boolean = recordProgressV8(mutation)

    suspend fun recordCompletionAndRemoveFromQueue(
        progress: ProgressMutation,
        removal: QueueMutation.Remove,
        createdAtEpochMs: Long,
        completedContext: CurrentPlaybackContextEntity? = null,
    ) = database.withTransaction {
        require(progress.cause == ProgressCause.COMPLETE)
        require(progress.episodeId == removal.episodeId)
        v8.complete(progress.episodeId, progress.durationMs, PlaybackSessions.current, removeFromQueue = true)
        completedContext?.let { database.offlineCacheDao().upsertCurrentPlaybackContext(it) }
    }

    /**
     * «Not going to listen» on the playing episode: the place it stopped at and the hide are one step, so
     * a return finds both, even after the app was closed in between. Without [progress] the stored place stays:
     * the player had not reached the episode yet. Null when nothing was hidden.
     */
    suspend fun setAside(episodeId: Int, progress: ProgressMutation?): HiddenEpisodeUndo? = database.withTransaction {
        progress?.let {
            require(it.episodeId == episodeId)
            recordProgressV8(it)
        }
        v8.hideEpisode(episodeId)
    }

    suspend fun recordPodcastCompletion(
        podcastId: Int,
        progress: List<ProgressMutation>,
        removals: List<QueueMutation.Remove>,
        createdAtEpochMs: Long,
    ) = database.withTransaction {
        require(podcastId > 0)
        require(progress.all { it.cause == ProgressCause.COMPLETE })
        val removed = removals.map { it.episodeId }.toSet()
        progress.forEach { mutation ->
            v8.complete(mutation.episodeId, mutation.durationMs, null, removeFromQueue = mutation.episodeId in removed)
        }
        podcastDao.markAllPlayed(podcastId)
    }

    // Every outbox below refuses writes while the database is quarantined (§10.3, review 3.6):
    // made under another session, they would reach the previous account.

    suspend fun stagePodcastRemoval(item: PodcastOutboxEntity) {
        if (v8.quarantined) return
        podcastDao.stageRemoval(item.copy(sequence = v8.nextCounter()))
    }

    suspend fun stageSavedEpisode(item: SavedEpisodeOutboxEntity): Boolean =
        database.withTransaction {
            if (v8.quarantined) return@withTransaction false
            val counter = v8.nextCounter()
            savedEpisodeDao.upsert(item.copy(sequence = counter))
            v8.noteLocalChoice(listOf(item.episodeId), DeferredEpisodeIntentKind.SAVED, counter)
            true
        }

    suspend fun stageDeferredProgress(
        episodeCacheKey: String,
        positionMs: Long,
        durationMs: Long?,
        cause: ProgressCause,
        createdAtEpochMs: Long,
    ): Boolean = stageDeferred {
        DeferredEpisodeIntentEntity(
            episodeCacheKey = episodeCacheKey,
            kind = DeferredEpisodeIntentKind.PROGRESS,
            positionMs = positionMs,
            durationMs = durationMs,
            progressCause = cause,
            sequence = v8.nextCounter(),
            createdAtEpochMs = createdAtEpochMs,
        )
    }

    suspend fun stageDeferredQueue(
        episodeCacheKey: String,
        desiredQueued: Boolean,
        destinationIndex: Int?,
        createdAtEpochMs: Long,
    ): Boolean = stageDeferred {
        DeferredEpisodeIntentEntity(
            episodeCacheKey = episodeCacheKey,
            kind = DeferredEpisodeIntentKind.QUEUE,
            desiredState = desiredQueued,
            destinationIndex = destinationIndex,
            sequence = v8.nextCounter(),
            createdAtEpochMs = createdAtEpochMs,
        )
    }

    suspend fun stageDeferredSaved(
        episodeCacheKey: String,
        desiredSaved: Boolean,
        createdAtEpochMs: Long,
    ): Boolean = stageDeferred {
        DeferredEpisodeIntentEntity(
            episodeCacheKey = episodeCacheKey,
            kind = DeferredEpisodeIntentKind.SAVED,
            desiredState = desiredSaved,
            sequence = v8.nextCounter(),
            createdAtEpochMs = createdAtEpochMs,
        )
    }

    private suspend fun stageDeferred(intent: suspend () -> DeferredEpisodeIntentEntity): Boolean = database.withTransaction {
        if (v8.quarantined) return@withTransaction false
        val item = intent()
        // The item holds the newest number of the counter.
        deferredEpisodeIntentDao.demoteForeign(counter = item.sequence)
        deferredEpisodeIntentDao.stage(item)
    }

    /** Intents from a transfer file; what is already here wins. Returns how many were added. */
    suspend fun importDeferredIntents(items: List<DeferredEpisodeIntentEntity>): Int = database.withTransaction {
        if (v8.quarantined) return@withTransaction 0
        deferredEpisodeIntentDao.demoteForeign(v8.nextCounter())
        deferredEpisodeIntentDao.importAll(items)
    }

    suspend fun stageDeferredCompletionAndQueueRemoval(
        episodeCacheKey: String,
        positionMs: Long,
        durationMs: Long?,
        createdAtEpochMs: Long,
    ) = database.withTransaction {
        stageDeferredProgress(episodeCacheKey, positionMs, durationMs, ProgressCause.COMPLETE, createdAtEpochMs)
        stageDeferredQueue(episodeCacheKey, false, null, createdAtEpochMs)
    }

    /**
     * Turns deferred RSS-only intents into ordinary intents once PinePods knows the episode
     * (docs/SYNC.md §11). Idempotent; intents are applied in counter order.
     * Returns [PROMOTION_REFUSED] while the database is quarantined: the intents would be refused
     * and their deferred rows deleted, so nothing is touched (review 3.6, finding 4).
     */
    suspend fun promoteDeferredEpisodeIntents(
        resolvedEpisodeIds: Map<String, Int>,
    ): Int = database.withTransaction {
        if (v8.quarantined) return@withTransaction PROMOTION_REFUSED
        var promoted = 0
        // A library refresh resolves every episode of a feed (about a thousand for a long podcast);
        // asking for each one's intents when only a few or none wait cost a query per episode (BL-046).
        val pending = deferredEpisodeIntentDao.pendingCacheKeys().toHashSet()
        if (pending.isNotEmpty()) deferredEpisodeIntentDao.demoteForeign(v8.nextCounter())
        resolvedEpisodeIds.forEach { (cacheKey, episodeId) ->
            require(episodeId > 0)
            if (cacheKey !in pending) return@forEach
            var completionLost = false
            deferredEpisodeIntentDao.getForEpisode(cacheKey).sortedBy { it.sequence }.forEach intentLoop@{ intent ->
                when (intent.kind) {
                    // A transferred intent (below zero) is older than any listening on this install.
                    DeferredEpisodeIntentKind.PROGRESS -> if (intent.sequence < 0 && listenedHere(episodeId)) {
                        completionLost = intent.progressCause == ProgressCause.COMPLETE
                    } else {
                        recordProgressV8(
                            ProgressMutation(
                                episodeId = episodeId,
                                positionMs = requireNotNull(intent.positionMs),
                                durationMs = intent.durationMs,
                                cause = requireNotNull(intent.progressCause),
                                recordedAtEpochMs = intent.createdAtEpochMs,
                            ),
                            promoted = true,
                        )
                    }
                    DeferredEpisodeIntentKind.QUEUE -> {
                        val superseded = listOfNotNull(
                            v8.latestQueueIntentCounter(episodeId),
                            v8.localChoice(episodeId, DeferredEpisodeIntentKind.QUEUE),
                        ).any { it >= intent.sequence }
                        // The removal that came with a lost completion would take a replayed episode away.
                        val orphaned = completionLost && intent.sequence < 0 && intent.desiredState == false
                        if (!superseded && !orphaned) {
                            if (intent.desiredState == true) {
                                val cached = database.offlineCacheDao().findEpisodeByPinePodsId(episodeId)
                                    ?: return@intentLoop
                                queueDao.upsertEpisodeCache(listOf(cached.toQueueEpisodeEntity()))
                                if (intent.sequence >= 0) {
                                    v8.noteLocalChoice(listOf(episodeId), DeferredEpisodeIntentKind.QUEUE, intent.sequence)
                                }
                                if (episodeId !in v8.localQueue()) {
                                    enqueueV8(
                                        QueueMutation.Add(episodeId, intent.destinationIndex, ""),
                                        chosenHere = intent.sequence >= 0,
                                    )
                                }
                            } else {
                                enqueueV8(
                                    QueueMutation.Remove(episodeId, ""),
                                    chosenHere = intent.sequence >= 0,
                                )
                            }
                        }
                    }
                    DeferredEpisodeIntentKind.SAVED -> {
                        // Keep the deferred intent's own counter: a newer addressable choice wins.
                        val current = savedEpisodeDao.get(episodeId)
                        val chosen = v8.localChoice(episodeId, DeferredEpisodeIntentKind.SAVED)
                        if ((current == null || current.sequence < intent.sequence) &&
                            (chosen == null || chosen < intent.sequence)
                        ) {
                            if (intent.sequence >= 0) {
                                v8.noteLocalChoice(listOf(episodeId), DeferredEpisodeIntentKind.SAVED, intent.sequence)
                            }
                            savedEpisodeDao.upsert(
                                SavedEpisodeOutboxEntity(
                                    episodeId = episodeId,
                                    desiredSaved = requireNotNull(intent.desiredState),
                                    // The outbox takes no negative number; zero is still below every counter value.
                                    sequence = intent.sequence.coerceAtLeast(0),
                                    createdAtEpochMs = intent.createdAtEpochMs,
                                ),
                            )
                        }
                    }
                }
                if (deferredEpisodeIntentDao.deleteIfCurrent(intent.episodeCacheKey, intent.kind, intent.sequence) == 1) {
                    promoted += 1
                }
            }
        }
        promoted
    }

    private suspend fun listenedHere(episodeId: Int): Boolean = (v8.progress(episodeId)?.intentCounter ?: 0L) > 0L

    suspend fun enqueueQueueMutation(
        mutation: QueueMutation,
        createdAtEpochMs: Long,
    ): Boolean = enqueueV8(mutation)

    /**
     * Makes an episode visible in the local queue together with its metadata in one transaction.
     * The duplicate check is inside the transaction so rapid double taps cannot create multiple
     * intents or move an episode already in Up Next.
     */
    suspend fun cacheEpisodeAndEnqueueIfMissing(
        episode: QueueEpisodeEntity,
        mutation: QueueMutation.Add,
        createdAtEpochMs: Long,
    ): Boolean = database.withTransaction {
        require(episode.episodeId == mutation.episodeId)
        queueDao.upsertEpisodeCache(listOf(episode))
        if (episode.episodeId in v8.localQueue()) {
            v8.unhideEpisode(episode.episodeId) // another client may have queued a hidden one
            if (!v8.quarantined) v8.noteLocalChoice(listOf(episode.episodeId), DeferredEpisodeIntentKind.QUEUE, v8.nextCounter())
            return@withTransaction false
        }
        enqueueV8(mutation)
    }

    /** A played episode replayed from the beginning becomes unplayed at [positionMs] (§5.13). */
    suspend fun recordReplay(episodeId: Int, positionMs: Long, durationMs: Long?): Boolean =
        v8.recordProgress(episodeId, ProgressIntent.Rewind(positionMs, durationMs, PlaybackSessions.current ?: PlaybackSessions.DETACHED))

    private suspend fun recordProgressV8(mutation: ProgressMutation, promoted: Boolean = false): Boolean {
        val session = PlaybackSessions.current
        // A promoted intent was made when it was stored, not now, and no player stands behind it.
        val madeAt = mutation.recordedAtEpochMs.takeIf { promoted }
        val intent = when (mutation.cause) {
            ProgressCause.COMPLETE -> {
                v8.complete(mutation.episodeId, mutation.durationMs, session, removeFromQueue = false, chosenHere = !promoted, madeAtEpochMs = madeAt)
                return true
            }
            ProgressCause.UNCOMPLETE -> ProgressIntent.Uncomplete
            ProgressCause.SEEK -> {
                val current = v8.progress(mutation.episodeId)?.positionMs ?: 0
                if (mutation.positionMs < current) {
                    ProgressIntent.Rewind(mutation.positionMs, mutation.durationMs, session ?: PlaybackSessions.DETACHED)
                } else {
                    ProgressIntent.Passive(mutation.positionMs, mutation.durationMs, PlaybackSessions.forSeek() ?: PlaybackSessions.DETACHED)
                }
            }
            ProgressCause.PERIODIC, ProgressCause.PAUSE, ProgressCause.STOP ->
                ProgressIntent.Passive(mutation.positionMs, mutation.durationMs, session ?: PlaybackSessions.DETACHED)
        }
        return v8.recordProgress(mutation.episodeId, intent, madeAt)
    }

    private suspend fun enqueueV8(mutation: QueueMutation, chosenHere: Boolean = true): Boolean = v8.addQueueIntent(chosenHere) { counter, operationId, local ->
        when (mutation) {
            is QueueMutation.Add ->
                QueueIntent.Add(mutation.episodeId, anchorForIndex(local - mutation.episodeId, mutation.destinationIndex), counter, operationId)
            is QueueMutation.Remove -> QueueIntent.Remove(mutation.episodeId, counter, operationId)
            is QueueMutation.Move ->
                QueueIntent.Move(mutation.episodeId, anchorBelow(local - mutation.episodeId, mutation.above), counter, operationId)
            is QueueMutation.Clear -> QueueIntent.Clear(local.toSet(), counter, operationId)
        }
    }
}

private fun PodcastEpisodeCacheEntity.toQueueEpisodeEntity(): QueueEpisodeEntity =
    QueueEpisodeEntity(
        episodeId = requireNotNull(pinePodsEpisodeId),
        episodeTitle = title,
        podcastName = podcastName,
        artworkUrl = artworkUrl,
        mediaUrl = mediaUrl,
        durationSeconds = durationSeconds,
        listenDurationSeconds = listenedSeconds,
        completed = completed,
        description = description,
        publishedAt = publishedAt,
        downloaded = downloaded,
        refreshedAtEpochMs = refreshedAtEpochMs,
    )

/** [SyncStore.promoteDeferredEpisodeIntents] did nothing because the database is quarantined. */
internal const val PROMOTION_REFUSED = -1
