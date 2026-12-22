package ru.e1173.nookast.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Diagnostics name what failed without addresses or server text (CYCLE-1.2.8 §1.2). */
class DeviceDiagnosticsLinesTest {
    @Test
    fun `a queue dead letter shows its episode, kind and code`() {
        val line = DeviceDiagnostics.deadLetterLine(
            aggregate = "queue",
            aggregateKey = "op-7f3a",
            category = "PERMANENT",
            reasonCode = "EPISODE_DELETED",
            attempts = 2,
            payloadJson = """{"intent":"Add(episodeId=12952, anchor=Top, counter=4, operationId=op-7f3a)"}""",
        )

        assertEquals("dead letter queue id=12952 PERMANENT EPISODE_DELETED attempts=2", line)
    }

    @Test
    fun `a key that is not a number is not printed`() {
        val line = DeviceDiagnostics.deadLetterLine("saved", "https://host.example/feed?api_key=x", "PERMANENT", "HTTP_404", 1)

        assertEquals("dead letter saved id=- PERMANENT HTTP_404 attempts=1", line)
    }

    @Test
    fun `server text in the reason is not printed`() {
        val line = DeviceDiagnostics.deadLetterLine("progress", "12952", "PERMANENT", "<html>Blocked by proxy at host.example/feed</html>", 3)

        assertEquals("dead letter progress id=12952 PERMANENT other attempts=3", line)
    }

    @Test
    fun `a failing feed shows its podcast id and the days since it last refreshed`() {
        val now = 40L * 86_400_000L
        assertEquals("feed podcast=31 error=NETWORK ok=37d ago", DeviceDiagnostics.failingFeedLine(31, "NETWORK", 3L * 86_400_000L, now))
        val never = DeviceDiagnostics.failingFeedLine(null, "SERVER", null, now)
        assertEquals("feed podcast=- error=SERVER ok=never", never)
        assertFalse(never.contains("http"))
    }
}
