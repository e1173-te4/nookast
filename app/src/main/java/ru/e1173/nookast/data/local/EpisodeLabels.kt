package ru.e1173.nookast.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One of the user's server labels on an episode, as last read (docs/SYNC.md §7.3). The app only shows them. */
@Entity(tableName = "episode_labels", primaryKeys = ["episode_id", "label_id"])
data class EpisodeLabelEntity(
    @ColumnInfo(name = "episode_id")
    val episodeId: Int,
    @ColumnInfo(name = "label_id")
    val labelId: Int,
    val name: String,
    /** The server's word for it («blue»). */
    val color: String,
)

@Dao
interface EpisodeLabelDao {
    @Query("SELECT * FROM episode_labels")
    fun observeAll(): Flow<List<EpisodeLabelEntity>>

    @Query("SELECT * FROM episode_labels")
    suspend fun all(): List<EpisodeLabelEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rows: List<EpisodeLabelEntity>)

    @Query("DELETE FROM episode_labels")
    suspend fun clear()

    @Query("DELETE FROM episode_labels WHERE label_id = :labelId")
    suspend fun deleteLabel(labelId: Int)

    /** The server merged two episodes into one. */
    @Query("UPDATE OR REPLACE episode_labels SET episode_id = :new WHERE episode_id = :old")
    suspend fun move(old: Int, new: Int)

    @Query("DELETE FROM episode_labels WHERE episode_id IN (:episodeIds)")
    suspend fun delete(episodeIds: List<Int>)
}
