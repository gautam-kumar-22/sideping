package app.sideping.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.sideping.core.database.entity.PresenceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PresenceDao {
    @Upsert
    suspend fun upsert(row: PresenceEntity)

    @Query("SELECT * FROM presence WHERE user_id = :userId")
    suspend fun get(userId: String): PresenceEntity?

    @Query("SELECT * FROM presence WHERE is_self = 0 AND sealed_secret IS NOT NULL")
    suspend fun contactSecrets(): List<PresenceEntity>

    @Query("SELECT * FROM presence WHERE is_self = 0 AND sealed_secret IS NOT NULL")
    fun observeContactSecrets(): Flow<List<PresenceEntity>>

    @Query("UPDATE presence SET sealed_secret = NULL WHERE user_id = :userId")
    suspend fun clearSecret(userId: String)

    @Query("INSERT OR IGNORE INTO presence (user_id, is_self, sealed_secret, last_seen_at, auto_paused) VALUES (:userId, 0, NULL, NULL, 0)")
    suspend fun ensureRow(userId: String)

    @Query("UPDATE presence SET auto_paused = :paused WHERE user_id = :userId")
    suspend fun setPaused(userId: String, paused: Boolean)

    @Query("SELECT user_id FROM presence WHERE auto_paused = 1")
    suspend fun paused(): List<String>

    @Query("UPDATE presence SET last_seen_at = :at WHERE user_id = :userId")
    suspend fun setLastSeen(userId: String, at: Long)

    @Query("SELECT user_id, last_seen_at FROM presence WHERE is_self = 0 AND last_seen_at IS NOT NULL")
    fun observeLastSeen(): Flow<List<LastSeenRow>>
}

data class LastSeenRow(
    @androidx.room.ColumnInfo(name = "user_id") val userId: String,
    @androidx.room.ColumnInfo(name = "last_seen_at") val lastSeenAt: Long,
)
