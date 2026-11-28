package app.sideping.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A SidePing user known to this device: the local user ([isSelf] = true) or a contact.
 * Holds public material only. Private keys never live in the database.
 */
@Entity(
    tableName = "user_profiles",
    indices = [Index("fingerprint", unique = true)],
)
data class UserProfileEntity(
    @PrimaryKey @ColumnInfo(name = "user_id") val userId: String,
    val username: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "public_key", typeAffinity = ColumnInfo.BLOB) val publicKey: ByteArray,
    val fingerprint: String,
    @ColumnInfo(name = "is_self") val isSelf: Boolean,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** libsignal registration id; set for the local user only (schema v2). */
    @ColumnInfo(name = "registration_id") val registrationId: Int? = null,
    /** SHA-256 (hex) of the current profile photo, or null for none (schema v4). */
    @ColumnInfo(name = "photo_hash") val photoHash: String? = null,
) {
    // ByteArray fields need content-based equality.
    override fun equals(other: Any?): Boolean =
        other is UserProfileEntity && userId == other.userId && username == other.username &&
            displayName == other.displayName && publicKey.contentEquals(other.publicKey) &&
            fingerprint == other.fingerprint && isSelf == other.isSelf && createdAt == other.createdAt &&
            registrationId == other.registrationId && photoHash == other.photoHash

    override fun hashCode(): Int = userId.hashCode()
}

@Entity(
    tableName = "trusted_devices",
    foreignKeys = [
        ForeignKey(
            entity = UserProfileEntity::class,
            parentColumns = ["user_id"],
            childColumns = ["user_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("user_id"), Index("fingerprint", unique = true)],
)
data class TrustedDeviceEntity(
    @PrimaryKey @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "public_key", typeAffinity = ColumnInfo.BLOB) val publicKey: ByteArray,
    val fingerprint: String,
    @ColumnInfo(name = "trust_level") val trustLevel: TrustLevel,
    @ColumnInfo(name = "verified_at") val verifiedAt: Long?,
    @ColumnInfo(name = "key_changed_at") val keyChangedAt: Long?,
) {
    override fun equals(other: Any?): Boolean =
        other is TrustedDeviceEntity && deviceId == other.deviceId && userId == other.userId &&
            publicKey.contentEquals(other.publicKey) && fingerprint == other.fingerprint &&
            trustLevel == other.trustLevel && verifiedAt == other.verifiedAt &&
            keyChangedAt == other.keyChangedAt

    override fun hashCode(): Int = deviceId.hashCode()
}

@Entity(tableName = "conversations", indices = [Index("last_message_at")])
data class ConversationEntity(
    @PrimaryKey @ColumnInfo(name = "conversation_id") val conversationId: String,
    val type: ConversationType,
    val title: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "last_message_at") val lastMessageAt: Long?,
    /** Group state version from the admin's latest update (schema v5). */
    @ColumnInfo(name = "membership_version", defaultValue = "0") val membershipVersion: Long = 0,
    /** Fingerprint of the group's admin (creator). */
    @ColumnInfo(name = "admin_id") val adminId: String? = null,
    /** Set when this phone left or was removed from the group. */
    @ColumnInfo(name = "left_at") val leftAt: Long? = null,
)

@Entity(
    tableName = "conversation_members",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["conversation_id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["conversation_id", "user_id"], unique = true), Index("user_id")],
)
data class ConversationMemberEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    @ColumnInfo(name = "user_id") val userId: String,
    val role: MemberRole,
    @ColumnInfo(name = "joined_at") val joinedAt: Long,
    @ColumnInfo(name = "removed_at") val removedAt: Long?,
    /** Username as listed by the group admin (members may not be contacts). */
    @ColumnInfo(name = "display_name") val displayName: String? = null,
)

/**
 * A message as stored locally. [encryptedPayload] is ciphertext produced by the
 * secure-messaging layer; plaintext is never persisted in this table.
 * [messageId] is globally unique and is the deduplication key.
 */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["conversation_id"],
            childColumns = ["conversation_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["conversation_id", "created_at"]),
        Index("delivery_state"),
        Index("expires_at"),
    ],
)
data class MessageEntity(
    @PrimaryKey @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    @ColumnInfo(name = "sender_id") val senderId: String,
    @ColumnInfo(name = "recipient_id") val recipientId: String?,
    @ColumnInfo(name = "encrypted_payload", typeAffinity = ColumnInfo.BLOB) val encryptedPayload: ByteArray,
    @ColumnInfo(name = "message_type") val messageType: MessageType,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "expires_at") val expiresAt: Long?,
    @ColumnInfo(name = "delivery_state") val deliveryState: DeliveryState,
    @ColumnInfo(name = "sequence_number") val sequenceNumber: Long?,
) {
    override fun equals(other: Any?): Boolean =
        other is MessageEntity && messageId == other.messageId &&
            conversationId == other.conversationId && senderId == other.senderId &&
            recipientId == other.recipientId &&
            encryptedPayload.contentEquals(other.encryptedPayload) &&
            messageType == other.messageType && createdAt == other.createdAt &&
            expiresAt == other.expiresAt && deliveryState == other.deliveryState &&
            sequenceNumber == other.sequenceNumber

    override fun hashCode(): Int = messageId.hashCode()
}

