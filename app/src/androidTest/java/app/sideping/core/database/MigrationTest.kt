package app.sideping.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the oldest exported schema migrates to the current version. Requires a device.
 * When adding version N, add a `migrate(N-1 -> N)` case here with data assertions.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val dbName = "migration-test"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), SidePingDatabase::class.java)

    @Test fun migrate1To2KeepsProfilesAndAddsSignalTables() {
        helper.createDatabase(dbName, 1).use { db ->
            db.execSQL(
                "INSERT INTO user_profiles (user_id, username, display_name, public_key, fingerprint, is_self, created_at) " +
                    "VALUES ('u1', 'alice', 'alice', x'01', 'FP', 1, 0)",
            )
        }
        helper.runMigrationsAndValidate(dbName, 2, true, Migrations.MIGRATION_1_2).use { db ->
            db.query("SELECT username, registration_id FROM user_profiles").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("alice", c.getString(0))
                assertTrue(c.isNull(1))
            }
            db.query("SELECT COUNT(*) FROM signal_sessions").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun migrate2To3AddsRelayTables() {
        helper.createDatabase(dbName, 2).close()
        helper.runMigrationsAndValidate(dbName, 3, true, Migrations.MIGRATION_2_3).use { db ->
            db.query("SELECT COUNT(*) FROM relay_queue").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun migrate3To4AddsPhotoColumnsAndAttachments() {
        helper.createDatabase(dbName, 3).use { db ->
            db.execSQL(
                "INSERT INTO user_profiles (user_id, username, display_name, public_key, fingerprint, is_self, created_at) " +
                    "VALUES ('u1', 'alice', 'alice', x'01', 'FP', 1, 0)",
            )
        }
        helper.runMigrationsAndValidate(dbName, 4, true, Migrations.MIGRATION_3_4).use { db ->
            db.query("SELECT photo_hash FROM user_profiles").use { c -> assertTrue(c.moveToFirst()); assertTrue(c.isNull(0)) }
            db.query("SELECT COUNT(*) FROM attachment_metadata").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun migrate4To5AddsGroupColumns() {
        helper.createDatabase(dbName, 4).use { db ->
            db.execSQL("INSERT INTO conversations (conversation_id, type, title, created_at, last_message_at) VALUES ('direct:X', 'DIRECT', NULL, 0, NULL)")
        }
        helper.runMigrationsAndValidate(dbName, 5, true, Migrations.MIGRATION_4_5).use { db ->
            db.query("SELECT membership_version, admin_id FROM conversations").use { c ->
                assertTrue(c.moveToFirst()); assertEquals(0, c.getInt(0)); assertTrue(c.isNull(1))
            }
            db.query("SELECT COUNT(*) FROM group_message_recipients").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun migrate5To6AddsSosTables() {
        helper.createDatabase(dbName, 5).close()
        helper.runMigrationsAndValidate(dbName, 6, true, Migrations.MIGRATION_5_6).use { db ->
            db.query("SELECT COUNT(*) FROM sos_alerts").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun migrate6To7AddsPresenceTable() {
        helper.createDatabase(dbName, 6).close()
        helper.runMigrationsAndValidate(dbName, 7, true, Migrations.MIGRATION_6_7).use { db ->
            db.query("SELECT COUNT(*) FROM presence").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun migrate7To8AddsManualDisconnectFlag() {
        helper.createDatabase(dbName, 7).use { db ->
            db.execSQL("INSERT INTO presence (user_id, is_self, sealed_secret, last_seen_at) VALUES ('BOB', 0, NULL, 5)")
        }
        helper.runMigrationsAndValidate(dbName, 8, true, Migrations.MIGRATION_7_8).use { db ->
            db.query("SELECT auto_paused, last_seen_at FROM presence WHERE user_id = 'BOB'").use { c ->
                c.moveToFirst()
                assertEquals(0, c.getInt(0))
                assertEquals(5, c.getInt(1))
            }
        }
    }

    @Test fun migrate8To9AddsLocationSharingTables() {
        helper.createDatabase(dbName, 8).close()
        helper.runMigrationsAndValidate(dbName, 9, true, Migrations.MIGRATION_8_9).use { db ->
            db.query("SELECT COUNT(*) FROM shared_locations").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
            db.query("SELECT COUNT(*) FROM location_share_out").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun oldestSchemaMigratesToCurrent() {
        helper.createDatabase(dbName, 1).close()
        // Validates the resulting schema against the exported JSON for the current version.
        helper.runMigrationsAndValidate(dbName, SidePingDatabase.VERSION, true, *Migrations.ALL)
        // And Room itself can open it with the production migration set.
        Room.databaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java, dbName)
            .addMigrations(*Migrations.ALL)
            .allowMainThreadQueries()
            .build()
            .apply { openHelper.writableDatabase; close() }
    }
}
