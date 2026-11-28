package app.sideping.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.sideping.core.database.entity.LocationShareOutEntity
import app.sideping.core.database.entity.SharedLocationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationDao {
    @Upsert
    suspend fun upsertIncoming(row: SharedLocationEntity)

    @Query("SELECT * FROM shared_locations WHERE sender_id = :sender")
    suspend fun incoming(sender: String): SharedLocationEntity?

    @Query("SELECT * FROM shared_locations ORDER BY received_at DESC")
    fun observeIncoming(): Flow<List<SharedLocationEntity>>

    @Query("DELETE FROM shared_locations WHERE sender_id = :sender")
    suspend fun deleteIncoming(sender: String)

    @Query("DELETE FROM shared_locations WHERE expires_at <= :now")
    suspend fun purgeIncoming(now: Long)

    @Upsert
    suspend fun upsertOutgoing(row: LocationShareOutEntity)

    @Query("SELECT * FROM location_share_out LIMIT 1")
    suspend fun outgoing(): LocationShareOutEntity?

    @Query("SELECT * FROM location_share_out LIMIT 1")
    fun observeOutgoing(): Flow<LocationShareOutEntity?>

    @Query("DELETE FROM location_share_out")
    suspend fun clearOutgoing()
}
