package ru.e1173.nookast.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
abstract class OfflineCacheDao {
    // Freshness pills (user, 5.11.2026): the newest cached episode of each podcast and the outcome of
    // each feed's last read. Dates are ISO-8601, so the greatest string is the newest.
    @Query(
        "SELECT podcast_id AS podcastId, MAX(published_at) AS latestPublishedAt FROM podcast_episode_cache " +
            "WHERE published_at != '' GROUP BY podcast_id",
    )
    abstract fun observeLatestPublished(): Flow<List<LatestPublishedRow>>

    @Query("SELECT * FROM podcast_refresh_state WHERE source_key LIKE 'rss:podcast:%'")
    abstract fun observeRssRefreshStates(): Flow<List<PodcastRefreshStateEntity>>

    @Query(
        """
        SELECT * FROM podcast_episode_cache
        WHERE podcast_id = :podcastId
        ORDER BY published_at DESC, cache_key ASC
        """,
    )
    abstract fun observeEpisodes(podcastId: Int): Flow<List<PodcastEpisodeCacheEntity>>

    /**
     * What this device knows of the podcast's episodes; the server's answer lies in the cache. No position here:
     * it moves every few seconds while something plays, and nobody needs to hear of that.
     */
    @Query(
        """
        SELECT p.episode_id AS episodeId, p.completed AS completed, (p.completed OR p.position_ms > 0) AS started,
            (p.dirty OR p.updated_at_epoch_ms > COALESCE(
                (SELECT r.last_success_at_epoch_ms FROM podcast_refresh_state r WHERE r.source_key = 'pinepods:podcast:' || :podcastId), 0)
            ) AS newer
        FROM playback_progress p
        JOIN podcast_episode_cache e ON e.pinepods_episode_id = p.episode_id
        WHERE e.podcast_id = :podcastId
        """,
    )
    abstract fun observeOwnProgress(podcastId: Int): Flow<List<OwnProgress>>

