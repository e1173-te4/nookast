package ru.e1173.nookast.core.sync

import java.util.UUID

/**
 * The playback session the user is engaged in right now (docs/SYNC.md §5.2). PlaybackService opens
 * a session when an episode really starts playing and closes it when playback stops for good.
 * Passive progress carries the session ID; the engine treats intents from other sessions as stale
 * and checks them against the server before sending (§5.5).
 */
object PlaybackSessions {
    @Volatile
    var current: String? = null
        private set

    @Volatile
    private var episodeId: Int? = null

    /**
     * The number of the unbroken stretch of sound going on now, or null in silence. A pause leaves
     * the session open for the next Play, but while it lasts another device may go on, so the
     * engine checks the server before the first report of each stretch (§5.5, BL-068).
     */
    @Volatile
    var soundRun: Int? = null
        private set

    private var runs = 0

    /** Sound started; called after [engage], so an old session is never taken for a live one. */
    @Synchronized
    fun sound() {
        if (soundRun == null) soundRun = ++runs
    }

    /** Sound stopped: a pause, buffering or the end of the service. */
    @Synchronized
    fun silence() {
        soundRun = null
    }

    /** [mediaId] is heard now. An RSS-only item has no session: the previous episode's one is over. */
    fun playing(mediaId: String?) {
        val episode = mediaId?.toIntOrNull()?.takeIf { it > 0 }
        if (episode == null) close() else engage(episode)
        sound()
    }

    /**
     * The session to write on a forward seek. On a pause it is marked: the user chose this place
     * just now, so it is not a stale report even if the server went back meanwhile (§5.5).
     */
    fun forSeek(): String? = current?.let { if (soundRun == null) seekOf(it) else it }

    fun seekOf(session: String): String = "$SEEK_MARK$session"

    /** The session a seek on a pause was made in, or null when [session] is no such mark. */
    fun ofSeek(session: String): String? = if (session.startsWith(SEEK_MARK)) session.removePrefix(SEEK_MARK) else null

    /** Session of a write that is not tied to engaged playback; the engine checks it first. */
    const val DETACHED = "detached"

    private const val SEEK_MARK = "seek:"

    /** Starts a new session for [episode] unless one is already open for it. */
    fun engage(episode: Int): String {
        val open = current
        if (open != null && episodeId == episode) return open
        return UUID.randomUUID().toString().also {
            current = it
            episodeId = episode
        }
    }

    /** The open session if it is for [episode]; another episode's session never vouches (review 3.6). */
    fun currentFor(episode: Int): String? = current.takeIf { episodeId == episode }

    fun close() {
        current = null
        episodeId = null
        silence()
    }
}
