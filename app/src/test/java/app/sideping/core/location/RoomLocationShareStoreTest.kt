package app.sideping.core.location

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.protocol.proto.LocationShare
import app.sideping.core.security.EnvelopeRecordCipher
import app.sideping.testing.FakeKeyWrapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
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
import java.nio.ByteBuffer

@RunWith(AndroidJUnit4::class)
class RoomLocationShareStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: SidePingDatabase
    private lateinit var store: RoomLocationShareStore
    private val id = "00000000-0000-0000-0000-0000000000a1"

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java).allowMainThreadQueries().build()
        store = RoomLocationShareStore(db, EnvelopeRecordCipher(File(tmp.root, "dek"), FakeKeyWrapper()))
    }

    @After fun tearDown() = db.close()

    @Test fun `coordinates are encrypted at rest and expire`() = runTest {
        val share = LocationShare.newBuilder().setShareId(id).setSentAt(1).setExpiresAt(100).setHasFix(true)
            .setLatitude(48.8584).setLongitude(2.2945).setAccuracyM(7f).build()
        store.saveIncoming("BOB", share, receivedAt = 10, expiresAt = 110)
        val raw = db.locationDao().incoming("BOB")!!.payload
        val lat = ByteBuffer.allocate(8).putDouble(48.8584).array().reversedArray() // protobuf doubles are little-endian
        assertFalse(raw.toList().windowed(8).any { it == lat.toList() })
        assertEquals(48.8584, store.incoming("BOB")!!.location!!.latitude, 1e-9)

        store.purgeExpired(200)
        assertTrue(store.observeIncoming().first().isEmpty())
    }

    @Test fun `own share round-trips and clears`() = runTest {
        store.setOutgoing(OutgoingShare(id, setOf("BOB", "CAROL"), 1, 2))
        assertEquals(setOf("BOB", "CAROL"), store.outgoing()!!.recipients)
        store.setOutgoing(null)
        assertNull(store.outgoing())
    }
}
