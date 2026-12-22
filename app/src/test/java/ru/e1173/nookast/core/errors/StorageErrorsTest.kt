package ru.e1173.nookast.core.errors

import android.app.Application
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** BL-055: a full disk or a refused statement must not close the app, a bug still must. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class)
class StorageErrorsTest {
    private val recorded = mutableListOf<String>()
    private val crashed = mutableListOf<Throwable>()
    private var notices = 0
    private var now = 0L
    private val errors = StorageErrors(
        record = { place, error -> recorded += "$place ${error.javaClass.simpleName}" },
        notifyLostAction = { notices++ },
        crash = { crashed += it },
        elapsedMs = { now },
    )

    @Test
    fun `a full disk is recorded and the scope goes on`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + errors.handler("player write"))
        var later = false
        joinAll(
            scope.launch { throw SQLiteFullException("disk full") },
            scope.launch { later = true },
        )
        assertEquals(listOf("player write SQLiteFullException"), recorded)
        assertTrue(later)
        assertTrue(crashed.isEmpty())
        assertEquals("background work does not disturb the user", 0, notices)
    }

    @Test
    fun `a bug still reaches the crash report`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + errors.actionHandler("library"))
        scope.launch { error("a bug") }.join()
        assertEquals(1, crashed.size)
        assertTrue(recorded.isEmpty())
        assertEquals(0, notices)
    }

    @Test
    fun `a lost action is told once in ten seconds`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + errors.actionHandler("library"))
        repeat(3) { scope.launch { throw SQLiteDiskIOException("io") }.join() }
        assertEquals(1, notices)
        now += StorageErrors.NOTICE_EVERY_MS
        scope.launch { throw IOException("io") }.join()
        assertEquals(2, notices)
        assertEquals(4, recorded.size)
    }

    @Test
    fun `a wrapped storage error is still one`() {
        assertTrue(isStorageError(IllegalStateException(RuntimeException(SQLiteFullException("full")))))
        assertFalse(isStorageError(IllegalStateException("other")))
    }

    @Test
    fun `a query a screen lives on comes back after a storage error, a bug ends it`() = runTest {
        var tries = 0
        val rows = flow {
            if (tries++ == 0) throw SQLiteDiskIOException("disk") else emit("queue")
        }.survivingStorageErrors({ place, error -> recorded += "$place ${error.javaClass.simpleName}" }, "library")
        assertEquals("queue", rows.first())
        assertEquals(QUERY_AGAIN_MS, currentTime)
        assertEquals(listOf("library SQLiteDiskIOException"), recorded)

        val broken = flow<String> { error("bug") }.survivingStorageErrors({ _, _ -> }, "library")
        assertTrue(kotlin.runCatching { broken.first() }.exceptionOrNull() is IllegalStateException)
    }
}
