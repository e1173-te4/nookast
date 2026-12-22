package ru.e1173.nookast.core.sync

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.Bundle
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.e1173.nookast.data.local.PodcastCacheSource
import ru.e1173.nookast.data.local.PodcastEpisodeCacheEntity
import ru.e1173.nookast.data.local.SyncDatabase

/**
 * BL-051: a queue delivery confirms every intent at once, and "select all" in a podcast has no
 * limit. Android 11's SQLite refuses a statement with more than 999 variables; the SQLite of the
 * JVM tests allows far more, so only a device shows the failure. Run by hand on API 30, with
 * nothing but this class (the other classes here write the app's own data):
 * `am instrument -w -e class ru.e1173.nookast.core.sync.LargeQueueSqliteTest …`.
 */
@RunWith(AndroidJUnit4::class)
class LargeQueueSqliteTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var database: SyncDatabase
    private lateinit var repository: SyncRepository

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(instrumentation.targetContext, SyncDatabase::class.java).build()
        repository = SyncRepository(
            database,
            object : SyncClock {
                override fun elapsedRealtimeMs() = 1_000L
                override fun wallTimeMs() = 1_793_000_000_000L
                override fun bootCount() = 1
            },
        )
    }

    @After
    fun tearDown() = database.close()

    /** What this SQLite really allows; the numbers go to the runner as `bl051.*`. */
    @Test
    fun reportsTheVariableLimit() {
        val db = SQLiteDatabase.create(null)
        val version = db.rawQuery("SELECT sqlite_version()", null).use { it.moveToFirst(); it.getString(0) }
        val limit = listOf(999, 1_000, 32_766, 32_767).associateWith { count ->
            try {
                db.compileStatement("SELECT 1 WHERE 1 IN (${List(count) { "?" }.joinToString(",")})").close()
                true
            } catch (_: SQLiteException) {
                false
            }
        }
        db.close()
        instrumentation.sendStatus(0, Bundle().apply { putString("bl051.sqlite", version); putString("bl051.allowed", limit.toString()) })
        assertTrue(limit.getValue(999))
        assumeTrue("only Android 11 and older have the low limit", android.os.Build.VERSION.SDK_INT <= 30)
        assertFalse(limit.getValue(1_000))
    }

    @Test
    fun confirmsALargeDelivery() = runBlocking {
        val intents = seed()
        repository.confirmQueue(intents.map { it.operationId }, (1..COUNT).toList())
        assertEquals(0, repository.queueIntents().size)
        assertEquals((1..COUNT).toList(), repository.localQueue())
    }

    @Test
    fun dropsManySupersededIntents() = runBlocking {
        repository.dropQueueIntents(seed())
        assertEquals(0, repository.queueIntents().size)
    }

    @Test
    fun movesManyIntentsToTheDeadLetter() = runBlocking {
        repository.deadLetterQueueIntents(seed(), SyncFailure.PERMANENT, "TEST")
        assertEquals(0, repository.queueIntents().size)
        assertEquals(COUNT, repository.deadLetterCount())
    }

    @Test
    fun unsubscribesFromAPodcastWithManyQueuedEpisodes() = runBlocking {
        seed()
        database.offlineCacheDao().upsertEpisodes((1..COUNT).map(::episode))
        repository.confirmPodcastRemoval("removal", PODCAST)
        assertEquals(0, repository.queueIntents().size)
    }

    private suspend fun seed(): List<QueueIntent> {
        (1..COUNT).forEach { id ->
            database.syncV8Dao().insertQueueIntent(QueueIntent.Add(id, QueueAnchor.LAST, id.toLong(), "op-$id").toEntity())
        }
        return repository.queueIntents().also { assertEquals(COUNT, it.size) }
    }

    private fun episode(id: Int) = PodcastEpisodeCacheEntity(
        cacheKey = "pinepods:$id",
        podcastId = PODCAST,
        pinePodsEpisodeId = id,
        guid = "guid-$id",
        source = PodcastCacheSource.PINEPODS,
        title = "Episode $id",
        description = "",
        publishedAt = "2026-10-18",
        durationSeconds = 120,
        listenedSeconds = 0.0,
        completed = false,
        podcastName = "Show",
        artworkUrl = "",
        mediaUrl = "https://example.test/$id.mp3",
        downloaded = false,
        refreshedAtEpochMs = 100,
    )

    private companion object {
        const val COUNT = 1_200
        const val PODCAST = 12
    }
}
