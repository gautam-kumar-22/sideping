package app.sideping.core.messaging

import androidx.room.withTransaction
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.AttachmentEntity
import app.sideping.core.database.entity.BlockedUserEntity
import app.sideping.core.database.entity.ConversationEntity
import app.sideping.core.database.entity.ConversationMemberEntity
import app.sideping.core.database.entity.ConversationType
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.database.entity.MemberRole
import app.sideping.core.database.entity.MessageEntity
import app.sideping.core.database.entity.MessageReceiptEntity
import app.sideping.core.database.entity.MessageType
import app.sideping.core.database.entity.ReceiptType
import app.sideping.core.media.BlobStore
import app.sideping.core.media.EncryptedBlobStore
import app.sideping.core.security.RecordCipher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Named

/**
 * Room-backed [MessageStore]. `messages.encrypted_payload` holds the UTF-8 body sealed with
 * [RecordCipher] (AES-GCM under the Keystore-wrapped data key, AAD = message id). The
 * libsignal ciphertext from the wire can't be decrypted twice, so it is not what's stored.
 */
class RoomMessageStore @Inject constructor(
    private val db: SidePingDatabase,
    private val cipher: RecordCipher,
    private val blobs: BlobStore,
    @Named(IO_DISPATCHER) private val io: CoroutineDispatcher,
) : MessageStore {
    private val messages = db.messageDao()
    private val conversations = db.conversationDao()
    private val blocked = db.blockedUserDao()

    override suspend fun insertOutgoing(id: String, peer: String, me: String, body: String, at: Long) {
        db.withTransaction {
            ensureConversation(peer, me, at)
            messages.insertMessage(entity(id, peer, sender = me, recipient = peer, body, at, DeliveryState.QUEUED))
        }
    }

    override suspend fun insertIncoming(id: String, peer: String, me: String, body: String, at: Long): Boolean =
        db.withTransaction {
            ensureConversation(peer, me, at)
            messages.insertMessage(entity(id, peer, sender = peer, recipient = me, body, at, DeliveryState.DELIVERED))
        }

    override suspend fun insertOutgoingImage(id: String, peer: String, me: String, jpeg: ByteArray, at: Long) {
        insertImage(id, peer, sender = me, recipient = peer, jpeg, at, DeliveryState.QUEUED)
    }

    override suspend fun insertIncomingImage(id: String, peer: String, me: String, jpeg: ByteArray, at: Long): Boolean =
        insertImage(id, peer, sender = peer, recipient = me, jpeg, at, DeliveryState.DELIVERED)

    override suspend fun attachment(id: String): ByteArray? =
        messages.attachmentFor(id)?.let { withContext(io) { blobs.get(it.localPath) } }

    private suspend fun insertImage(
        id: String,
        peer: String,
        sender: String,
        recipient: String,
        jpeg: ByteArray,
        at: Long,
        state: DeliveryState,
    ): Boolean {
        if (messages.getById(id) != null) return false
        val key = "attachment/$id"
        // File first: a crash leaves at most an orphan encrypted file, never a message without its photo.
        withContext(io) { blobs.put(key, jpeg) }
        return db.withTransaction {
            ensureConversation(peer, if (sender == peer) recipient else sender, at)
            val inserted = messages.insertMessage(entity(id, peer, sender, recipient, "", at, state, MessageType.IMAGE))
            if (inserted) {
                messages.insertAttachment(
                    AttachmentEntity(id, id, key, AttachmentAssembler.CONTENT_TYPE, jpeg.size, EncryptedBlobStore.sha256Hex(jpeg), null),
                )
            }
            inserted
        }
    }

    override suspend fun pendingOutgoing(peer: String, me: String): List<ChatMessage> =
        messages.pendingOutgoing(conversationId(peer), me).map { it.toChat(me) }

    override suspend fun markSent(id: String) = messages.markSent(id)

    override suspend fun markRelayed(id: String) = messages.markRelayed(id)

    override suspend fun expireUnconfirmed(me: String, cutoff: Long) {
        messages.expireUnconfirmed(me, cutoff)
    }

    override suspend fun applyReceipt(id: String, from: String, me: String, read: Boolean, at: Long) {
        val message = messages.getById(id) ?: return
        // Only the intended recipient can confirm delivery of our own message.
        if (message.senderId != me || message.recipientId != from) return
        messages.applyReceipt(
            MessageReceiptEntity(
                messageId = id,
                receiverId = from,
                receiptType = if (read) ReceiptType.READ else ReceiptType.DELIVERED,
                createdAt = at,
                // Arrived inside the sender-authenticated libsignal session with [from].
                authenticatedReceipt = true,
            ),
        )
    }

    override suspend fun markIncomingRead(peer: String, me: String): List<String> = db.withTransaction {
        val ids = messages.unreadIncomingIds(conversationId(peer), me)
        if (ids.isNotEmpty()) messages.markRead(ids)
        ids
    }

    override suspend fun isBlocked(peer: String): Boolean = blocked.isBlocked(peer)

    override suspend fun setBlocked(peer: String, blocked: Boolean, at: Long) {
        if (blocked) this.blocked.block(BlockedUserEntity(peer, reason = null, createdAt = at)) else this.blocked.unblock(peer)
    }

    override fun observeBlocked(): Flow<Set<String>> = blocked.observeAll().map { list -> list.map { it.userId }.toSet() }

    override fun observeConversation(peer: String, me: String): Flow<List<ChatMessage>> =
        messages.observeConversation(conversationId(peer)).map { list -> list.map { it.toChat(me) } }.flowOn(io)

    override fun observeSummaries(me: String): Flow<List<ConversationSummary>> =
        combine(messages.observeLatestPerConversation(), messages.observeUnreadCounts(me)) { latest, unread ->
            val counts = unread.associate { it.conversationId to it.unread }
            latest.map { m ->
                ConversationSummary(peerOf(m.conversationId), m.toChat(me), counts[m.conversationId] ?: 0)
            }
        }.flowOn(io)

    private suspend fun ensureConversation(peer: String, me: String, at: Long) {
        val id = conversationId(peer)
        if (conversations.insertConversationIfAbsent(ConversationEntity(id, ConversationType.DIRECT, null, at, null)) != -1L) {
            conversations.insertMembersIfAbsent(
                listOf(
                    ConversationMemberEntity(conversationId = id, userId = me, role = MemberRole.MEMBER, joinedAt = at, removedAt = null),
                    ConversationMemberEntity(conversationId = id, userId = peer, role = MemberRole.MEMBER, joinedAt = at, removedAt = null),
                ),
            )
        }
    }

    private fun entity(
        id: String,
        peer: String,
        sender: String,
        recipient: String,
        body: String,
        at: Long,
        state: DeliveryState,
        type: MessageType = MessageType.TEXT,
    ) =
        MessageEntity(
            messageId = id,
            conversationId = conversationId(peer),
            senderId = sender,
            recipientId = recipient,
            encryptedPayload = cipher.seal(body.toByteArray(Charsets.UTF_8), aad(id)),
            messageType = type,
            createdAt = at,
            expiresAt = null,
            deliveryState = state,
            sequenceNumber = null,
        )

    private fun MessageEntity.toChat(me: String) = ChatMessage(
        id = messageId,
        outgoing = senderId == me,
        body = String(cipher.open(encryptedPayload, aad(messageId)), Charsets.UTF_8),
        createdAt = createdAt,
        state = deliveryState,
        kind = if (messageType == MessageType.IMAGE) MessageKind.IMAGE else MessageKind.TEXT,
    )

    private fun aad(id: String) = "messages|$id".toByteArray()

    companion object {
        fun conversationId(peer: String) = "direct:$peer"
        fun peerOf(conversationId: String) = conversationId.removePrefix("direct:")
    }
}
