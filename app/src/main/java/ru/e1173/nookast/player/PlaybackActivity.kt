package ru.e1173.nookast.player

/**
 * What the player is doing, for parts of the app that must not disturb it (the updater, user
 * 2.11.2026: install only when nothing plays and no car is connected). Written by [PlaybackService].
 */
internal object PlaybackActivity {
    @Volatile
    var playing: Boolean = false
        internal set(value) {
            if (field && !value) pausedAtElapsedMs = android.os.SystemClock.elapsedRealtime()
            field = value
        }

    /** When playback last stopped (elapsed realtime), or 0: a fresh pause may be resumed any moment. */
    @Volatile
    var pausedAtElapsedMs: Long = 0L
        private set

    /** The episode the player has loaded, playing or paused: the download cleanup never touches it. */
    @Volatile
    var openEpisodeId: Int? = null
        internal set

    /** The episode after which nothing starts by itself ([FinishedInPlace]): Up next then names no next one. */
    @Volatile
    var stopsAfterEpisodeId: Int? = null
        internal set

    /** What the service made of its latest error: the HTTP status does not cross the session, a 404 has its own words. */
    @Volatile
    internal var lastErrorKind: PlaybackErrorKind? = null

    /** The episode that has ended and waits in the player. */
    @Volatile
    var finishedEpisodeId: Int? = null
        internal set

    /**
     * Ends the current episode where it is, as if it had played out ([FinishedInPlace.finishHere]); false when the
     * queue goes on instead. Set while the service lives, called on the main thread.
     */
    var finishCurrentHere: (() -> Boolean)? = null
        internal set

    /** Car controllers (Android Auto and head units) connected to the media session right now. */
    private val carControllers = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val carConnected: Boolean get() = carControllers.isNotEmpty()

    internal fun controllerConnected(key: String, packageName: String) {
        if (CAR_PACKAGES.any(packageName::startsWith)) carControllers += key
    }

    internal fun controllerDisconnected(key: String) {
        carControllers -= key
    }

    private val CAR_PACKAGES = listOf(
        "com.google.android.projection.gearhead",
        "com.google.android.apps.automotive",
        "com.android.car",
        "com.desaysv",
    )
}
