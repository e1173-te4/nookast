package ru.e1173.nookast.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmptyPackageButtonGuardTest {
    private fun thrownAt(error: Throwable, vararg frames: Pair<String, String>): Throwable = error.apply {
        stackTrace = frames.map { (cls, method) -> StackTraceElement(cls, method, null, -1) }.toTypedArray()
    }

    private val sessionFrames = arrayOf(
        "a.b.c" to "<init>",
        "android.media.session.MediaSession\$CallbackMessageHandler" to "handleMessage",
        "android.os.Handler" to "dispatchMessage",
    )

    @Test
    fun `the empty-package button from the framework session is the one swallowed`() {
        val error = thrownAt(IllegalArgumentException("packageName should be nonempty"), *sessionFrames)
        assertTrue(EmptyPackageButtonGuard.isEmptyPackageButton(error))
    }

    @Test
    fun `the same message elsewhere still crashes`() {
        val error = thrownAt(
            IllegalArgumentException("packageName should be nonempty"),
            "ru.e1173.nookast.ui.Something" to "onClick",
            "android.os.Handler" to "dispatchMessage",
        )
        assertFalse(EmptyPackageButtonGuard.isEmptyPackageButton(error))
    }

    @Test
    fun `another error in the session callback still crashes`() {
        assertFalse(EmptyPackageButtonGuard.isEmptyPackageButton(thrownAt(IllegalArgumentException("bad seek"), *sessionFrames)))
        assertFalse(EmptyPackageButtonGuard.isEmptyPackageButton(thrownAt(IllegalStateException("packageName should be nonempty"), *sessionFrames)))
    }
}
