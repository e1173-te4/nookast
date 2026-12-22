package ru.e1173.nookast.core.sync

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.room.Room
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import ru.e1173.nookast.auth.AuthSession
import ru.e1173.nookast.data.local.SyncDatabase

/** BL-052: a database error neither stops the synchronization loop nor closes the app, and it is recorded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncSchedulerFailureTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private lateinit var database: SyncDatabase
    private lateinit var repository: SyncRepository
    private val passes = AtomicInteger()
    private val armed = AtomicInteger()
    private val journal = CopyOnWriteArrayList<String>()
    private val reported = AtomicInteger()
    private val errors = SyncErrorLog { journal += it }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, SyncDatabase::class.java).allowMainThreadQueries().build()
        repository = SyncRepository(database, AndroidSyncClock(context))
    }

    @After
    fun tearDown() = database.close()

    private fun scheduler(session: suspend () -> AuthSession? = { passes.incrementAndGet(); null }) = SyncScheduler(
        context,
        SyncEngine(repository, PinePodsSyncApi(), session = session),
        repository,
        onError = { place, error ->
            errors.record(place, error)
            reported.incrementAndGet()
        },
        armInsurance = { armed.incrementAndGet() },
    )

    private fun breakTable(name: String) = runBlocking {
        repository.account() // opens the database
        database.openHelper.writableDatabase.execSQL("DROP TABLE $name")
    }

    private fun eventually(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue(message, condition())
    }

    @Test
    fun theLoopOutlivesADatabaseErrorInTheInsuranceCheck() {
        breakTable("playback_progress")
        val scheduler = scheduler()
        scheduler.start()
        eventually("the account check never ran") { passes.get() >= 1 }
        repeat(2) { turn ->
            val before = passes.get()
            val recorded = reported.get()
            scheduler.requestSync()
            eventually("the loop stopped after error ${turn + 1}") { passes.get() > before && reported.get() > recorded }
        }
        assertEquals(setOf("place=pending check failure=INTERNAL error=SQLiteException"), journal.toSet())
        eventually("what could not be checked was left without insurance") { armed.get() >= 1 }
    }

    @Test
    fun aReturningNetworkSyncsEvenWhenTheBackoffCannotBeCleared() {
        breakTable("sync_backoff")
        val scheduler = scheduler()
        scheduler.start()
        eventually("the account check never ran") { passes.get() >= 1 }
        // Let the passes of the start settle, so the next one can only come from the network.
        Thread.sleep(300)
        val before = passes.get()
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network: Network = ShadowNetwork.newInstance(7)
        shadowOf(connectivity).networkCallbacks.forEach { it.onCapabilitiesChanged(network, capabilities) }
        eventually("the returning network did not wake the engine") { passes.get() > before }
        assertEquals(listOf("place=backoff reset failure=INTERNAL error=SQLiteException"), journal.toList())
    }

    @Test
    fun aFailedPassIsTheAppsErrorAndIsRecorded() = runBlocking {
        val scheduler = scheduler(session = { throw IllegalStateException("https://pods.example?api_key=secret") })
        assertNull(scheduler.flushNow())
        assertEquals(SyncFailure.INTERNAL, scheduler.status.value.lastFailure)
        assertFalse(scheduler.status.value.running)
        // Coroutines may wrap the error in a copy of itself, so only the start of the chain is fixed.
        assertTrue(journal.single(), journal.single().startsWith("place=pass failure=INTERNAL error=IllegalStateException"))
        assertFalse(journal.single().contains("secret"))
        assertEquals(journal.single(), errors.latestInternal)
    }

    /** The first pass of the new session may fail for its own reasons; the old refusal must be gone by then. */
    @Test
    fun aNewSessionForgetsWhatTheOldKeyWasRefused() = runBlocking {
        val scheduler = scheduler(session = { throw IllegalStateException() })
        scheduler.flushNow()
        assertEquals(SyncFailure.INTERNAL, scheduler.status.value.lastFailure)
        scheduler.onSessionChanged()
        assertNull(scheduler.status.value.lastFailure)
        assertFalse(scheduler.status.value.needsSignIn)
    }

    @Test
    fun cancellingTheFlushIsNotAnError() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val scheduler = scheduler(session = { entered.complete(Unit); awaitCancellation() })
        val flush = async { scheduler.flushNow() }
        entered.await()
        flush.cancelAndJoin()
        assertTrue(flush.isCancelled)
        assertFalse(scheduler.status.value.running)
        assertTrue(journal.isEmpty())

        assertNull(withTimeoutOrNull(50) { scheduler.flushNow() })
        assertFalse(scheduler.status.value.running)
        assertTrue(journal.isEmpty())
    }

    @Test
    fun aCancellationThatIsNotTheCallersIsAnError() = runBlocking {
        val scheduler = scheduler(session = { throw CancellationException("closed database") })
        assertNull(scheduler.flushNow())
        assertEquals(1, journal.size)
        assertTrue(journal.single().startsWith("place=pass failure=INTERNAL"))
    }
}
