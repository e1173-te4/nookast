package ru.e1173.nookast.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * «Not listening» of one episode (docs/SYNC.md §7.1). [dirty] rows wait for delivery; a clean row
 * with [hidden] false remembers a return until the server's list agrees.
 */
@Entity(tableName = "hidden_episodes")
data class HiddenEpisodeEntity(
    @PrimaryKey
    @ColumnInfo(name = "episode_id")
    val episodeId: Int,
    val hidden: Boolean,
    val dirty: Boolean,
    @ColumnInfo(name = "intent_counter")
    val intentCounter: Long,
    /** Reads with an older ticket know less than this row. */
    @ColumnInfo(name = "confirmed_counter")
    val confirmedCounter: Long,
)

/** The server label behind [HiddenEpisodeEntity] and the newest list read from it. */
@Entity(tableName = "hidden_label")
data class HiddenLabelEntity(
    @PrimaryKey
    @ColumnInfo(name = "singleton_id")
    val singletonId: Int = SyncCounterEntity.SINGLETON_ID,
    @ColumnInfo(name = "label_id")
    val labelId: Int?,
    @ColumnInfo(name = "observed_ticket")
    val observedTicket: Long,
    /** Chosen in the settings or last seen on the server; null before the first use. */
    val name: String? = null,
    /** The label that is still to be renamed to [name] on the server; 0: its id was never read, it is found by [renameFromNames]. */
    @ColumnInfo(name = "rename_from")
    val renameFrom: Int? = null,
    /**
     * The texts that label may have while [renameFrom] is 0, oldest first, one per line; an empty line stands
     * for the usual names, and so does null.
     */
    @ColumnInfo(name = "rename_from_names")
    val renameFromNames: String? = null,
)

@Dao
interface HiddenEpisodeDao {
    @Query("SELECT episode_id FROM hidden_episodes WHERE hidden = 1")
    fun observeHiddenIds(): Flow<List<Int>>

    @Query("SELECT * FROM hidden_episodes")
    fun observeAll(): Flow<List<HiddenEpisodeEntity>>

    @Query("SELECT * FROM hidden_episodes")
    suspend fun all(): List<HiddenEpisodeEntity>

    @Query("SELECT * FROM hidden_episodes WHERE episode_id = :episodeId")
    suspend fun get(episodeId: Int): HiddenEpisodeEntity?

    @Query("SELECT * FROM hidden_episodes WHERE dirty = 1 ORDER BY intent_counter LIMIT :limit")
    suspend fun pending(limit: Int): List<HiddenEpisodeEntity>

    @Query("SELECT COUNT(*) FROM hidden_episodes WHERE dirty = 1")
    suspend fun pendingCount(): Int

    @Upsert
    suspend fun upsert(row: HiddenEpisodeEntity)

    /** Only if no newer choice was made during the request. */
    @Query(
        "UPDATE hidden_episodes SET dirty = 0, confirmed_counter = :confirmedCounter " +
            "WHERE episode_id = :episodeId AND intent_counter = :sentCounter",
    )
    suspend fun confirm(episodeId: Int, sentCounter: Long, confirmedCounter: Long): Int

    @Query("DELETE FROM hidden_episodes WHERE episode_id = :episodeId")
    suspend fun delete(episodeId: Int)

    @Query("DELETE FROM hidden_episodes WHERE episode_id = :episodeId AND intent_counter = :sentCounter")
    suspend fun deleteIfCurrent(episodeId: Int, sentCounter: Long): Int

    @Query("SELECT * FROM hidden_label WHERE singleton_id = 1")
    fun observeLabel(): Flow<HiddenLabelEntity?>

    @Query("SELECT * FROM hidden_label WHERE singleton_id = 1")
    suspend fun label(): HiddenLabelEntity?

    @Upsert
    suspend fun upsertLabel(row: HiddenLabelEntity)
}
