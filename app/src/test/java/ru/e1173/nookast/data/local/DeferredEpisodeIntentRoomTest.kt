package ru.e1173.nookast.data.local

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.sync.ProgressCause
import ru.e1173.nookast.sync.ProgressMutation
import ru.e1173.nookast.sync.QueueMutation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class DeferredEpisodeIntentRoomTest {
    private lateinit var database: SyncDatabase
    private lateinit var store: SyncStore

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SyncDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = SyncStore(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun deferredDaoKeepsOnlyNewestIntentPerKind() = runTest {
        val key = rssEpisodeCacheKey(12, "guid", "", "Episode", "2026-10-18")

        // Since v8 the counter orders intents: the later action wins, whatever its time says.
        assertTrue(store.stageDeferredSaved(key, true, createdAtEpochMs = 20))
        assertTrue(store.stageDeferredSaved(key, false, createdAtEpochMs = 10))

        val saved = database.deferredEpisodeIntentDao().getForEpisode(key).single()
        assertEquals(false, saved.desiredState)
    }

    @Test
    fun resolvedEpisodePromotesEveryServerIntentIntoOrdinaryOutboxes() = runTest {
        val key = rssEpisodeCacheKey(12, "guid", "", "Episode", "2026-10-18")
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.stageDeferredProgress(
            episodeCacheKey = key,
            positionMs = 90_000,
            durationMs = 120_000,
            cause = ProgressCause.PAUSE,
            createdAtEpochMs = 100,
        )
        store.stageDeferredQueue(
            episodeCacheKey = key,
            desiredQueued = true,
            destinationIndex = 0,
            createdAtEpochMs = 110,
        )
        store.stageDeferredSaved(
            episodeCacheKey = key,
            desiredSaved = true,
            createdAtEpochMs = 120,
        )

        assertEquals(3, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        assertEquals(0, database.deferredEpisodeIntentDao().pendingCount())
        assertTrue(requireNotNull(database.syncV8Dao().progress(42)).dirty)
        assertEquals(listOf(42), database.queueDao().getQueue().map { it.episodeId })
        assertEquals(42, database.syncV8Dao().queueIntents().single().episodeId)
        assertEquals(true, database.savedEpisodeDao().getReady(Long.MAX_VALUE, 10).single().desiredSaved)
    }

    /** S104: the queue lost a row while the finger held another one; the place counts from the rows, not by index. */
    @Test
    fun moveLandsUnderTheRowsTheUserSawAfterTheQueueChanged() = runTest {
        listOf(1, 2, 3, 4, 5).forEach { store.enqueueQueueMutation(QueueMutation.Add(it, null, "add$it"), 100) }
        store.enqueueQueueMutation(QueueMutation.Remove(1, "gone"), 110)

        store.enqueueQueueMutation(QueueMutation.Move(4, above = listOf(1, 2), operationId = "drop"), 120)
        assertEquals(listOf(2, 4, 3, 5), queue())

        store.enqueueQueueMutation(QueueMutation.Move(5, above = listOf(1), operationId = "top"), 130)
        assertEquals(listOf(5, 2, 4, 3), queue())
    }

    /** S105: moved away and at once back, before the first move showed. */
    @Test
    fun moveBackIsNotLostWhenTheFirstMoveHasNotShownYet() = runTest {
        listOf(1, 2, 3).forEach { store.enqueueQueueMutation(QueueMutation.Add(it, null, "add$it"), 100) }

        store.enqueueQueueMutation(QueueMutation.Move(1, above = listOf(2, 3), operationId = "away"), 110)
        store.enqueueQueueMutation(QueueMutation.Move(1, above = emptyList(), operationId = "back"), 120)

        assertEquals(listOf(1, 2, 3), queue())
    }

    private suspend fun queue() = database.queueDao().getQueue().map { it.episodeId }

    @Test
    fun completionAndQueueRemovalStayAtomicWhenIdentityIsResolved() = runTest {
        val key = rssEpisodeCacheKey(12, "guid", "", "Episode", "2026-10-18")
        store.stageDeferredCompletionAndQueueRemoval(
            episodeCacheKey = key,
            positionMs = 120_000,
            durationMs = 120_000,
            createdAtEpochMs = 200,
        )

        assertEquals(2, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        val progress = requireNotNull(database.syncV8Dao().progress(42))
        assertTrue(progress.completed)
        assertEquals(SyncV8.IntentKind.COMPLETE, progress.intentKind)
        val queue = database.syncV8Dao().queueIntents().single()
        assertEquals(SyncV8.QueueKind.REMOVE, queue.kind)
        assertEquals(42, queue.episodeId)
        assertEquals(0, database.deferredEpisodeIntentDao().pendingCount())
    }

    @Test
    fun olderDeferredSavedIntentCannotOverwriteNewerAddressableIntent() = runTest {
        val key = rssEpisodeCacheKey(12, "guid", "", "Episode", "2026-10-18")
        store.stageDeferredSaved(key, desiredSaved = true, createdAtEpochMs = 100)
        store.stageSavedEpisode(
            SavedEpisodeOutboxEntity(
                episodeId = 42,
                desiredSaved = false,
                sequence = 20,
                createdAtEpochMs = 200,
            ),
        )

        assertEquals(1, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        val saved = requireNotNull(database.savedEpisodeDao().get(42))
        assertEquals(false, saved.desiredSaved)
    }

    @Test
    fun olderDeferredQueueIntentCannotRegressNewerAddressableIntent() = runTest {
        val key = rssEpisodeCacheKey(12, "guid", "", "Episode", "2026-10-18")
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.stageDeferredQueue(
            key,
            desiredQueued = true,
            destinationIndex = 0,
            createdAtEpochMs = 100,
        )
        store.enqueueQueueMutation(
            QueueMutation.Remove(
                episodeId = 42,
                operationId = "newer-remove",
            ),
            createdAtEpochMs = 200,
        )

        assertEquals(1, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        assertEquals(listOf(SyncV8.QueueKind.REMOVE), database.syncV8Dao().queueIntents().map { it.kind })
        assertTrue(database.queueDao().getQueue().isEmpty())
    }

    // --- Transfer (BL-053): the numbers of another install never beat an action made here ---

    private val key = rssEpisodeCacheKey(12, "guid", "", "Episode", "2026-10-18")

    /** An old install counted in epoch milliseconds; a fresh one starts at zero. */
    private fun transferred(kind: DeferredEpisodeIntentKind, cacheKey: String = key, sequence: Long = 1_793_000_000_000L) =
        DeferredEpisodeIntentEntity(
            episodeCacheKey = cacheKey,
            kind = kind,
            desiredState = if (kind == DeferredEpisodeIntentKind.PROGRESS) null else true,
            positionMs = if (kind == DeferredEpisodeIntentKind.PROGRESS) 90_000 else null,
            progressCause = if (kind == DeferredEpisodeIntentKind.PROGRESS) ProgressCause.PAUSE else null,
            sequence = sequence,
            createdAtEpochMs = 10,
        )

    private suspend fun waiting(kind: DeferredEpisodeIntentKind) =
        database.deferredEpisodeIntentDao().getForEpisode(key).single { it.kind == kind }

    @Test
    fun aLocalActionReplacesATransferredOne() = runTest {
        assertEquals(3, store.importDeferredIntents(DeferredEpisodeIntentKind.entries.map { transferred(it) }))

        assertTrue(store.stageDeferredSaved(key, desiredSaved = false, createdAtEpochMs = 20))
        assertTrue(store.stageDeferredQueue(key, desiredQueued = false, destinationIndex = null, createdAtEpochMs = 20))
        assertTrue(store.stageDeferredProgress(key, 30_000, 120_000, ProgressCause.PAUSE, createdAtEpochMs = 20))

        assertEquals(false, waiting(DeferredEpisodeIntentKind.SAVED).desiredState)
        assertEquals(false, waiting(DeferredEpisodeIntentKind.QUEUE).desiredState)
        assertEquals(30_000L, waiting(DeferredEpisodeIntentKind.PROGRESS).positionMs)
    }

    @Test
    fun aTransferKeepsItsOrderAndWhatIsAlreadyHere() = runTest {
        store.stageDeferredSaved(key, desiredSaved = false, createdAtEpochMs = 20)
        assertEquals(
            2,
            store.importDeferredIntents(
                listOf(
                    transferred(DeferredEpisodeIntentKind.SAVED, "rss:late", sequence = 900),
                    transferred(DeferredEpisodeIntentKind.SAVED, sequence = 800),
                    transferred(DeferredEpisodeIntentKind.SAVED, "rss:early", sequence = 700),
                ),
            ),
        )
        // A second file goes below the first.
        assertEquals(1, store.importDeferredIntents(listOf(transferred(DeferredEpisodeIntentKind.SAVED, "rss:second"))))

        val all = database.deferredEpisodeIntentDao().all()
        assertEquals(listOf("rss:second", "rss:early", "rss:late", key), all.map { it.episodeCacheKey })
        assertTrue(all.dropLast(1).all { it.sequence < 0 })
        assertEquals(false, all.last().desiredState)
    }

    @Test
    fun aTransferredIntentYieldsToNewerOrdinaryOnes() = runTest {
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.importDeferredIntents(DeferredEpisodeIntentKind.entries.map { transferred(it) })
        store.recordProgress(
            ProgressMutation(42, positionMs = 30_000, durationMs = 120_000, cause = ProgressCause.PAUSE, recordedAtEpochMs = 20),
        )
        store.stageSavedEpisode(SavedEpisodeOutboxEntity(42, desiredSaved = false, sequence = 0, createdAtEpochMs = 20))
        store.enqueueQueueMutation(QueueMutation.Remove(42, "remove"), createdAtEpochMs = 20)

        assertEquals(3, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        assertEquals(30_000L, requireNotNull(database.syncV8Dao().progress(42)).positionMs)
        assertEquals(false, requireNotNull(database.savedEpisodeDao().get(42)).desiredSaved)
        assertEquals(listOf(SyncV8.QueueKind.REMOVE), database.syncV8Dao().queueIntents().map { it.kind })
        assertEquals(0, database.deferredEpisodeIntentDao().pendingCount())
    }

    @Test
    fun aTransferredIntentIsDeliveredWhenNothingNewerExists() = runTest {
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.importDeferredIntents(DeferredEpisodeIntentKind.entries.map { transferred(it) })

        assertEquals(3, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        assertEquals(90_000L, requireNotNull(database.syncV8Dao().progress(42)).positionMs)
        assertEquals(true, requireNotNull(database.savedEpisodeDao().get(42)).desiredSaved)
        assertEquals(SyncV8.QueueKind.ADD, database.syncV8Dao().queueIntents().single().kind)
    }

    @Test
    fun aTransferredCompletionDoesNotTakeAwayAnEpisodePlayedHere() = runTest {
        store.importDeferredIntents(
            listOf(
                transferred(DeferredEpisodeIntentKind.PROGRESS, sequence = 1).copy(progressCause = ProgressCause.COMPLETE),
                transferred(DeferredEpisodeIntentKind.QUEUE, sequence = 2).copy(desiredState = false),
            ),
        )
        store.recordProgress(
            ProgressMutation(42, positionMs = 30_000, durationMs = 120_000, cause = ProgressCause.PAUSE, recordedAtEpochMs = 20),
        )

        assertEquals(2, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        assertEquals(false, requireNotNull(database.syncV8Dao().progress(42)).completed)
        assertTrue(database.syncV8Dao().queueIntents().isEmpty())
    }

    /** BL-060: a delivered change leaves its outbox, yet it is still newer than anything imported later. */
    @Test
    fun aTransferredIntentLosesToAChangeAlreadyDeliveredHere() = runTest {
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.stageSavedEpisode(SavedEpisodeOutboxEntity(42, desiredSaved = false, sequence = 0, createdAtEpochMs = 20))
        val saved = requireNotNull(database.savedEpisodeDao().get(42))
        database.savedEpisodeDao().confirmIfCurrent(42, saved.sequence)
        store.enqueueQueueMutation(QueueMutation.Remove(42, "remove"), createdAtEpochMs = 20)
        store.v8.confirmQueue(database.syncV8Dao().queueIntents().map { it.operationId }, emptyList())

        store.importDeferredIntents(
            listOf(transferred(DeferredEpisodeIntentKind.QUEUE), transferred(DeferredEpisodeIntentKind.SAVED)),
        )
        assertEquals(2, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        assertEquals(null, database.savedEpisodeDao().get(42))
        assertTrue(database.syncV8Dao().queueIntents().isEmpty())
    }

    /** What a transfer delivered is not a choice made here: a second file may still change it. */
    @Test
    fun aDeliveredTransferIsNotAChoiceMadeHere() = runTest {
        store.importDeferredIntents(listOf(transferred(DeferredEpisodeIntentKind.SAVED)))
        store.promoteDeferredEpisodeIntents(mapOf(key to 42))
        database.savedEpisodeDao().confirmIfCurrent(42, requireNotNull(database.savedEpisodeDao().get(42)).sequence)

        store.importDeferredIntents(listOf(transferred(DeferredEpisodeIntentKind.SAVED).copy(desiredState = false)))
        store.promoteDeferredEpisodeIntents(mapOf(key to 42))

        assertEquals(false, requireNotNull(database.savedEpisodeDao().get(42)).desiredSaved)
    }

    /** "Mark all played" completes without a removal; the choice also follows a merged server id. */
    @Test
    fun aCompletionOutsideTheQueueCountsAndFollowsAMergedId() = runTest {
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.recordProgress(
            ProgressMutation(41, positionMs = 120_000, durationMs = 120_000, cause = ProgressCause.COMPLETE, recordedAtEpochMs = 20),
        )
        store.v8.remapEpisodeIds(mapOf(41 to 42))

        store.importDeferredIntents(listOf(transferred(DeferredEpisodeIntentKind.QUEUE)))
        store.promoteDeferredEpisodeIntents(mapOf(key to 42))

        assertTrue(database.syncV8Dao().queueIntents().isEmpty())
    }

    /** Both actions were made here on an RSS-only episode: completed, then queued again. */
    @Test
    fun aPromotedCompletionDoesNotSwallowTheQueueActionAfterIt() = runTest {
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.stageDeferredProgress(key, 120_000, 120_000, ProgressCause.COMPLETE, createdAtEpochMs = 10)
        store.stageDeferredQueue(key, desiredQueued = true, destinationIndex = null, createdAtEpochMs = 20)

        assertEquals(2, store.promoteDeferredEpisodeIntents(mapOf(key to 42)))

        assertEquals(SyncV8.QueueKind.ADD, database.syncV8Dao().queueIntents().single().kind)
    }

    /** Completing here takes the episode out of the queue, also when it was not in it. */
    @Test
    fun aTransferredAddDoesNotBringBackAnEpisodeCompletedHere() = runTest {
        database.offlineCacheDao().upsertEpisodes(listOf(pinePodsEpisode()))
        store.v8.complete(42, 120_000, null)

        store.importDeferredIntents(listOf(transferred(DeferredEpisodeIntentKind.QUEUE)))
        store.promoteDeferredEpisodeIntents(mapOf(key to 42))

        assertTrue(database.syncV8Dao().queueIntents().isEmpty())
    }

    /** Rows written by a transfer before 1.2.8 still carry the numbers of the other install. */
    @Test
    fun anOlderTransferIsHealedByTheNextActionAndAtPromotion() = runTest {
        val dao = database.deferredEpisodeIntentDao()
        dao.stage(transferred(DeferredEpisodeIntentKind.SAVED))
        assertTrue(store.stageDeferredSaved(key, desiredSaved = false, createdAtEpochMs = 20))
        assertEquals(false, waiting(DeferredEpisodeIntentKind.SAVED).desiredState)

        dao.stage(transferred(DeferredEpisodeIntentKind.SAVED, "rss:other"))
        store.stageSavedEpisode(SavedEpisodeOutboxEntity(43, desiredSaved = false, sequence = 0, createdAtEpochMs = 20))
        assertEquals(1, store.promoteDeferredEpisodeIntents(mapOf("rss:other" to 43)))
        assertEquals(false, requireNotNull(database.savedEpisodeDao().get(43)).desiredSaved)
    }

    private fun pinePodsEpisode() = PodcastEpisodeCacheEntity(
        cacheKey = "pinepods:42",
        podcastId = 12,
        pinePodsEpisodeId = 42,
        guid = "guid",
        source = PodcastCacheSource.PINEPODS,
        title = "Episode",
        description = "Description",
        publishedAt = "2026-10-18",
        durationSeconds = 120,
        listenedSeconds = 0.0,
        completed = false,
        podcastName = "Show",
        artworkUrl = "https://example.test/art.jpg",
        mediaUrl = "https://example.test/episode.mp3",
        downloaded = false,
        refreshedAtEpochMs = 100,
    )
}
