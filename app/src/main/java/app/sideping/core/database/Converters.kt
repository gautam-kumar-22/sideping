package app.sideping.core.database

import androidx.room.TypeConverter
import app.sideping.core.database.entity.ConversationType
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.database.entity.MemberRole
import app.sideping.core.database.entity.MessageType
import app.sideping.core.database.entity.PeerConnectionState
import app.sideping.core.database.entity.ReceiptType
import app.sideping.core.database.entity.TrustLevel

/**
 * Enums are stored by name (not ordinal) so reordering constants never corrupts data.
 * Renaming a constant requires a migration.
 */
class Converters {
    @TypeConverter fun fromConversationType(v: ConversationType): String = v.name
    @TypeConverter fun toConversationType(v: String): ConversationType = ConversationType.valueOf(v)

    @TypeConverter fun fromMemberRole(v: MemberRole): String = v.name
    @TypeConverter fun toMemberRole(v: String): MemberRole = MemberRole.valueOf(v)

    @TypeConverter fun fromTrustLevel(v: TrustLevel): String = v.name
    @TypeConverter fun toTrustLevel(v: String): TrustLevel = TrustLevel.valueOf(v)

    @TypeConverter fun fromDeliveryState(v: DeliveryState): String = v.name
    @TypeConverter fun toDeliveryState(v: String): DeliveryState = DeliveryState.valueOf(v)

    @TypeConverter fun fromMessageType(v: MessageType): String = v.name
    @TypeConverter fun toMessageType(v: String): MessageType = MessageType.valueOf(v)

    @TypeConverter fun fromReceiptType(v: ReceiptType): String = v.name
    @TypeConverter fun toReceiptType(v: String): ReceiptType = ReceiptType.valueOf(v)

    @TypeConverter fun fromPeerConnectionState(v: PeerConnectionState): String = v.name
    @TypeConverter fun toPeerConnectionState(v: String): PeerConnectionState = PeerConnectionState.valueOf(v)
}
