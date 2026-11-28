package app.sideping.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import app.sideping.core.database.dao.BlockedUserDao
import app.sideping.core.database.dao.ConversationDao
import app.sideping.core.database.dao.GroupDao
import app.sideping.core.database.dao.PresenceDao
import app.sideping.core.database.dao.LocationDao
import app.sideping.core.database.dao.MessageDao
import app.sideping.core.database.dao.RelayDao
import app.sideping.core.database.dao.SignalDao
import app.sideping.core.database.dao.SosDao
import app.sideping.core.database.dao.TrustedDeviceDao
import app.sideping.core.database.dao.UserProfileDao
import app.sideping.core.database.entity.AttachmentEntity
import app.sideping.core.database.entity.BlockedUserEntity
import app.sideping.core.database.entity.ConversationEntity
import app.sideping.core.database.entity.ConversationMemberEntity
import app.sideping.core.database.entity.GroupRecipientEntity
import app.sideping.core.database.entity.SosAlertEntity
import app.sideping.core.database.entity.SosRecipientEntity
import app.sideping.core.database.entity.MessageEntity
import app.sideping.core.database.entity.MessageReceiptEntity
import app.sideping.core.database.entity.PeerConnectionEntity
import app.sideping.core.database.entity.PresenceEntity
import app.sideping.core.database.entity.SharedLocationEntity
import app.sideping.core.database.entity.LocationShareOutEntity
import app.sideping.core.database.entity.RelayForwardEntity
import app.sideping.core.database.entity.RelayPacketEntity
import app.sideping.core.database.entity.RelaySeenEntity
import app.sideping.core.database.entity.SignalIdentityEntity
import app.sideping.core.database.entity.SignalKyberPreKeyEntity
import app.sideping.core.database.entity.SignalKyberPreKeyUsedEntity
import app.sideping.core.database.entity.SignalPreKeyEntity
import app.sideping.core.database.entity.SignalSessionEntity
import app.sideping.core.database.entity.SignalSignedPreKeyEntity
import app.sideping.core.database.entity.TrustedDeviceEntity
import app.sideping.core.database.entity.UserProfileEntity

/**
 * Local database. Every schema change must bump [version], add a migration to
 * [Migrations.ALL] and a case to MigrationTest (docs/DATABASE.md §3).
 */
@Database(
    entities = [
        UserProfileEntity::class,
        TrustedDeviceEntity::class,
        ConversationEntity::class,
        ConversationMemberEntity::class,
        MessageEntity::class,
        MessageReceiptEntity::class,
        PeerConnectionEntity::class,
        BlockedUserEntity::class,
        SignalIdentityEntity::class,
        SignalSessionEntity::class,
        SignalPreKeyEntity::class,
        SignalSignedPreKeyEntity::class,
        SignalKyberPreKeyEntity::class,
        SignalKyberPreKeyUsedEntity::class,
        RelayPacketEntity::class,
        RelayForwardEntity::class,
        RelaySeenEntity::class,
        AttachmentEntity::class,
        GroupRecipientEntity::class,
        SosAlertEntity::class,
        SosRecipientEntity::class,
        PresenceEntity::class,
        SharedLocationEntity::class,
        LocationShareOutEntity::class,
    ],
    version = SidePingDatabase.VERSION,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class SidePingDatabase : RoomDatabase() {
    abstract fun userProfileDao(): UserProfileDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun blockedUserDao(): BlockedUserDao
    abstract fun signalDao(): SignalDao
    abstract fun trustedDeviceDao(): TrustedDeviceDao
    abstract fun relayDao(): RelayDao
    abstract fun groupDao(): GroupDao
    abstract fun sosDao(): SosDao
    abstract fun presenceDao(): PresenceDao
    abstract fun locationDao(): LocationDao

    companion object {
        const val VERSION = 9
        const val NAME = "sideping.db"
    }
}
