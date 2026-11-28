package app.sideping.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * All schema migrations, in order. Never use destructive fallback.
 * Each migration needs a case in androidTest MigrationTest.
 */
object Migrations {

    /** v2: libsignal protocol state tables + local registration id. */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `user_profiles` ADD COLUMN `registration_id` INTEGER")
            db.execSQL("CREATE TABLE IF NOT EXISTS `signal_identities` (`address` TEXT NOT NULL, `identity_key` BLOB NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`address`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `signal_sessions` (`address` TEXT NOT NULL, `device_id` INTEGER NOT NULL, `record` BLOB NOT NULL, PRIMARY KEY(`address`, `device_id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `signal_prekeys` (`id` INTEGER NOT NULL, `record` BLOB NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `signal_signed_prekeys` (`id` INTEGER NOT NULL, `record` BLOB NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `signal_kyber_prekeys` (`id` INTEGER NOT NULL, `record` BLOB NOT NULL, `created_at` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `signal_kyber_prekeys_used` (`kyber_prekey_id` INTEGER NOT NULL, `signed_prekey_id` INTEGER NOT NULL, `base_key` BLOB NOT NULL, PRIMARY KEY(`kyber_prekey_id`, `signed_prekey_id`, `base_key`))")
        }
    }

    /** v3: relay queue, forward log and seen-packet ids (store-and-forward). */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `relay_queue` (`packet_id` TEXT NOT NULL, `destination_routing_id` BLOB NOT NULL, `ciphertext` BLOB NOT NULL, `hop_count` INTEGER NOT NULL, `hop_limit` INTEGER NOT NULL, `expires_at` INTEGER NOT NULL, `stored_at` INTEGER NOT NULL, `received_from` TEXT, `origin_message_id` TEXT, PRIMARY KEY(`packet_id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_relay_queue_destination_routing_id` ON `relay_queue` (`destination_routing_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_relay_queue_expires_at` ON `relay_queue` (`expires_at`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_relay_queue_received_from` ON `relay_queue` (`received_from`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `relay_forwards` (`packet_id` TEXT NOT NULL, `peer` TEXT NOT NULL, PRIMARY KEY(`packet_id`, `peer`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `relay_seen` (`packet_id` TEXT NOT NULL, `expires_at` INTEGER NOT NULL, PRIMARY KEY(`packet_id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_relay_seen_expires_at` ON `relay_seen` (`expires_at`)")
        }
    }

    /** v4: profile photo hash and attachment metadata (photo messages). */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `user_profiles` ADD COLUMN `photo_hash` TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS `attachment_metadata` (`attachment_id` TEXT NOT NULL, `message_id` TEXT NOT NULL, `local_path` TEXT NOT NULL, `content_type` TEXT NOT NULL, `size_bytes` INTEGER NOT NULL, `content_hash` TEXT NOT NULL, `expires_at` INTEGER, PRIMARY KEY(`attachment_id`), FOREIGN KEY(`message_id`) REFERENCES `messages`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_attachment_metadata_message_id` ON `attachment_metadata` (`message_id`)")
        }
    }

    /** v5: group state on conversations/members and per-recipient delivery for groups. */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `conversations` ADD COLUMN `membership_version` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `conversations` ADD COLUMN `admin_id` TEXT")
            db.execSQL("ALTER TABLE `conversations` ADD COLUMN `left_at` INTEGER")
            db.execSQL("ALTER TABLE `conversation_members` ADD COLUMN `display_name` TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS `group_message_recipients` (`message_id` TEXT NOT NULL, `recipient_id` TEXT NOT NULL, `delivery_state` TEXT NOT NULL, PRIMARY KEY(`message_id`, `recipient_id`), FOREIGN KEY(`message_id`) REFERENCES `messages`(`message_id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_group_message_recipients_recipient_id` ON `group_message_recipients` (`recipient_id`)")
        }
    }

    /** v6: SOS alerts and their per-contact delivery. */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `sos_alerts` (`alert_id` TEXT NOT NULL, `sender_id` TEXT NOT NULL, `outgoing` INTEGER NOT NULL, `payload` BLOB NOT NULL, `received_at` INTEGER NOT NULL, `cancelled_at` INTEGER, PRIMARY KEY(`alert_id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sos_alerts_sender_id` ON `sos_alerts` (`sender_id`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sos_alerts_received_at` ON `sos_alerts` (`received_at`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `sos_recipients` (`alert_id` TEXT NOT NULL, `recipient_id` TEXT NOT NULL, `delivery_state` TEXT NOT NULL, PRIMARY KEY(`alert_id`, `recipient_id`), FOREIGN KEY(`alert_id`) REFERENCES `sos_alerts`(`alert_id`) ON UPDATE NO ACTION ON DELETE CASCADE )")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_sos_recipients_recipient_id` ON `sos_recipients` (`recipient_id`)")
        }
    }

    /** v7: presence secrets (own and contacts') and when each contact was last seen nearby. */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `presence` (`user_id` TEXT NOT NULL, `is_self` INTEGER NOT NULL, `sealed_secret` BLOB, `last_seen_at` INTEGER, PRIMARY KEY(`user_id`))")
        }
    }

    /** v8: remember a manual Disconnect so auto-reconnect stays off for that contact. */
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `presence` ADD COLUMN `auto_paused` INTEGER NOT NULL DEFAULT 0")
        }
    }

    /** v9: live location sharing (contacts' latest shared location; our own active share). */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS `shared_locations` (`sender_id` TEXT NOT NULL, `share_id` TEXT NOT NULL, `payload` BLOB NOT NULL, `received_at` INTEGER NOT NULL, `expires_at` INTEGER NOT NULL, PRIMARY KEY(`sender_id`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `location_share_out` (`share_id` TEXT NOT NULL, `recipients` TEXT NOT NULL, `started_at` INTEGER NOT NULL, `expires_at` INTEGER NOT NULL, PRIMARY KEY(`share_id`))")
        }
    }

    val ALL: Array<Migration> = arrayOf(
        MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9,
    )
}
