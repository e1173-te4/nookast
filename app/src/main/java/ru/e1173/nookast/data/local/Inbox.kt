package ru.e1173.nookast.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * An episode of the server's inbox (docs/SYNC.md §7.2). A row the newest answer no longer has stays with
 * [listed] false while the episode is dismissed, queued or hidden here: «Undo» shows it again at once.
 */
@Entity(tableName = "inbox_episodes")
data class InboxEpisodeEntity(
    @PrimaryKey
    @ColumnInfo(name = "episode_id")
    val episodeId: Int,
    @ColumnInfo(name = "podcast_id")
    val podcastId: Int,
    val title: String?,
    @ColumnInfo(name = "podcast_name")
    val podcastName: String?,
    @ColumnInfo(name = "artwork_url")
    val artworkUrl: String?,
    @ColumnInfo(name = "media_url")
    val mediaUrl: String?,
    @ColumnInfo(name = "duration_seconds")
    val durationSeconds: Int?,
    val description: String?,
    @ColumnInfo(name = "published_at")
    val publishedAt: String?,
    val listed: Boolean,
)

/** Present once the inbox was read; [observedTicket] is the ticket of the answer in [InboxEpisodeEntity]. */
@Entity(tableName = "inbox_state")
data class InboxStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "singleton_id")
    val singletonId: Int = SyncCounterEntity.SINGLETON_ID,
    @ColumnInfo(name = "observed_ticket")
    val observedTicket: Long,
)

/** The last "dismiss" or "put back" of an episode here; [dirty] while it waits for the server. */
@Entity(tableName = "inbox_dismissals")
data class InboxDismissalEntity(
    @PrimaryKey
    @ColumnInfo(name = "episode_id")
    val episodeId: Int,
    val dismissed: Boolean,
    val dirty: Boolean,
    @ColumnInfo(name = "intent_counter")
    val intentCounter: Long,
    @ColumnInfo(name = "confirmed_counter")
    val confirmedCounter: Long,
)

/** A save the server accepted: its outbox row is gone, and an older inbox answer does not know it. */
@Entity(tableName = "inbox_saves")
data class InboxSaveEntity(
    @PrimaryKey
    @ColumnInfo(name = "episode_id")
    val episodeId: Int,
    @ColumnInfo(name = "confirmed_counter")
    val confirmedCounter: Long,
)

/** Taken out of Up Next here and gone from the server's queue: an older inbox answer still leaves it out. */
@Entity(tableName = "inbox_unqueued")
data class InboxUnqueuedEntity(
    @PrimaryKey
    @ColumnInfo(name = "episode_id")
    val episodeId: Int,
    @ColumnInfo(name = "confirmed_counter")
    val confirmedCounter: Long,
)

/** Whether a podcast's new episodes come to the inbox: the choice made here or the server's value. */
@Entity(tableName = "podcast_inbox")
data class PodcastInboxEntity(
    @PrimaryKey
    @ColumnInfo(name = "podcast_id")
    val podcastId: Int,
    val shown: Boolean,
    val dirty: Boolean,
    @ColumnInfo(name = "intent_counter")
    val intentCounter: Long,
    @ColumnInfo(name = "confirmed_counter")
    val confirmedCounter: Long,
)

@Dao
interface InboxDao {
    /** The list with its ticket in one read: rows of one answer never meet the ticket of another. */
    @Query("SELECT s.observed_ticket AS ticket, e.* FROM inbox_state s LEFT JOIN inbox_episodes e")
    fun observeAnswer(): Flow<List<InboxAnswerRow>>

    @Query("SELECT * FROM inbox_episodes")
    suspend fun episodes(): List<InboxEpisodeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEpisodes(rows: List<InboxEpisodeEntity>)

    @Query("DELETE FROM inbox_episodes")
    suspend fun clearEpisodes()

