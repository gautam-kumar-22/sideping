package app.sideping.core.sos

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.protocol.proto.SosAlert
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

@RunWith(AndroidJUnit4::class)
class RoomSosStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: SidePingDatabase
    private lateinit var store: RoomSosStore
    private val id = "00000000-0000-0000-0000-0000000000e1"

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java).allowMainThreadQueries().build()
        store = RoomSosStore(db, EnvelopeRecordCipher(File(tmp.root, "dek"), FakeKeyWrapper()))
    }

    @After fun tearDown() = db.close()

    private val alert = SosAlert.newBuilder().setAlertId(id).setSentAt(5).setNote("north gate").setHasLocation(true)
        .setLatitude(48.8584).setLongitude(2.2945).setAccuracyM(8f).build()

    @Test fun `note and location are encrypted at rest`() = runTest {
        store.insertOutgoing(alert, "ME", listOf("B"), 1)
        val raw = db.sosDao().get(id)!!.payload
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("north gate"))
        val view = store.observeAlerts().first().single()
        assertEquals("north gate", view.note)
        assertEquals(48.8584, view.location!!.latitude, 1e-9)
    }

    @Test fun `delivery counts, pending and cancel`() = runTest {
        store.insertOutgoing(alert, "ME", listOf("B", "C"), 1)
        store.setRecipientState(id, "B", DeliveryState.DELIVERED)
        assertEquals(listOf(id), store.pendingFor("C").map { it.alertId })
        assertTrue(store.pendingFor("B").isEmpty())
        val v = store.observeAlerts().first().single()
        assertEquals(1, v.delivered); assertEquals(2, v.recipients)

        assertTrue(store.cancel(alert.toBuilder().setCancelled(true).build(), 2))
        assertFalse(store.cancel(alert.toBuilder().setCancelled(true).build(), 3))
        assertNull(store.activeOutgoing())
        assertTrue(store.pendingFor("C").single().cancelled)
    }
}
