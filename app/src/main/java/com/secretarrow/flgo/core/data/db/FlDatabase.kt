package com.secretarrow.flgo.core.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// ---------------------------------------------------------------------------
// Entities
// ---------------------------------------------------------------------------

/** Per-task completion state for the airdrop checklist (structured local data). */
@Entity(tableName = "task_state")
data class TaskStateEntity(
    @PrimaryKey val taskId: String,
    val done: Boolean,
    val doneAtEpochMs: Long?,
)

/** One AI chat session; messages are stored as serialized JSON. */
@Entity(tableName = "chat_session")
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val messagesJson: String,
)

/**
 * On-chain wallet activity detected by balance polling (nonce / balance
 * deltas). Full transaction history lives on the explorer; this table gives
 * the app an offline activity log and powers the participation statistics.
 */
@Entity(
    tableName = "activity_event",
    indices = [Index("accountId"), Index("occurredAt")],
)
data class ActivityEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val address: String,
    val kind: String,
    val detail: String,
    val freeFlop: String?,
    val nonce: Long?,
    val occurredAt: Long,
)

// ---------------------------------------------------------------------------
// DAOs
// ---------------------------------------------------------------------------

@Dao
interface TaskStateDao {
    @Query("SELECT * FROM task_state")
    fun observeAll(): Flow<List<TaskStateEntity>>

    @Query("SELECT * FROM task_state WHERE taskId = :taskId")
    suspend fun get(taskId: String): TaskStateEntity?

    @Upsert
    suspend fun upsert(entity: TaskStateEntity)

    @Query("DELETE FROM task_state WHERE taskId = :taskId")
    suspend fun delete(taskId: String)

    @Query("SELECT COUNT(*) FROM task_state WHERE done = 1")
    suspend fun doneCount(): Int

    @Query("SELECT COUNT(*) FROM task_state")
    suspend fun totalCount(): Int
}

@Dao
interface ChatSessionDao {
    @Query("SELECT * FROM chat_session ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM chat_session WHERE id = :id")
    suspend fun get(id: String): ChatSessionEntity?

    @Upsert
    suspend fun upsert(entity: ChatSessionEntity)

    @Query("DELETE FROM chat_session WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ActivityEventDao {
    @Query("SELECT * FROM activity_event ORDER BY occurredAt DESC LIMIT 500")
    fun observeRecent(): Flow<List<ActivityEventEntity>>

    @Query("SELECT * FROM activity_event WHERE accountId = :accountId ORDER BY occurredAt DESC LIMIT 100")
    fun observeForAccount(accountId: String): Flow<List<ActivityEventEntity>>

    @Query("SELECT * FROM activity_event WHERE accountId = :accountId ORDER BY occurredAt DESC LIMIT 1")
    suspend fun latestForAccount(accountId: String): ActivityEventEntity?

    @Insert
    suspend fun insert(event: ActivityEventEntity): Long

    @Query("DELETE FROM activity_event WHERE accountId = :accountId")
    suspend fun clearForAccount(accountId: String)

    @Query("SELECT COUNT(*) FROM activity_event WHERE accountId = :accountId AND kind = 'FAUCET_CLAIM'")
    suspend fun faucetClaimCount(accountId: String): Int
}

// ---------------------------------------------------------------------------
// Database
// ---------------------------------------------------------------------------

@Database(
    entities = [
        TaskStateEntity::class,
        ChatSessionEntity::class,
        ActivityEventEntity::class,
        WalletAccountEntity::class,
        WalletSecretEntity::class,
        FaucetClaimEntity::class,
        AnnouncementEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class FlDatabase : RoomDatabase() {
    abstract fun taskStateDao(): TaskStateDao

    abstract fun chatSessionDao(): ChatSessionDao

    abstract fun activityEventDao(): ActivityEventDao

    abstract fun walletDao(): WalletDao

    abstract fun faucetClaimDao(): FaucetClaimDao

    abstract fun announcementDao(): AnnouncementDao

    companion object {
        const val NAME = "fl_kotlin.db"

        /**
         * v2 → v3: asynchronous claim receipts (SDK 0.16.1+ faucet). Existing
         * rows simply have no receipt; their Unknown outcomes keep reconciling
         * by re-POSTing the same signed nonce as before.
         */
        val MIGRATION_2_3 =
            object : androidx.room.migration.Migration(2, 3) {
                override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE faucet_claim ADD COLUMN receipt TEXT")
                }
            }
    }
}
