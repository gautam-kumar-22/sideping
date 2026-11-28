package app.sideping.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.entity.ConversationEntity
import app.sideping.core.database.entity.ConversationType
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.database.entity.MessageEntity
import app.sideping.core.database.entity.MessageReceiptEntity
import app.sideping.core.database.entity.MessageType
import app.sideping.core.database.entity.ReceiptType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageDaoTest {
    private lateinit var db: SidePingDatabase

    @Before fun setUp() = runTest {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db.conversationDao().insertConversation(
            ConversationEntity("c1", ConversationType.DIRECT, null, createdAt = 0, lastMessageAt = null),
        )
    }

    @After fun tearDown() = db.close()

    private fun message(id: String, at: Long = 10, expiresAt: Long? = null) = MessageEntity(
        messageId = id,
        conversationId = "c1",
        senderId = "me",
        recipientId = "bob",
        encryptedPayload = byteArrayOf(1, 2, 3),
        messageType = MessageType.TEXT,
        createdAt = at,
        expiresAt = expiresAt,
        deliveryState = DeliveryState.SENT_TO_PEER,
        sequenceNumber = null,
    )

    private fun receipt(type: ReceiptType, authenticated: Boolean) =
        MessageReceiptEntity(messageId = "m1", receiverId = "bob", receiptType = type, createdAt = 20, authenticatedReceipt = authenticated)

    @Test fun `duplicate message ids are suppressed`() = runTest {
        val dao = db.messageDao()
        assertTrue(dao.insertMessage(message("m1")))
        assertFalse(dao.insertMessage(message("m1", at = 99)))
        val visible = dao.observeConversation("c1").first()
        assertEquals(1, visible.size)
        assertEquals(10, visible.single().createdAt)
    }

    @Test fun `insert bumps conversation last_message_at`() = runTest {
        db.messageDao().insertMessage(message("m1", at = 42))
        assertEquals(42L, db.conversationDao().observeAll().first().single().lastMessageAt)
    }

    @Test fun `unauthenticated receipt never marks delivered`() = runTest {
        val dao = db.messageDao()
        dao.insertMessage(message("m1"))
        dao.applyReceipt(receipt(ReceiptType.DELIVERED, authenticated = false))
        assertEquals(DeliveryState.SENT_TO_PEER, dao.getById("m1")!!.deliveryState)
    }

    @Test fun `authenticated receipts advance state and never regress`() = runTest {
        val dao = db.messageDao()
        dao.insertMessage(message("m1"))
        dao.applyReceipt(receipt(ReceiptType.DELIVERED, authenticated = true))
        assertEquals(DeliveryState.DELIVERED, dao.getById("m1")!!.deliveryState)
        dao.applyReceipt(receipt(ReceiptType.READ, authenticated = true))
        assertEquals(DeliveryState.READ, dao.getById("m1")!!.deliveryState)
        // A replayed/late DELIVERED receipt must not move READ backwards.
        dao.applyReceipt(receipt(ReceiptType.DELIVERED, authenticated = true).copy(createdAt = 30))
        assertEquals(DeliveryState.READ, dao.getById("m1")!!.deliveryState)
    }

    @Test fun `expired messages are deleted`() = runTest {
        val dao = db.messageDao()
        dao.insertMessage(message("old", expiresAt = 100))
        dao.insertMessage(message("new", expiresAt = 1_000))
        dao.insertMessage(message("forever"))
        assertEquals(1, dao.deleteExpired(now = 500))
        assertNull(dao.getById("old"))
        assertEquals(2, dao.observeConversation("c1").first().size)
    }

    @Test fun `deleting a conversation cascades to its messages`() = runTest {
        db.messageDao().insertMessage(message("m1"))
        db.conversationDao().delete("c1")
        assertNull(db.messageDao().getById("m1"))
    }
}
