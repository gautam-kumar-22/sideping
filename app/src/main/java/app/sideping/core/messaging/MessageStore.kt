package app.sideping.core.messaging

import app.sideping.core.database.entity.DeliveryState
import kotlinx.coroutines.flow.Flow

enum class MessageKind { TEXT, IMAGE }

data class ChatMessage(
    val id: String,
    val outgoing: Boolean,
    /** Text, or empty for a photo. */
    val body: String,
    val createdAt: Long,
    val state: DeliveryState,
    val kind: MessageKind = MessageKind.TEXT,
)

data class ConversationSummary(
    val peerFingerprint: String,
    val lastMessage: ChatMessage?,
    val unread: Int,
)

/**
 * Local persistence for direct messages. Peers are identified by key fingerprint; message
 * bodies are encrypted at rest by the implementation.
 */
interface MessageStore {
    suspend fun insertOutgoing(id: String, peer: String, me: String, body: String, at: Long)

    /** Returns false if a message with this id was already stored (duplicate delivery). */
    suspend fun insertIncoming(id: String, peer: String, me: String, body: String, at: Long): Boolean

    /** [jpeg] must already be sanitised. Stored encrypted. */
    suspend fun insertOutgoingImage(id: String, peer: String, me: String, jpeg: ByteArray, at: Long)

    /** Returns false for a duplicate. [jpeg] must already be sanitised. */
    suspend fun insertIncomingImage(id: String, peer: String, me: String, jpeg: ByteArray, at: Long): Boolean

    suspend fun attachment(id: String): ByteArray?

    suspend fun pendingOutgoing(peer: String, me: String): List<ChatMessage>
    suspend fun markSent(id: String)
    suspend fun markRelayed(id: String)
    suspend fun expireUnconfirmed(me: String, cutoff: Long)

    /** Applies a receipt only if [from] is the recipient of an outgoing message [id]. */
    suspend fun applyReceipt(id: String, from: String, me: String, read: Boolean, at: Long)

    /** Marks incoming messages from [peer] read; returns the ids that changed. */
    suspend fun markIncomingRead(peer: String, me: String): List<String>

    suspend fun isBlocked(peer: String): Boolean
    suspend fun setBlocked(peer: String, blocked: Boolean, at: Long)
    fun observeBlocked(): Flow<Set<String>>

    fun observeConversation(peer: String, me: String): Flow<List<ChatMessage>>
    fun observeSummaries(me: String): Flow<List<ConversationSummary>>
}
