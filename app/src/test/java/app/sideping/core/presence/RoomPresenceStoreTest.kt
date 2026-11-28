package app.sideping.core.presence

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.security.EnvelopeRecordCipher
import app.sideping.testing.FakeKeyWrapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RoomPresenceStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: SidePingDatabase
    private lateinit var store: RoomPresenceStore
    private val secret = ByteArray(32) { (it * 7).toByte() }

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java).allowMainThreadQueries().build()
        store = RoomPresenceStore(db, EnvelopeRecordCipher(File(tmp.root, "dek"), FakeKeyWrapper()))
    }

    @After fun tearDown() = db.close()

    @Test fun `secrets are sealed at rest and round-trip`() = runTest {
        store.setOwnSecret(secret)
        store.setContactSecret("BOB", secret)
        assertArrayEquals(secret, store.ownSecret())
        assertArrayEquals(secret, store.contactSecrets()["BOB"])
        val raw = db.presenceDao().get("BOB")!!.sealedSecret!!
        assertFalse("not stored in the clear", raw.toList().windowed(secret.size).any { it == secret.toList() })
    }

    @Test fun `a sealed secret can't be moved to another row`() = runTest {
        store.setContactSecret("BOB", secret)
        val sealed = db.presenceDao().get("BOB")!!.sealedSecret
        db.presenceDao().upsert(db.presenceDao().get("BOB")!!.copy(userId = "EVE", sealedSecret = sealed))
        assertNull(store.contactSecrets()["EVE"])
        assertTrue("BOB" in store.contactSecrets())
    }

    @Test fun `manual disconnect is remembered and kept when a new secret arrives`() = runTest {
        store.setPaused("BOB", true)
        store.setContactSecret("BOB", secret)
        assertEquals(setOf("BOB"), store.pausedContacts())
        store.setPaused("BOB", false)
        assertTrue(store.pausedContacts().isEmpty())
    }

    @Test fun `last seen survives a new secret and clearing it`() = runTest {
        store.markSeen("BOB", 100)
        store.setContactSecret("BOB", secret)
        assertEquals(100L, store.observeLastSeen().first()["BOB"])
        store.clearContactSecret("BOB")
        assertTrue(store.contactSecrets().isEmpty())
        assertEquals(100L, store.observeLastSeen().first()["BOB"])
    }
}
