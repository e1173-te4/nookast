package ru.e1173.nookast.sync

import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.e1173.nookast.core.sync.SyncFailure
import ru.e1173.nookast.core.sync.SyncReport

/** BL-056: the background run asks the same question before and after the pass. */
class OutboxDeliveryTest {
    private val errors = mutableListOf<String>()
    private var passes = 0
    private var skipDeliveries = 0

    private suspend fun run(
        pending: suspend (Int) -> Boolean,
        attempt: Int = 0,
        report: () -> SyncReport = { SyncReport() },
    ): SyncWorkerDecision {
        var asked = 0
        return OutboxDelivery(
            pending = { pending(asked++) },
            pass = { passes++; report() },
            afterPass = { skipDeliveries++ },
            onError = { place, error -> errors += "$place ${error.javaClass.simpleName}" },
        ).run(attempt)
    }

    @Test
    fun `nothing pending means no network`() = runTest {
        assertEquals(SyncWorkerDecision.SUCCESS, run(pending = { false }))
        assertEquals(0, passes)
    }

    @Test
    fun `what the server did not take is tried again`() = runTest {
        assertEquals(SyncWorkerDecision.RETRY, run(pending = { true }))
        assertEquals(1, passes)
        assertEquals(1, skipDeliveries)
    }

    @Test
    fun `a delivered outbox ends the run`() = runTest {
        assertEquals(SyncWorkerDecision.SUCCESS, run(pending = { it == 0 }))
    }

    @Test
    fun `an error of the pass is written down and tried again, but not for ever`() = runTest {
        val broken: () -> SyncReport = { throw IOException("disk") }
        assertEquals(SyncWorkerDecision.RETRY, run(pending = { true }, report = broken))
        assertEquals(SyncWorkerDecision.SUCCESS, run(pending = { true }, attempt = 8, report = broken))
        assertEquals(List(2) { "background delivery IOException" }, errors)
        assertEquals(0, skipDeliveries)
    }

    @Test
    fun `an unanswered check is not an empty outbox`() = runTest {
        assertEquals(SyncWorkerDecision.RETRY, run(pending = { throw IOException("disk") }))
        assertEquals(1, passes)
    }

    @Test
    fun `a stopped account waits for the user and skips are not sent`() = runTest {
        assertEquals(
            SyncWorkerDecision.SUCCESS,
            run(pending = { true }, report = { SyncReport(stoppedBy = SyncFailure.AUTH) }),
        )
        run(pending = { true }, report = { SyncReport(quarantined = true) })
        assertEquals(0, skipDeliveries)
    }
}
