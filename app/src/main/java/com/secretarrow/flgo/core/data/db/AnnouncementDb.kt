package com.secretarrow.flgo.core.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// ---------------------------------------------------------------------------
// Ecosystem announcements (docs llms.txt changes, network releases, faucet events)
// ---------------------------------------------------------------------------

/** One detected announcement. `source` stores an AnnouncementSource name. */
@Entity(
    tableName = "announcement",
    indices = [Index("publishedAtEpochMs")],
)
data class AnnouncementEntity(
    @PrimaryKey val id: String,
    val source: String,
    val title: String,
    val summary: String,
    val url: String? = null,
    val publishedAtEpochMs: Long,
    val seen: Boolean = false,
)

@Dao
interface AnnouncementDao {
    @Upsert
    suspend fun upsertAll(items: List<AnnouncementEntity>)

    @Query("SELECT * FROM announcement ORDER BY publishedAtEpochMs DESC LIMIT 100")
    fun observeAll(): Flow<List<AnnouncementEntity>>

    /**
     * Uncapped id list — the dedupe basis for refresh. [observeAll] is a
     * LIMIT-100 window, so deriving the known set from it would re-upsert
     * stable older ids with seen=false forever once the table outgrows the
     * window (an endless re-alert loop).
     */
    @Query("SELECT id FROM announcement")
    suspend fun allIds(): List<String>

    /** Latest stored `faucet:funded:` row, or null before the first funded event. */
    @Query("SELECT * FROM announcement WHERE id LIKE 'faucet:funded:%' ORDER BY publishedAtEpochMs DESC LIMIT 1")
    suspend fun latestFunded(): AnnouncementEntity?

    @Query("SELECT COUNT(*) FROM announcement WHERE seen = 0")
    fun observeUnseenCount(): Flow<Int>

    @Query("UPDATE announcement SET seen = 1 WHERE seen = 0")
    suspend fun markAllSeen()

    @Query("SELECT MAX(publishedAtEpochMs) FROM announcement")
    suspend fun latestPublishedAt(): Long?

    @Query("SELECT COUNT(*) FROM announcement WHERE publishedAtEpochMs > :sinceEpochMs")
    suspend fun countSince(sinceEpochMs: Long): Int
}
