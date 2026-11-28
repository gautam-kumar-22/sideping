package app.sideping.core.messaging

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.media.EncryptedBlobStore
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
class RoomMessageStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: SidePingDatabase
    private lateinit var store: RoomMessageStore
    private val me = "ME"
    private val bob = "BOB"
    private val id1 = "00000000-0000-0000-0000-000000000001"
    private val id2 = "00000000-0000-0000-0000-000000000002"

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java)
            .allowMainThreadQueries().build()
        val cipher = EnvelopeRecordCipher(File(tmp.root, "dek"), FakeKeyWrapper())
        store = RoomMessageStore(db, cipher, EncryptedBlobStore(File(tmp.root, "blobs"), cipher), Dispatchers.Unconfined)
    }

    @After fun tearDown() = db.close()

    @Test fun `bodies are encrypted at rest`() = runTest {
        store.insertOutgoing(id1, bob, me, "secret plan", 1)
        val raw = db.messageDao().getById(id1)!!.encryptedPayload
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("secret plan"))
        assertEquals("secret plan", store.observeConversation(bob, me).first().single().body)
    }

    @Test fun `duplicate incoming message is stored once`() = runTest {
        assertTrue(store.insertIncoming(id1, bob, me, "hi", 1))
        assertFalse(store.insertIncoming(id1, bob, me, "hi again", 2))
        assertEquals(listOf("hi"), store.observeConversation(bob, me).first().map { it.body })
    }

    @Test fun `receipt from someone other than the recipient is ignored`() = runTest {
        store.insertOutgoing(id1, bob, me, "hi", 1)
        store.markSent(id1)
        store.applyReceipt(id1, from = "MALLORY", me = me, read = false, at = 2)
        assertEquals(DeliveryState.SENT_TO_PEER, store.pendingOutgoing(bob, me).single().state)
        store.applyReceipt(id1, from = bob, me = me, read = false, at = 3)
        assertTrue(store.pendingOutgoing(bob, me).isEmpty())
        assertEquals(DeliveryState.DELIVERED, store.observeConversation(bob, me).first().single().state)
    }

    @Test fun `markSent never downgrades a delivered message`() = runTest {
        store.insertOutgoing(id1, bob, me, "hi", 1)
        store.applyReceipt(id1, from = bob, me = me, read = false, at = 2)
        store.markSent(id1)
        assertEquals(DeliveryState.DELIVERED, store.observeConversation(bob, me).first().single().state)
    }

    @Test fun `summaries show latest message and unread count`() = runTest {
        store.insertIncoming(id1, bob, me, "first", 1)
        store.insertIncoming(id2, bob, me, "second", 2)
        val summary = store.observeSummaries(me).first().single()
        assertEquals("second", summary.lastMessage!!.body)
        assertEquals(2, summary.unread)
        assertEquals(listOf(id1, id2).toSet(), store.markIncomingRead(bob, me).toSet())
        assertEquals(0, store.observeSummaries(me).first().single().unread)
    }

    @Test fun `expiry only affects old unconfirmed outgoing messages`() = runTest {
        store.insertOutgoing(id1, bob, me, "old", 1)
        store.insertOutgoing(id2, bob, me, "new", 100)
        store.expireUnconfirmed(me, cutoff = 50)
        val states = store.observeConversation(bob, me).first().associate { it.body to it.state }
        assertEquals(DeliveryState.EXPIRED, states["old"])
        assertEquals(DeliveryState.QUEUED, states["new"])
    }

    @Test fun `photos are stored encrypted and retrievable`() = runTest {
        val jpeg = "JPG secret pixels".toByteArray() + ByteArray(1000) { 1 }
        store.insertOutgoingImage(id1, bob, me, jpeg, 1)
        assertTrue(store.attachment(id1)!!.contentEquals(jpeg))
        val msg = store.observeConversation(bob, me).first().single()
        assertEquals(MessageKind.IMAGE, msg.kind)
        val onDisk = File(tmp.root, "blobs/attachment/$id1").readBytes()
        assertFalse(String(onDisk, Charsets.ISO_8859_1).contains("secret pixels"))
        assertEquals(MessageKind.IMAGE, store.pendingOutgoing(bob, me).single().kind)
    }

    @Test fun `duplicate incoming photo is stored once`() = runTest {
        val jpeg = "JPG".toByteArray()
        assertTrue(store.insertIncomingImage(id1, bob, me, jpeg, 1))
        assertFalse(store.insertIncomingImage(id1, bob, me, jpeg, 2))
        assertEquals(1, store.observeConversation(bob, me).first().size)
    }
}
