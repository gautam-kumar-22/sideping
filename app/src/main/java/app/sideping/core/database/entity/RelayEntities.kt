package app.sideping.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A relay packet this phone is carrying: one it originated ([receivedFrom] = null) or one
 * held for others. [ciphertext] is end-to-end encrypted by the original sender.
 */
@Entity(tableName = "relay_queue", indices = [Index("destination_routing_id"), Index("expires_at"), Index("received_from")])
data class RelayPacketEntity(
    @PrimaryKey @ColumnInfo(name = "packet_id") val packetId: String,
    @ColumnInfo(name = "destination_routing_id", typeAffinity = ColumnInfo.BLOB) val destination: ByteArray,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val ciphertext: ByteArray,
    @ColumnInfo(name = "hop_count") val hopCount: Int,
    @ColumnInfo(name = "hop_limit") val hopLimit: Int,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
    @ColumnInfo(name = "stored_at") val storedAt: Long,
    /** Fingerprint of the neighbour that handed it over; null if this phone created it. */
    @ColumnInfo(name = "received_from") val receivedFrom: String?,
    /** Local message id, only for packets this phone originated (to mark it "relayed"). */
    @ColumnInfo(name = "origin_message_id") val originMessageId: String?,
) {
    override fun equals(other: Any?): Boolean = other is RelayPacketEntity && packetId == other.packetId
    override fun hashCode(): Int = packetId.hashCode()
}

/** Which neighbours already got a copy of a packet from this phone. */
@Entity(tableName = "relay_forwards", primaryKeys = ["packet_id", "peer"])
data class RelayForwardEntity(
    @ColumnInfo(name = "packet_id") val packetId: String,
    val peer: String,
)

/** Packet ids seen recently, so copies arriving via other relays are ignored. */
@Entity(tableName = "relay_seen", indices = [Index("expires_at")])
data class RelaySeenEntity(
    @PrimaryKey @ColumnInfo(name = "packet_id") val packetId: String,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
)
