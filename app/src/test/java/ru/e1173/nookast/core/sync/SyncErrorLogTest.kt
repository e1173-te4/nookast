package ru.e1173.nookast.core.sync

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import ru.e1173.nookast.data.remote.QueueLoadError
import ru.e1173.nookast.ui.loadErrorAfterPass
import ru.e1173.nookast.ui.syncLoadError

class SyncErrorLogTest {
    private val secret = "https://pods.example/api?api_key=secret"

    @Test
    fun aLineHoldsThePlaceAndTheClassesButNoMessage() {
        val lines = mutableListOf<String>()
        val log = SyncErrorLog { lines += it }
        log.record("pass", IllegalStateException(secret, IOException(secret)))
        log.record("queue read", SyncCallException(SyncFailure.TRANSIENT, 502, secret, cause = IOException(secret)))
        assertEquals(
            listOf(
                "place=pass failure=INTERNAL error=IllegalStateException>IOException",
                "place=queue read failure=TRANSIENT http=502 error=SyncCallException>IOException",
            ),
            lines,
        )
    }

    @Test
    fun onlyTheAppsOwnErrorIsKeptForTheReport() {
        val log = SyncErrorLog()
        log.record("queue read", SyncCallException(SyncFailure.TRANSIENT))
        assertNull(log.latestInternal)
        log.record("pass", IllegalStateException())
        assertEquals("place=pass failure=INTERNAL error=IllegalStateException", log.latestInternal)
    }

    @Test
    fun theSameErrorIsWrittenOnceInTenMinutes() {
        var now = 1_000L
        val lines = mutableListOf<String>()
        val log = SyncErrorLog({ now }) { lines += it }
        repeat(5) { log.record("queue read", SyncCallException(SyncFailure.TRANSIENT)) }
        assertEquals(1, lines.size)
        log.record("queue read", SyncCallException(SyncFailure.TRANSIENT, 502))
        log.record("server settings", SyncCallException(SyncFailure.TRANSIENT, 502))
        assertEquals(3, lines.size)
        now += 10 * 60_000L
        log.record("queue read", SyncCallException(SyncFailure.TRANSIENT, 502))
        assertEquals(4, lines.size)
    }

    @Test
    fun aBrokenJournalDoesNotFailTheCaller() = SyncErrorLog { error("disk full") }.record("pass", IOException())

    @Test
    fun theScreenNeverCallsAnAppErrorANetworkOne() {
        assertEquals(QueueLoadError.APP, syncLoadError(null))
        assertEquals(QueueLoadError.AUTHENTICATION, syncLoadError(SyncReport(stoppedBy = SyncFailure.AUTH)))
        assertNull(syncLoadError(SyncReport(failures = mapOf("saved:1" to SyncFailure.TRANSIENT))))
    }

    /** BL-059: offline the screen neither says "server available" nor keeps the error after a good pass. */
    @Test
    fun anUnreadQueueShowsUntilThePassThatReadsIt() {
        val report = SyncReport(failures = mapOf(QUEUE_READ to SyncFailure.TRANSIENT))
        assertEquals(QueueLoadError.NETWORK, syncLoadError(report))
        assertEquals(QueueLoadError.SERVER, syncLoadError(SyncReport(failures = mapOf(QUEUE_READ to SyncFailure.PERMANENT))))

        val offline = SyncStatus(lastFailure = SyncFailure.TRANSIENT, queueFailure = SyncFailure.TRANSIENT)
        assertEquals(QueueLoadError.NETWORK, loadErrorAfterPass(null, offline))
        assertEquals(QueueLoadError.NETWORK, loadErrorAfterPass(QueueLoadError.NETWORK, SyncStatus()))
        assertNull(loadErrorAfterPass(QueueLoadError.NETWORK, SyncStatus(lastSuccessWallMs = 1)))
    }

    @Test
    fun anAppErrorLastsUntilAPassEndsDifferently() {
        val failed = SyncStatus(lastFailure = SyncFailure.INTERNAL)
        assertEquals(QueueLoadError.APP, loadErrorAfterPass(null, failed))
        assertEquals(QueueLoadError.APP, loadErrorAfterPass(QueueLoadError.APP, failed.copy(running = true)))
        assertNull(loadErrorAfterPass(QueueLoadError.APP, SyncStatus(lastSuccessWallMs = 1)))
        assertNull(loadErrorAfterPass(QueueLoadError.APP, SyncStatus(lastFailure = SyncFailure.TRANSIENT)))
        val revoked = SyncStatus(lastFailure = SyncFailure.AUTH, needsSignIn = true)
        assertEquals(QueueLoadError.AUTHENTICATION, loadErrorAfterPass(QueueLoadError.NETWORK, revoked))
        assertNull(loadErrorAfterPass(QueueLoadError.AUTHENTICATION, SyncStatus(lastSuccessWallMs = 1)))
        // A change that waits for its next attempt keeps its error, and a quarantined pass is no success.
        assertFalse(SyncStatus(lastSuccessWallMs = 1, held = true).succeeded)
        assertFalse(SyncStatus(lastSuccessWallMs = 1, quarantined = true).succeeded)
    }

    /** An unreachable podcast host must not cover the last real error of the app in the report. */
    @Test
    fun `an expected failure is written down but is no error of the app`() {
        val lines = mutableListOf<String>()
        val log = SyncErrorLog({ 0L }) { lines += it }
        log.record("pass", IllegalStateException("x"))
        val internal = log.latestInternal
        log.recordExpected("download", java.io.IOException("host.example"))
        assertEquals(internal, log.latestInternal)
        assertEquals("place=download failure=EXPECTED error=IOException", lines.last())
    }
}
