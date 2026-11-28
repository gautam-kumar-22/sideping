package app.sideping.testing

import app.sideping.core.database.entity.RelayPacketEntity
import app.sideping.core.relay.RelayStore
import app.sideping.core.relay.RelayUsageStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** Mirrors RoomRelayStore without a database. Test-only. */
class InMemoryRelayStore : RelayStore {
    val packets = MutableStateFlow<Map<String, RelayPacketEntity>>(emptyMap())
    private val forwards = HashMap<String, MutableSet<String>>()
    private val seen = HashMap<String, Long>()

    fun foreign() = packets.value.values.filter { it.receivedFrom != null }

    override suspend fun insert(packet: RelayPacketEntity): Boolean {
        if (packet.packetId in packets.value) return false
        packets.value = packets.value + (packet.packetId to packet)
        return true
    }
    override suspend fun live(now: Long) = packets.value.values.filter { it.expiresAt > now }.sortedBy { it.storedAt }
    override suspend fun delete(packetId: String) { packets.value = packets.value - packetId }
    override suspend fun deleteExpired(now: Long) {
        packets.value = packets.value.filterValues { it.expiresAt > now }
        seen.entries.removeIf { it.value <= now }
    }
    override suspend fun deleteForeign() { packets.value = packets.value.filterValues { it.receivedFrom == null } }
    override suspend fun foreignCount() = foreign().size
    override suspend fun foreignBytes() = foreign().sumOf { it.ciphertext.size.toLong() }
    override suspend fun countFrom(peer: String) = packets.value.values.count { it.receivedFrom == peer }
    override suspend fun countForDestination(destination: ByteArray) = foreign().count { it.destination.contentEquals(destination) }
    override suspend fun recordForward(packetId: String, peer: String) { forwards.getOrPut(packetId) { HashSet() } += peer }
    override suspend fun forwardedTo(packetId: String) = forwards[packetId].orEmpty().toList()
    override suspend fun markSeen(packetId: String, expiresAt: Long): Boolean {
        if (packetId in seen) return false
        seen[packetId] = expiresAt
        return true
    }
    override fun observeOwnCount(): Flow<Int> = packets.map { m -> m.values.count { it.receivedFrom == null } }
    override fun observeForeignUsage(): Flow<RelayUsageStats> =
        packets.map { m -> m.values.filter { it.receivedFrom != null }.let { l -> RelayUsageStats(l.size, l.sumOf { it.ciphertext.size.toLong() }) } }
}
