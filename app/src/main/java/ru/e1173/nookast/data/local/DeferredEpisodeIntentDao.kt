package ru.e1173.nookast.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
abstract class DeferredEpisodeIntentDao {
    @Query(
        """
        SELECT * FROM deferred_episode_intents
        WHERE episode_cache_key = :episodeCacheKey
        ORDER BY sequence, kind
        """,
    )
    abstract suspend fun getForEpisode(episodeCacheKey: String): List<DeferredEpisodeIntentEntity>

    @Query(
        """
        SELECT * FROM deferred_episode_intents
        WHERE episode_cache_key = :episodeCacheKey AND kind = :kind
        LIMIT 1
        """,
    )
    protected abstract suspend fun get(
        episodeCacheKey: String,
        kind: DeferredEpisodeIntentKind,
    ): DeferredEpisodeIntentEntity?

    @Upsert
    protected abstract suspend fun upsert(item: DeferredEpisodeIntentEntity)

    @Transaction
    open suspend fun stage(item: DeferredEpisodeIntentEntity): Boolean {
        val current = get(item.episodeCacheKey, item.kind)
        if (current != null && current.sequence >= item.sequence) return false
        upsert(item)
        return true
    }

    @Query(
        """
        DELETE FROM deferred_episode_intents
        WHERE episode_cache_key = :episodeCacheKey
          AND kind = :kind
          AND sequence = :sequence
        """,
    )
    abstract suspend fun deleteIfCurrent(
        episodeCacheKey: String,
        kind: DeferredEpisodeIntentKind,
        sequence: Long,
    ): Int

    /** Episodes that have any waiting intent; promotion looks only at these. */
    @Query("SELECT DISTINCT episode_cache_key FROM deferred_episode_intents")
    abstract suspend fun pendingCacheKeys(): List<String>

    @Query("SELECT COUNT(*) FROM deferred_episode_intents")
    abstract suspend fun pendingCount(): Int

    /** Every waiting intent in the order it was made, for the transfer to the release package (plan 8.2). */
    @Query("SELECT * FROM deferred_episode_intents ORDER BY sequence, kind")
    abstract suspend fun all(): List<DeferredEpisodeIntentEntity>

    @Query("SELECT MIN(sequence) FROM deferred_episode_intents")
    protected abstract suspend fun lowestSequence(): Long?

    @Query("UPDATE deferred_episode_intents SET sequence = sequence - :shift WHERE sequence > :counter")
    protected abstract suspend fun shiftAbove(counter: Long, shift: Long)

    /**
     * A number above the v8 [counter] can only come from a transfer made before 1.2.8, which kept the
     * numbers of the other install: no local action could ever be newer. Moves such intents below zero,
     * in the same order, where [importAll] puts them now (BL-053).
     */
    suspend fun demoteForeign(counter: Long) = shiftAbove(counter, FOREIGN_SHIFT)

    /**
     * Adds transferred intents in their own order, numbered below zero and below every intent here:
     * the numbers of the other install say nothing about this one, and an action made here is always
     * the newer one (docs/SYNC.md §11). Returns how many were added.
     */
    @Transaction
    open suspend fun importAll(items: List<DeferredEpisodeIntentEntity>): Int {
        val base = minOf(0L, lowestSequence() ?: 0L) - items.size
        return items.sortedWith(compareBy({ it.sequence }, { it.kind.name })).withIndex()
            .count { (index, item) -> insertIfAbsent(item.copy(sequence = base + index)) }
    }

    /** Adds a transferred intent; one already here for the episode wins (it is the newer intent). */
    @Transaction
    protected open suspend fun insertIfAbsent(item: DeferredEpisodeIntentEntity): Boolean {
        if (get(item.episodeCacheKey, item.kind) != null) return false
        upsert(item)
        return true
    }

    private companion object {
        /** Far above any counter or epoch time, and far from overflow. */
        const val FOREIGN_SHIFT = 1L shl 62
    }
}
