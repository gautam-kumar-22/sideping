package app.sideping.core.relay

import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.RelayForwardEntity
import app.sideping.core.database.entity.RelayPacketEntity
import app.sideping.core.database.entity.RelaySeenEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

data class RelayUsageStats(val packets: Int, val bytes: Long)

/** Persistence for [RelayRouter]. */
interface RelayStore {
    /** Returns false if a packet with this id is already stored. */
    suspend fun insert(packet: RelayPacketEntity): Boolean
    suspend fun live(now: Long): List<RelayPacketEntity>
    suspend fun delete(packetId: String)
    suspend fun deleteExpired(now: Long)
    suspend fun deleteForeign()
    suspend fun foreignCount(): Int
    suspend fun foreignBytes(): Long
    suspend fun countFrom(peer: String): Int
    suspend fun countForDestination(destination: ByteArray): Int
    suspend fun recordForward(packetId: String, peer: String)
    suspend fun forwardedTo(packetId: String): List<String>

    /** Returns false if [packetId] was seen before (and not yet expired). */
    suspend fun markSeen(packetId: String, expiresAt: Long): Boolean
    fun observeForeignUsage(): Flow<RelayUsageStats>
    fun observeOwnCount(): Flow<Int>
}

class RoomRelayStore @Inject constructor(db: SidePingDatabase) : RelayStore {
    private val dao = db.relayDao()

    override suspend fun insert(packet: RelayPacketEntity) = dao.insertPacket(packet) != -1L
    override suspend fun live(now: Long) = dao.livePackets(now)
    override suspend fun delete(packetId: String) = dao.deletePacket(packetId)

    override suspend fun deleteExpired(now: Long) {
        dao.deleteExpiredPackets(now)
        dao.deleteExpiredSeen(now)
        dao.deleteOrphanForwards()
    }

    override suspend fun deleteForeign() {
        dao.deleteForeignPackets()
        dao.deleteOrphanForwards()
    }

    override suspend fun foreignCount() = dao.foreignCount()
    override suspend fun foreignBytes() = dao.foreignBytes()
    override suspend fun countFrom(peer: String) = dao.countFrom(peer)
    override suspend fun countForDestination(destination: ByteArray) = dao.countForDestination(destination)
    override suspend fun recordForward(packetId: String, peer: String) = dao.insertForward(RelayForwardEntity(packetId, peer))
    override suspend fun forwardedTo(packetId: String) = dao.forwardedTo(packetId)
    override suspend fun markSeen(packetId: String, expiresAt: Long) = dao.markSeen(RelaySeenEntity(packetId, expiresAt)) != -1L
    override fun observeForeignUsage() = dao.observeForeignUsage().map { RelayUsageStats(it.packets, it.bytes) }
    override fun observeOwnCount() = dao.observeOwnCount()
}
