package app.sideping.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.sideping.core.database.entity.BlockedUserEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BlockedUserDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun block(user: BlockedUserEntity)

    @Query("DELETE FROM blocked_users WHERE user_id = :userId")
    suspend fun unblock(userId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM blocked_users WHERE user_id = :userId)")
    suspend fun isBlocked(userId: String): Boolean

    @Query("SELECT * FROM blocked_users ORDER BY created_at DESC")
    fun observeAll(): Flow<List<BlockedUserEntity>>
}