    /** A subscription whose episodes were never read: the first read of the library broke off, or never began. */
    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM podcast_subscriptions s WHERE NOT EXISTS(
            SELECT 1 FROM podcast_refresh_state r WHERE r.source_key = 'pinepods:podcast:' || s.podcast_id))
        """,
    )
    abstract suspend fun hasUnreadPodcast(): Boolean

    @Query(
        """
        SELECT * FROM podcast_episode_cache
        WHERE pinepods_episode_id = :episodeId
        LIMIT 1
        """,
    )
    abstract suspend fun findEpisodeByPinePodsId(episodeId: Int): PodcastEpisodeCacheEntity?

    @Query(
        """
        SELECT podcast_id FROM podcast_episode_cache
        WHERE pinepods_episode_id = :episodeId
        LIMIT 1
        """,
    )
    abstract fun observePodcastIdForEpisode(episodeId: Int): Flow<Int?>

    @Query("SELECT * FROM podcast_episode_cache WHERE cache_key = :cacheKey LIMIT 1")
    abstract suspend fun findEpisodeByCacheKey(cacheKey: String): PodcastEpisodeCacheEntity?

    @Query("SELECT cache_key FROM podcast_episode_cache WHERE pinepods_episode_id IS NULL")
    abstract suspend fun rssOnlyCacheKeys(): List<String>

    /** The last episode [findRssOnlyEpisode] answered: playback id to cache key. */
    @Volatile
    private var lastRssOnly: Pair<Int, String>? = null

    /**
     * The RSS-only episode behind a negative playback id. The id is a hash of the key, so it takes a
     * walk over the keys; the player asks for the same episode every five seconds and gets it by key.
     */
    suspend fun findRssOnlyEpisode(playbackId: Int): PodcastEpisodeCacheEntity? {
        if (playbackId >= 0) return null
        lastRssOnly?.takeIf { it.first == playbackId }?.let { (_, key) ->
            findEpisodeByCacheKey(key)?.takeIf { it.pinePodsEpisodeId == null }?.let { return it }
        }
        val key = rssOnlyCacheKeys().firstOrNull { rssLocalPlaybackId(it) == playbackId } ?: return null
        lastRssOnly = playbackId to key
        return findEpisodeByCacheKey(key)
    }

    @Query(
        """
        SELECT * FROM podcast_episode_cache
        WHERE media_url = :mediaUrl
        ORDER BY CASE WHEN pinepods_episode_id IS NULL THEN 1 ELSE 0 END
        LIMIT 1
        """,
    )
    abstract suspend fun findEpisodeByMediaUrl(mediaUrl: String): PodcastEpisodeCacheEntity?

    @Query("SELECT * FROM podcast_episode_cache WHERE podcast_id = :podcastId")
    abstract suspend fun getEpisodes(podcastId: Int): List<PodcastEpisodeCacheEntity>

    /** Rows by PinePods ID; long lists go in parts under Android 11's 999-variable limit. */
    open suspend fun episodesByPinePodsIds(episodeIds: Collection<Int>): List<PodcastEpisodeCacheEntity> =
        episodeIds.distinct().chunked(SQL_VARIABLES_CHUNK).flatMap { episodesByPinePodsIdChunk(it) }

    @Query("SELECT * FROM podcast_episode_cache WHERE pinepods_episode_id IN (:episodeIds)")
    protected abstract suspend fun episodesByPinePodsIdChunk(episodeIds: List<Int>): List<PodcastEpisodeCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertEpisodes(items: List<PodcastEpisodeCacheEntity>)

    @Query("SELECT * FROM podcast_details_cache")
    abstract fun observeAllPodcastDetails(): Flow<List<PodcastDetailsCacheEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertPodcastDetails(item: PodcastDetailsCacheEntity)

    @Query("SELECT * FROM podcast_details_cache WHERE podcast_id = :podcastId LIMIT 1")
    abstract suspend fun getPodcastDetails(podcastId: Int): PodcastDetailsCacheEntity?

    @Query("SELECT * FROM podcast_episode_cache WHERE cache_key IN (:cacheKeys)")
    protected abstract suspend fun episodesByCacheKeys(cacheKeys: Collection<String>): List<PodcastEpisodeCacheEntity>

    @Query("DELETE FROM podcast_episode_cache WHERE cache_key IN (:cacheKeys)")
    protected abstract suspend fun deleteEpisodes(cacheKeys: Collection<String>)

    /**
     * The full PinePods episode list of a podcast. Only rows that changed are written and only rows
     * that are gone are deleted: rewriting every row on each library refresh woke every observer of
     * the table and re-read thousands of rows each time (refresh GC storm, BL-046).
     */
    @Transaction
    open suspend fun replacePinePodsEpisodes(
        podcastId: Int,
        items: List<PodcastEpisodeCacheEntity>,
    ) {
        require(items.all { it.podcastId == podcastId && it.source == PodcastCacheSource.PINEPODS })
        val current = getEpisodes(podcastId).associateBy(PodcastEpisodeCacheEntity::cacheKey)
        val kept = items.map { keepFeedFields(it, current[it.cacheKey]) }
        val keys = kept.mapTo(HashSet(), PodcastEpisodeCacheEntity::cacheKey)
        deleteInChunks(
            current.values.filter { it.source == PodcastCacheSource.PINEPODS && it.cacheKey !in keys }
                .map(PodcastEpisodeCacheEntity::cacheKey),
        )
        upsertChanged(current, kept)
    }

    /** PinePods rows from the server, keeping the season and episode numbers the feed gave them. */
    @Transaction
    open suspend fun upsertEpisodesKeepingNumbers(podcastId: Int, items: List<PodcastEpisodeCacheEntity>) {
        if (items.isEmpty()) return
        val current = items.map(PodcastEpisodeCacheEntity::cacheKey).distinct().chunked(SQL_VARIABLES_CHUNK)
            .flatMap { episodesByCacheKeys(it) }
            .associateBy(PodcastEpisodeCacheEntity::cacheKey)
        upsertChanged(current, items.map { keepFeedFields(it, current[it.cacheKey]) })
    }

    /**
     * A PinePods row keeps what only the feed knows: the season and episode numbers (unless the server
     * now gives its own) and the feed's guid. The guid was reset on every full list and written back by
     * the RSS merge right after, so each refresh rewrote the whole podcast twice.
     */
    private fun keepFeedFields(item: PodcastEpisodeCacheEntity, row: PodcastEpisodeCacheEntity?): PodcastEpisodeCacheEntity {
        if (row == null) return item
        val numbers = item.seasonNumber != null || item.episodeNumber != null
        val guid = item.guid ?: row.guid
        if (numbers && guid == item.guid) return item
        return item.copy(
            guid = guid,
            seasonNumber = if (numbers) item.seasonNumber else row.seasonNumber,
            episodeNumber = if (numbers) item.episodeNumber else row.episodeNumber,
        )
    }

    /** Writes the rows that differ from [current] in anything but the refresh time (no reader uses it). */
    private suspend fun upsertChanged(
        current: Map<String, PodcastEpisodeCacheEntity>,
        items: List<PodcastEpisodeCacheEntity>,
    ) {
        // A key listed twice: a plain upsert writes both and the last one stays, so the last one counts.
        val changed = items.associateBy(PodcastEpisodeCacheEntity::cacheKey).values
            .filter { item -> !sameEpisodeRow(current[item.cacheKey], item) }
        if (changed.isNotEmpty()) upsertEpisodes(changed)
    }

    private suspend fun deleteInChunks(cacheKeys: List<String>) {
        cacheKeys.chunked(SQL_VARIABLES_CHUNK).forEach { deleteEpisodes(it) }
    }

    /** Every cached episode the feed numbered, for the lists of the whole app. */
    @Query(
        "SELECT cache_key, pinepods_episode_id, rss_playback_id, season_number, episode_number FROM podcast_episode_cache " +
            "WHERE season_number IS NOT NULL OR episode_number IS NOT NULL",
    )
    abstract fun observeEpisodeNumbers(): Flow<List<EpisodeNumberRow>>

    /** The feed's numbers for the PinePods rows that have none yet, in one write: observers wake once (BL-046). */
    @Transaction
    open suspend fun giveNumbers(numbers: Map<Int, Pair<Int?, Int?>>) = numbers.forEach { (id, number) -> giveNumber(id, number.first, number.second) }

    @Query(
        "UPDATE podcast_episode_cache SET season_number = :season, episode_number = :episode " +
            "WHERE pinepods_episode_id = :episodeId AND season_number IS NULL AND episode_number IS NULL",
    )
    protected abstract suspend fun giveNumber(episodeId: Int, season: Int?, episode: Int?)

    /** RSS-only rows PinePods now knows under its own ID (N-03); never touches PinePods rows. */
    @Transaction
    open suspend fun deleteRssTwins(cacheKeys: Collection<String>) {
        cacheKeys.toList().chunked(SQL_VARIABLES_CHUNK).forEach { deleteRssTwinChunk(it) }
    }

    @Query("DELETE FROM podcast_episode_cache WHERE cache_key IN (:cacheKeys) AND pinepods_episode_id IS NULL")
    protected abstract suspend fun deleteRssTwinChunk(cacheKeys: List<String>)

    /**
     * The merged feed of a podcast: RSS-only rows that left the feed go, and of the merged rows only
     * those that changed are written (BL-046). The result is the same as deleting every RSS row and
     * inserting [items], without waking the table's observers when the feed brought nothing new.
     */
    @Transaction
    open suspend fun replaceRssEpisodes(
        podcastId: Int,
        items: List<PodcastEpisodeCacheEntity>,
    ) {
        require(items.all { it.podcastId == podcastId })
        val current = getEpisodes(podcastId).associateBy(PodcastEpisodeCacheEntity::cacheKey)
        val keys = items.mapTo(HashSet(), PodcastEpisodeCacheEntity::cacheKey)
        val gone = current.values.filter { it.source == PodcastCacheSource.RSS && it.cacheKey !in keys }
        deleteInChunks(gone.map(PodcastEpisodeCacheEntity::cacheKey))
        upsertChanged(current, items)
    }

    @Query("SELECT * FROM podcast_refresh_state WHERE source_key = :sourceKey LIMIT 1")
    abstract suspend fun getRefreshState(sourceKey: String): PodcastRefreshStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertRefreshState(item: PodcastRefreshStateEntity)

    @Query("SELECT * FROM current_playback_context WHERE singleton_id = 1 LIMIT 1")
    abstract fun observeCurrentPlaybackContext(): Flow<CurrentPlaybackContextEntity?>

    @Query("SELECT * FROM current_playback_context WHERE singleton_id = 1 LIMIT 1")
    abstract suspend fun getCurrentPlaybackContext(): CurrentPlaybackContextEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertCurrentPlaybackContext(item: CurrentPlaybackContextEntity)

    @Query("DELETE FROM current_playback_context WHERE singleton_id = 1")
    abstract suspend fun clearCurrentPlaybackContext()
}

/**
 * SQLite on Android 11 allows 999 bound variables per statement; the IN lists of [OfflineCacheDao]
 * and [SyncV8Dao] are sent in chunks below that.
 */
internal const val SQL_VARIABLES_CHUNK = 500

/** True when [row] already holds [item] apart from the refresh time, which nothing reads. */
internal fun sameEpisodeRow(row: PodcastEpisodeCacheEntity?, item: PodcastEpisodeCacheEntity): Boolean =
    row != null && row.copy(refreshedAtEpochMs = item.refreshedAtEpochMs) == item

/** [newer]: the server does not know it yet, or the podcast was not read since. */
data class OwnProgress(val episodeId: Int, val completed: Boolean, val started: Boolean, val newer: Boolean)