@Entity(
    tableName = "message_receipts",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["message_id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["message_id", "receiver_id", "receipt_type"], unique = true)],
)
data class MessageReceiptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "receiver_id") val receiverId: String,
    @ColumnInfo(name = "receipt_type") val receiptType: ReceiptType,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** True only if the receipt was cryptographically authenticated as coming from [receiverId]. */
    @ColumnInfo(name = "authenticated_receipt") val authenticatedReceipt: Boolean,
)

/** Transport-level sighting. [peerRoutingId] is a rotating transport identifier, not an identity. */
@Entity(tableName = "peer_connections", indices = [Index("peer_routing_id"), Index("last_seen_at")])
data class PeerConnectionEntity(
    @PrimaryKey @ColumnInfo(name = "connection_id") val connectionId: String,
    @ColumnInfo(name = "peer_routing_id") val peerRoutingId: String,
    @ColumnInfo(name = "connection_state") val connectionState: PeerConnectionState,
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long,
)

@Entity(tableName = "blocked_users")
data class BlockedUserEntity(
    @PrimaryKey @ColumnInfo(name = "user_id") val userId: String,
    val reason: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** A stored attachment; the file itself is encrypted in app-private storage (schema v4). */
@Entity(
    tableName = "attachment_metadata",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["message_id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("message_id", unique = true)],
)
data class AttachmentEntity(
    @PrimaryKey @ColumnInfo(name = "attachment_id") val attachmentId: String,
    @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "local_path") val localPath: String,
    @ColumnInfo(name = "content_type") val contentType: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Int,
    @ColumnInfo(name = "content_hash") val contentHash: String,
    @ColumnInfo(name = "expires_at") val expiresAt: Long?,
)

/** Per-recipient delivery of an outgoing group message (pairwise fan-out, schema v5). */
@Entity(
    tableName = "group_message_recipients",
    primaryKeys = ["message_id", "recipient_id"],
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["message_id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("recipient_id")],
)
data class GroupRecipientEntity(
    @ColumnInfo(name = "message_id") val messageId: String,
    @ColumnInfo(name = "recipient_id") val recipientId: String,
    @ColumnInfo(name = "delivery_state") val deliveryState: DeliveryState,
)

/**
 * An SOS alert sent or received (schema v6). [payload] is the `SosAlert` protobuf (note and
 * location) sealed with RecordCipher; only routing/timing fields are in clear.
 */
@Entity(tableName = "sos_alerts", indices = [Index("sender_id"), Index("received_at")])
data class SosAlertEntity(
    @PrimaryKey @ColumnInfo(name = "alert_id") val alertId: String,
    @ColumnInfo(name = "sender_id") val senderId: String,
    val outgoing: Boolean,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val payload: ByteArray,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
    @ColumnInfo(name = "cancelled_at") val cancelledAt: Long?,
) {
    override fun equals(other: Any?): Boolean =
        other is SosAlertEntity && alertId == other.alertId && cancelledAt == other.cancelledAt && payload.contentEquals(other.payload)

    override fun hashCode(): Int = alertId.hashCode()
}

/** Per-contact delivery of an outgoing SOS alert. */
@Entity(
    tableName = "sos_recipients",
    primaryKeys = ["alert_id", "recipient_id"],
    foreignKeys = [
        ForeignKey(
            entity = SosAlertEntity::class,
            parentColumns = ["alert_id"],
            childColumns = ["alert_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("recipient_id")],
)
data class SosRecipientEntity(
    @ColumnInfo(name = "alert_id") val alertId: String,
    @ColumnInfo(name = "recipient_id") val recipientId: String,
    @ColumnInfo(name = "delivery_state") val deliveryState: DeliveryState,
)

/**
 * Presence secrets (v7): this phone's own (is_self) and each contact's, sealed with RecordCipher
 * (AAD = "presence|<user_id>"). [lastSeenAt] is when a contact was last detected nearby;
 * stored only on this phone.
 */
@Entity(tableName = "presence")
data class PresenceEntity(
    @PrimaryKey @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "is_self") val isSelf: Boolean,
    @ColumnInfo(name = "sealed_secret", typeAffinity = ColumnInfo.BLOB) val sealedSecret: ByteArray?,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long?,
    /** v8: someone tapped Disconnect; reconnect only when asked and accepted. */
    @ColumnInfo(name = "auto_paused", defaultValue = "0") val autoPaused: Boolean = false,
)

/** v9: latest live location each contact is sharing with this phone (sealed LocationShare). */
@Entity(tableName = "shared_locations")
data class SharedLocationEntity(
    @PrimaryKey @ColumnInfo(name = "sender_id") val senderId: String,
    @ColumnInfo(name = "share_id") val shareId: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val payload: ByteArray,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
    /** In this phone's clock. */
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
)

/** v9: this phone's own active location share (at most one row). */
@Entity(tableName = "location_share_out")
data class LocationShareOutEntity(
    @PrimaryKey @ColumnInfo(name = "share_id") val shareId: String,
    /** Comma-separated recipient fingerprints. */
    val recipients: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "expires_at") val expiresAt: Long,
)
