package ru.e1173.nookast.player

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Chooses between an episode's own cover and its podcast's cover (P-16) for one screen size (R-06).
 *
 * The podcast cover stands in only when the episode's own is blank or failed to load. Before
 * this, a cover already in memory won whichever source it was: the podcast cover, warm at row
 * size from the podcast list or from episodes that use it, hid the episode's own cover for good,
 * so one episode showed different artwork in the list, the queue, the player and the card.
 */
internal class ArtworkFallbacks(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val retryAfterMs: Long = FALLBACK_RETRY_MS,
) {
    /** Primary URLs that last fell back, by when; their fallback may show from memory at once. */
    private val fellBack = ConcurrentHashMap<String, Long>()

    /** What can show without waiting: the primary from memory, the fallback only after it failed. */
    fun <T : Any> peek(sources: List<String>, peek: (String) -> T?): T? {
        val primary = sources.firstOrNull() ?: return null
        peek(primary)?.let { return it }
        if (!fellBackRecently(primary)) return null
        return sources.asSequence().drop(1).firstNotNullOfOrNull(peek)
    }

    /**
     * What may stand in while the primary loads, for callers whose fallback is the picture already
     * on screen (a chapter image over the episode cover). For an episode over its podcast only where
     * another cover was just shown and the load is slow; the load goes on, so the own cover wins (R-06, BL-025).
     */
    fun <T : Any> interim(sources: List<String>, peek: (String) -> T?): T? =
        sources.asSequence().drop(1).firstNotNullOfOrNull(peek)

    /** Loads the first source that decodes, remembering whether the primary had to be skipped. */
    suspend fun <T : Any> load(sources: List<String>, load: suspend (String) -> T?): T? {
        val primary = sources.firstOrNull() ?: return null
        sources.forEachIndexed { index, source ->
            val loaded = try {
                load(source)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Artwork is decoration: a failure here must never take the screen down.
                null
            }
            if (loaded != null) {
                if (index == 0) fellBack.remove(primary) else fellBack[primary] = clock()
                return loaded
            }
        }
        fellBack[primary] = clock()
        return null
    }

    private fun fellBackRecently(primary: String): Boolean {
        val at = fellBack[primary] ?: return false
        if (clock() - at < retryAfterMs) return true
        fellBack.remove(primary, at)
        return false
    }

    companion object {
        /** As long as the disk cache skips a failed URL, so a retry can actually reach the network. */
        const val FALLBACK_RETRY_MS = 10L * 60L * 1_000L
    }
}
