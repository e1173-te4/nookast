package ru.e1173.nookast.diagnostics

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An ANR or a native crash is offered as a report on the next start (user, 7.12.2026). */
class ExitReasonReportsTest {
    private val process = "ru.e1173.nookast"

    private fun exit(reason: Int, at: Long, processName: String = process) =
        ExitRecord(reason, at, processName, description = null, status = 0, pssKb = 0, rssKb = 0)

    private val now = 10 * MAX_EXIT_AGE_MS

    private fun choose(records: List<ExitRecord>, handled: Long = 1L, saved: Boolean = false) =
        reportableExit(records, process, handled, now, saved)

    @Test
    fun anAnrIsOffered() {
        assertEquals(ExitKind.FROZE, choose(listOf(exit(ApplicationExitInfo.REASON_ANR, now - 200)))?.second)
    }

    @Test
    fun aNativeCrashIsOffered() {
        assertEquals(ExitKind.NATIVE_CRASH, choose(listOf(exit(ApplicationExitInfo.REASON_CRASH_NATIVE, now - 200)))?.second)
    }

    @Test
    fun aJavaCrashIsOfferedOnlyWhenTheHandlerSavedNothing() {
        val crash = listOf(exit(ApplicationExitInfo.REASON_CRASH, now - 200))
        assertNull(choose(crash, saved = true))
        assertEquals(ExitKind.CRASH, choose(crash)?.second)
        // The first run with this check: an old crash's report may have been read already.
        assertNull(choose(crash, handled = 0L))
    }

    @Test
    fun anAnrBeforeAQuietRestartIsStillOffered() {
        // A media client started the service again after the ANR, and that run was killed plainly.
        val exits = listOf(exit(ApplicationExitInfo.REASON_LOW_MEMORY, now - 100), exit(ApplicationExitInfo.REASON_ANR, now - 200))
        assertEquals(ExitKind.FROZE, choose(exits)?.second)
    }

    @Test
    fun aHandledExitIsNotOfferedAgain() {
        assertNull(choose(listOf(exit(ApplicationExitInfo.REASON_ANR, now - 200)), handled = now - 200))
    }

    @Test
    fun anOldExitIsNotOffered() {
        assertNull(choose(listOf(exit(ApplicationExitInfo.REASON_ANR, now - MAX_EXIT_AGE_MS - 1)), handled = 0L))
    }

    @Test
    fun otherProcessesAreIgnored() {
        val exits = listOf(exit(ApplicationExitInfo.REASON_ANR, now - 100, "$process:other"), exit(ApplicationExitInfo.REASON_EXIT_SELF, now - 200))
        assertNull(choose(exits))
    }

    @Test
    fun theMainThreadLeadsTheTrace() {
        val trace = """
            ----- pid 42 at 2026-12-07 -----
            Cmd line: ru.e1173.nookast

            "Signal Catcher" daemon prio=10 tid=4 Runnable
              at a.b(c)

            "main" prio=5 tid=1 Runnable
              at ru.e1173.nookast.ui.Slow.compose(Slow.kt:1)

            "DefaultDispatcher-worker-1" daemon prio=5 tid=20 Waiting
        """.trimIndent()
        val sorted = mainThreadFirst(trace)
        assertTrue(sorted, sorted.startsWith("\"main\" prio=5 tid=1 Runnable\n  at ru.e1173.nookast.ui.Slow"))
        assertTrue(sorted.contains("\"Signal Catcher\""))
        assertTrue(sorted.contains("DefaultDispatcher-worker-1"))
    }
}