    @Query("DELETE FROM inbox_episodes WHERE episode_id = :episodeId")
    suspend fun deleteEpisode(episodeId: Int)

    @Query("SELECT * FROM inbox_state WHERE singleton_id = 1")
    suspend fun state(): InboxStateEntity?

    @Upsert
    suspend fun upsertState(state: InboxStateEntity)

    /** Progress of the inbox's own episodes only: the table grows with everything ever played. */
    @Query("SELECT * FROM playback_progress WHERE episode_id IN (SELECT episode_id FROM inbox_episodes)")
    fun observeProgress(): Flow<List<PlaybackProgressEntity>>

    @Query("SELECT * FROM inbox_dismissals")
    fun observeDismissals(): Flow<List<InboxDismissalEntity>>

    @Query("SELECT * FROM inbox_dismissals")
    suspend fun dismissals(): List<InboxDismissalEntity>

    @Query("SELECT * FROM inbox_dismissals WHERE episode_id = :episodeId")
    suspend fun dismissal(episodeId: Int): InboxDismissalEntity?

    @Query("SELECT * FROM inbox_dismissals WHERE dirty = 1 ORDER BY intent_counter")
    suspend fun pendingDismissals(): List<InboxDismissalEntity>

    @Upsert
    suspend fun upsertDismissals(rows: List<InboxDismissalEntity>)

    /** Only if no newer choice was made during the request. */
    @Query(
        "UPDATE inbox_dismissals SET dirty = 0, confirmed_counter = :confirmedCounter " +
            "WHERE episode_id = :episodeId AND intent_counter = :sentCounter",
    )
    suspend fun confirmDismissal(episodeId: Int, sentCounter: Long, confirmedCounter: Long)

    @Query("DELETE FROM inbox_dismissals WHERE episode_id = :episodeId")
    suspend fun deleteDismissal(episodeId: Int)

    @Query("DELETE FROM inbox_dismissals WHERE episode_id = :episodeId AND intent_counter = :sentCounter")
    suspend fun deleteDismissalIfCurrent(episodeId: Int, sentCounter: Long)

    @Query(
        "DELETE FROM inbox_dismissals WHERE dirty = 0 AND confirmed_counter <= :ticket AND episode_id NOT IN " +
            "(SELECT episode_id FROM inbox_dismissals ORDER BY intent_counter DESC LIMIT :keep)",
    )
    suspend fun trimDismissals(ticket: Long, keep: Int)

    /** Waiting and accepted saves in one read: one turns into the other without a gap. */
    @Query(
        "SELECT episode_id AS episodeId, desired_saved AS saved, NULL AS confirmed FROM saved_episode_outbox " +
            "UNION ALL SELECT episode_id, 1, confirmed_counter FROM inbox_saves " +
            "WHERE episode_id NOT IN (SELECT episode_id FROM saved_episode_outbox)",
    )
    fun observeSaves(): Flow<List<InboxSaveRow>>

    @Upsert
    suspend fun upsertSave(row: InboxSaveEntity)

    @Query("SELECT * FROM inbox_saves WHERE episode_id = :episodeId")
    suspend fun save(episodeId: Int): InboxSaveEntity?

    @Query("DELETE FROM inbox_saves WHERE episode_id = :episodeId")
    suspend fun deleteSave(episodeId: Int)

    /** A row kept for an undo is not in the answer, so nothing else says that it is saved. */
    @Query("DELETE FROM inbox_saves WHERE confirmed_counter <= :ticket AND episode_id NOT IN (SELECT episode_id FROM inbox_episodes WHERE listed = 0)")
    suspend fun deleteSavesKnownTo(ticket: Long)

    /** Everything the inbox needs of the queue in one read, for the same reason as [observeSaves]. */
    @Query(INBOX_QUEUE_ROWS)
    fun observeQueueRows(): Flow<List<InboxQueueRow>>

    @Query(INBOX_QUEUE_ROWS)
    suspend fun queueRows(): List<InboxQueueRow>

