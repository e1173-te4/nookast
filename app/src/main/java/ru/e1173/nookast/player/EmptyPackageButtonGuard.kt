package ru.e1173.nookast.player

import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * BL-023 (DEC-080, Q-36 option 1): a media button that arrives with an empty package name must not
 * take the app down.
 *
 * On Android 11 `cmd media_session dispatch` sends its keys with an empty package name (AOSP
 * android11-release, MediaShellCommand.java:50 and :120). media3 1.11.1 on API 28+ builds a
 * `RemoteUserInfo` from it in `MediaSessionLegacyStub.onMediaButtonEvent`, before any app callback,
 * and that constructor throws. The app owns no hook between the system session and media3, so the
 * guard sits on the main looper: it swallows exactly this exception, records it and keeps looping.
 * The button is lost; nothing else changes, since media3 throws before it acts on the key.
 *
 * Everything else is rethrown untouched, so real crashes still reach the crash report.
 */
internal object EmptyPackageButtonGuard {
    private var installed = false

    /** Installs once, on the main thread, before the media session exists (a restart must be covered too). */
    fun install(onSwallowed: (IllegalArgumentException) -> Unit) {
        if (installed || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        // Robolectric drives the main looper itself: a nested loop would never return there.
        if (Build.FINGERPRINT == "robolectric") return
        installed = true
        Handler(Looper.getMainLooper()).post {
            while (true) {
                try {
                    Looper.loop()
                    return@post
                } catch (error: IllegalArgumentException) {
                    if (!isEmptyPackageButton(error)) throw error
                    onSwallowed(error)
                }
            }
        }
    }

    /**
     * Whether [error] is the empty-package media button and nothing else. Matched on what R8 cannot
     * rename: the message of media3's `RemoteUserInfo` and the framework's session callback frame.
     */
    internal fun isEmptyPackageButton(error: Throwable): Boolean =
        error is IllegalArgumentException &&
            error.message == EMPTY_PACKAGE_MESSAGE &&
            error.stackTrace.any { it.className == FRAMEWORK_SESSION_HANDLER && it.methodName == "handleMessage" }

    internal const val EMPTY_PACKAGE_MESSAGE = "packageName should be nonempty"
    internal const val FRAMEWORK_SESSION_HANDLER = "android.media.session.MediaSession\$CallbackMessageHandler"
}
