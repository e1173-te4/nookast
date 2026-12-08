package ru.e1173.nookast.player

import android.content.Context
import android.os.Environment
import java.io.File

data class PlaybackStorageSnapshot(
    val aheadCacheBytes: Long,
    val offlineDownloadBytes: Long,
    val aheadCacheClearPending: Boolean,
)

class PlaybackStorage(private val context: Context) {
    private val preferences = PlaybackPreferences(context)

    /** «Streaming cache» in settings: the episode cache (Q-29) plus what an old version left. */
    fun snapshot(): PlaybackStorageSnapshot = PlaybackStorageSnapshot(
        aheadCacheBytes = directorySize(legacyCacheDirectory()) + directorySize(streamCacheDirectory()),
        offlineDownloadBytes = directorySize(offlineDownloadDirectory()),
        aheadCacheClearPending = preferences.aheadCacheClearRequested,
    )

    /**
     * With the player running its cache drops every episode but the one playing; otherwise the
     * directory is removed the next time the player starts, before the cache opens it.
     */
    fun requestAheadCacheClear() {
        val live = EpisodeStreamCache.active
        if (live != null) {
            live.clear()
        } else {
            preferences.aheadCacheClearRequested = true
            // The prefetch may have opened the cache without the player (Q-32).
            EpisodeStreamCache.clearIfOpen(context)
        }
    }

    /** Signing out or switching servers: episode ids belong to the old server, nothing is kept. */
    fun clearForAccountReset() {
        val live = EpisodeStreamCache.active
        // The flag stays until a live clear succeeds: a sign-out may stop the service before it runs.
        preferences.aheadCacheClearRequested = true
        if (live != null) live.clear(keepPlaying = false) else EpisodeStreamCache.clearIfOpen(context)
    }

    private fun legacyCacheDirectory(): File = File(context.cacheDir, AHEAD_CACHE_DIRECTORY)

    private fun streamCacheDirectory(): File = File(context.cacheDir, EpisodeStreamCache.DIRECTORY)

    private fun offlineDownloadDirectory(): File =
        context.getExternalFilesDir(Environment.DIRECTORY_PODCASTS)
            ?: File(context.filesDir, OFFLINE_DIRECTORY)

    companion object {
        const val AHEAD_CACHE_DIRECTORY = "media-ahead-cache"
        private const val OFFLINE_DIRECTORY = "podcasts"

        internal fun directorySize(file: File): Long = when {
            !file.exists() -> 0L
            file.isFile -> file.length().coerceAtLeast(0L)
            else -> file.listFiles()?.sumOf(::directorySize) ?: 0L
        }
    }
}
