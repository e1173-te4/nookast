package ru.e1173.nookast.core.sync

import android.app.Application
import androidx.room.Room
import androidx.room.RoomDatabase
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ru.e1173.nookast.data.local.SyncDatabase

/**
 * BL-051 without a device: no statement of a large delivery binds more than the 999 variables of
 * Android 11. The SQLite here accepts more, so this counts them; the real limit is proven by
 * `LargeQueueSqliteTest` in androidTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LargeQueueChunksTest {
    @Test
    fun aLargeDeliveryIsConfirmedInChunks() = runBlocking {
        val statements = CopyOnWriteArrayList<Pair<String, Int>>()
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), SyncDatabase::class.java)
            .setQueryCallback(
                RoomDatabase.QueryCallback { sql, _ -> statements += sql to sql.count { it == '?' } },
                Runnable::run,
            )
            .build()
        try {
            val repository = SyncRepository(database, AndroidSyncClock(RuntimeEnvironment.getApplication()))
            (1..COUNT).forEach { id ->
                database.syncV8Dao().insertQueueIntent(QueueIntent.Add(id, QueueAnchor.LAST, id.toLong(), "op-$id").toEntity())
            }
            repository.confirmQueue((1..COUNT).map { "op-$it" }, (1..COUNT).toList())
            assertEquals(0, repository.queueIntents().size)
            val deletes = statements.filter { it.first.startsWith("DELETE FROM queue_intents") }.map { it.second }
            assertEquals(listOf(500, 500, 200), deletes)
            assertTrue("a statement binds ${statements.maxOf { it.second }}", statements.all { it.second <= 999 })
        } finally {
            database.close()
        }
    }

    private companion object {
        const val COUNT = 1_200
    }
}