    @Upsert
    suspend fun upsertUnqueued(rows: List<InboxUnqueuedEntity>)

    @Query("SELECT * FROM inbox_unqueued WHERE episode_id = :episodeId")
    suspend fun unqueued(episodeId: Int): InboxUnqueuedEntity?

    @Query("DELETE FROM inbox_unqueued WHERE episode_id = :episodeId")
    suspend fun deleteUnqueued(episodeId: Int)

    @Query("DELETE FROM inbox_unqueued WHERE confirmed_counter <= :ticket")
    suspend fun deleteUnqueuedKnownTo(ticket: Long)

    /** Back from Up Next, not started, and the list we have was read without them. */
    @Query(
        "SELECT COUNT(*) FROM inbox_unqueued u JOIN inbox_state s ON u.confirmed_counter > s.observed_ticket " +
            "WHERE u.episode_id NOT IN (SELECT episode_id FROM inbox_episodes WHERE listed = 1) " +
            "AND u.episode_id NOT IN (SELECT episode_id FROM playback_progress WHERE completed = 1 OR position_ms >= 1000)",
    )
    suspend fun unqueuedMissing(): Int

    @Query(
        "SELECT podcast_id AS podcastId, shown, CASE WHEN dirty = 1 THEN NULL ELSE confirmed_counter END AS confirmed, 0 AS removing FROM podcast_inbox " +
            "UNION ALL SELECT podcast_id, 0, NULL, 1 FROM podcast_outbox WHERE kind = 'REMOVE'",
    )
    fun observePodcasts(): Flow<List<InboxPodcastRow>>

    @Query("SELECT * FROM podcast_inbox WHERE podcast_id = :podcastId")
    fun observePodcast(podcastId: Int): Flow<PodcastInboxEntity?>

    @Query("SELECT * FROM podcast_inbox WHERE podcast_id = :podcastId")
    suspend fun podcast(podcastId: Int): PodcastInboxEntity?

    @Query("SELECT * FROM podcast_inbox WHERE dirty = 1 ORDER BY intent_counter")
    suspend fun pendingPodcasts(): List<PodcastInboxEntity>

    @Upsert
    suspend fun upsertPodcast(row: PodcastInboxEntity)

    @Query(
        "UPDATE podcast_inbox SET dirty = 0, confirmed_counter = :confirmedCounter " +
            "WHERE podcast_id = :podcastId AND intent_counter = :sentCounter",
    )
    suspend fun confirmPodcast(podcastId: Int, sentCounter: Long, confirmedCounter: Long)

    @Query("DELETE FROM podcast_inbox WHERE podcast_id = :podcastId AND intent_counter = :sentCounter")
    suspend fun deletePodcastIfCurrent(podcastId: Int, sentCounter: Long)
}

data class InboxAnswerRow(val ticket: Long, @Embedded val episode: InboxEpisodeEntity?)

data class InboxSaveRow(val episodeId: Int, val saved: Boolean, val confirmed: Long?)

data class InboxPodcastRow(val podcastId: Int, val shown: Boolean, val confirmed: Long?, val removing: Boolean)

/** [place] is one of LOCAL, SERVER, REMOVING (waits for the server) and GONE (the server confirmed at [counter]). */
data class InboxQueueRow(val episodeId: Int, val place: String, val counter: Long)

private const val INBOX_QUEUE_ROWS =
    "SELECT episode_id AS episodeId, 'LOCAL' AS place, 0 AS counter FROM queue_items " +
        "UNION ALL SELECT episode_id, 'SERVER', 0 FROM server_queue " +
        "UNION ALL SELECT episode_id, 'REMOVING', 0 FROM queue_intents WHERE kind = 'REMOVE' AND episode_id IS NOT NULL " +
        "UNION ALL SELECT episode_id, 'GONE', confirmed_counter FROM inbox_unqueued"
