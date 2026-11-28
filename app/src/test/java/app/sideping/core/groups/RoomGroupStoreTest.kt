package app.sideping.core.groups

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.security.EnvelopeRecordCipher
import app.sideping.testing.FakeKeyWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RoomGroupStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: SidePingDatabase
    private lateinit var store: RoomGroupStore
    private val gid = "00000000-0000-0000-0000-0000000000a1"
    private val mid = "00000000-0000-0000-0000-0000000000b1"
    private val me = "ME"

    private fun group(version: Long, vararg members: String, name: String = "Hikers") =
        Group(gid, name, me, version, members.map { GroupMember(it, it.lowercase()) })

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java).allowMainThreadQueries().build()
        store = RoomGroupStore(db, EnvelopeRecordCipher(File(tmp.root, "dek"), FakeKeyWrapper()), Dispatchers.Unconfined)
    }

    @After fun tearDown() = db.close()

    @Test fun `updates apply only with a higher version and never delete messages`() = runTest {
        assertTrue(store.applyUpdate(group(1, me, "B", "C"), 0))
        store.insertOutgoingText(mid, gid, me, "hello", 1, listOf("B", "C"))
        assertFalse(store.applyUpdate(group(1, me, "B", name = "Old"), 2))
        assertTrue(store.applyUpdate(group(2, me, "B", name = "Climbers"), 3))

        val g = store.get(gid)!!
        assertEquals("Climbers", g.name)
        assertEquals(setOf(me, "B"), g.members.map { it.fingerprint }.toSet())
        assertEquals("hello", store.observeMessages(gid, me).first().single().message.body)
    }

    @Test fun `per-recipient delivery counts and no downgrade`() = runTest {
        store.applyUpdate(group(1, me, "B", "C"), 0)
        store.insertOutgoingText(mid, gid, me, "hello", 1, listOf("B", "C"))
        store.setRecipientState(mid, "B", DeliveryState.DELIVERED)
        store.setRecipientState(mid, "B", DeliveryState.SENT_TO_PEER)
        val m = store.observeMessages(gid, me).first().single()
        assertEquals(1, m.delivered)
        assertEquals(2, m.recipients)
        assertEquals(listOf(mid), store.pendingFor("C").map { it.message.id })
        assertTrue(store.pendingFor("B").isEmpty())
        assertTrue(store.isRecipient(mid, "C"))
        assertFalse(store.isRecipient(mid, "Z"))
    }

    @Test fun `removed member's earlier messages keep working and left is recorded`() = runTest {
        store.applyUpdate(group(1, me, "B"), 0)
        store.insertIncomingText(mid, gid, "B", "hi", 1)
        store.markLeft(gid, 2)
        assertTrue(store.get(gid)!!.left)
        assertEquals("B", store.observeMessages(gid, me).first().single().senderId)
    }
}
