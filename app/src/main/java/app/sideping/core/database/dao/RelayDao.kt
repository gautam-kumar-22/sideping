package app.sideping.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.sideping.core.database.entity.RelayForwardEntity
import app.sideping.core.database.entity.RelayPacketEntity
import app.sideping.core.database.entity.RelaySeenEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RelayDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPacket(packet: RelayPacketEntity): Long

    @Query("SELECT * FROM relay_queue WHERE expires_at > :now ORDER BY stored_at ASC")
    suspend fun livePackets(now: Long): List<RelayPacketEntity>

    @Query("DELETE FROM relay_queue WHERE packet_id = :packetId")
    suspend fun deletePacket(packetId: String)

    @Query("DELETE FROM relay_queue WHERE expires_at <= :now")
    suspend fun deleteExpiredPackets(now: Long): Int

    @Query("DELETE FROM relay_queue WHERE received_from IS NOT NULL")
    suspend fun deleteForeignPackets(): Int

    @Query("SELECT COUNT(*) FROM relay_queue WHERE received_from IS NOT NULL")
    suspend fun foreignCount(): Int

    @Query("SELECT COALESCE(SUM(LENGTH(ciphertext)), 0) FROM relay_queue WHERE received_from IS NOT NULL")
    suspend fun foreignBytes(): Long

    @Query("SELECT COUNT(*) FROM relay_queue WHERE received_from = :peer")
    suspend fun countFrom(peer: String): Int

    @Query("SELECT COUNT(*) FROM relay_queue WHERE received_from IS NOT NULL AND destination_routing_id = :destination")
    suspend fun countForDestination(destination: ByteArray): Int

    @Query("SELECT COUNT(*) AS packets, COALESCE(SUM(LENGTH(ciphertext)), 0) AS bytes FROM relay_queue WHERE received_from IS NOT NULL")
    fun observeForeignUsage(): Flow<RelayUsage>

    @Query("SELECT COUNT(*) FROM relay_queue WHERE received_from IS NULL")
    fun observeOwnCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertForward(forward: RelayForwardEntity)

    @Query("SELECT peer FROM relay_forwards WHERE packet_id = :packetId")
    suspend fun forwardedTo(packetId: String): List<String>

    @Query("DELETE FROM relay_forwards WHERE packet_id NOT IN (SELECT packet_id FROM relay_queue)")
    suspend fun deleteOrphanForwards()

    /** Returns -1 if the id was already known. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markSeen(seen: RelaySeenEntity): Long

    @Query("DELETE FROM relay_seen WHERE expires_at <= :now")
    suspend fun deleteExpiredSeen(now: Long)
}

class RelayUsage(val packets: Int, val bytes: Long)
