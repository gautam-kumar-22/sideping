package app.sideping.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.sideping.core.database.entity.AttachmentEntity
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.database.entity.MessageEntity
import app.sideping.core.database.entity.MessageReceiptEntity
import app.sideping.core.database.entity.ReceiptType
import kotlinx.coroutines.flow.Flow

class UnreadCount(
    @ColumnInfo(name = "conversation_id") val conversationId: String,
    val unread: Int,
)

@Dao
interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAttachment(attachment: AttachmentEntity): Long

    @Query("SELECT * FROM attachment_metadata WHERE message_id = :messageId")
    suspend fun attachmentFor(messageId: String): AttachmentEntity?

    /**
     * Inserts a message unless one with the same id already exists.
     * Returns the row id, or -1 if it was a duplicate (at-least-once transport).
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(message: MessageEntity): Long

    @Query("UPDATE conversations SET last_message_at = :at WHERE conversation_id = :conversationId AND (last_message_at IS NULL OR last_message_at < :at)")
    suspend fun touchConversation(conversationId: String, at: Long)

    /** Inserts and bumps the conversation atomically. Returns false for duplicates. */
    @Transaction
    suspend fun insertMessage(message: MessageEntity): Boolean {
        val inserted = insertIfAbsent(message) != -1L
        if (inserted) touchConversation(message.conversationId, message.createdAt)
        return inserted
    }

    @Query("SELECT * FROM messages WHERE conversation_id = :conversationId ORDER BY created_at ASC")
    fun observeConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE message_id = :messageId")
    suspend fun getById(messageId: String): MessageEntity?

    @Query("UPDATE messages SET delivery_state = :state WHERE message_id = :messageId")
    suspend fun updateState(messageId: String, state: DeliveryState)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReceiptIfAbsent(receipt: MessageReceiptEntity): Long

    /**
     * Records a receipt and advances the message state. Unauthenticated receipts are stored
     * for diagnostics but never move a message to DELIVERED/READ (docs/DATABASE.md §2).
     */
    @Transaction
    suspend fun applyReceipt(receipt: MessageReceiptEntity) {
        insertReceiptIfAbsent(receipt)
        if (!receipt.authenticatedReceipt) return
        val current = getById(receipt.messageId) ?: return
        val target = when (receipt.receiptType) {
            ReceiptType.DELIVERED -> DeliveryState.DELIVERED
            ReceiptType.READ -> DeliveryState.READ
        }
        // Never move backwards, e.g. a late DELIVERED after READ.
        if (current.deliveryState != DeliveryState.READ) updateState(receipt.messageId, target)
    }

    /** Outgoing messages not yet confirmed by the recipient, oldest first. */
    @Query(
        "SELECT * FROM messages WHERE conversation_id = :conversationId AND sender_id = :me " +
            "AND delivery_state IN ('QUEUED', 'SENT_TO_PEER', 'RELAYED', 'PENDING_UNKNOWN') ORDER BY created_at ASC",
    )
    suspend fun pendingOutgoing(conversationId: String, me: String): List<MessageEntity>

    /** Upgrades to SENT_TO_PEER (handed directly to the recipient's radio); never downgrades a delivered/read message. */
    @Query("UPDATE messages SET delivery_state = 'SENT_TO_PEER' WHERE message_id = :messageId AND delivery_state IN ('QUEUED', 'RELAYED', 'PENDING_UNKNOWN')")
    suspend fun markSent(messageId: String)

    /** A relay took a copy. Only upgrades a still-queued message. */
    @Query("UPDATE messages SET delivery_state = 'RELAYED' WHERE message_id = :messageId AND delivery_state IN ('QUEUED', 'PENDING_UNKNOWN')")
    suspend fun markRelayed(messageId: String)

    /** Gives up on old unconfirmed outgoing messages. A late authenticated receipt can still mark them delivered. */
    @Query(
        "UPDATE messages SET delivery_state = 'EXPIRED' WHERE sender_id = :me AND created_at < :cutoff " +
            "AND delivery_state IN ('QUEUED', 'SENT_TO_PEER', 'RELAYED', 'PENDING_UNKNOWN')",
    )
    suspend fun expireUnconfirmed(me: String, cutoff: Long): Int

    @Query("SELECT message_id FROM messages WHERE conversation_id = :conversationId AND sender_id != :me AND delivery_state = 'DELIVERED'")
    suspend fun unreadIncomingIds(conversationId: String, me: String): List<String>

    @Query("UPDATE messages SET delivery_state = 'READ' WHERE message_id IN (:ids)")
    suspend fun markRead(ids: List<String>)

    /** Latest message of every conversation. */
    @Query(
        "SELECT m.* FROM messages m WHERE m.created_at = " +
            "(SELECT MAX(created_at) FROM messages WHERE conversation_id = m.conversation_id) " +
            "GROUP BY m.conversation_id",
    )
    fun observeLatestPerConversation(): Flow<List<MessageEntity>>

    @Query(
        "SELECT conversation_id, COUNT(*) AS unread FROM messages " +
            "WHERE sender_id != :me AND delivery_state = 'DELIVERED' GROUP BY conversation_id",
    )
    fun observeUnreadCounts(me: String): Flow<List<UnreadCount>>

    @Query("DELETE FROM messages WHERE expires_at IS NOT NULL AND expires_at <= :now")
    suspend fun deleteExpired(now: Long): Int
}
