package app.sideping.core.groups

import androidx.room.withTransaction
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.ConversationEntity
import app.sideping.core.database.entity.ConversationMemberEntity
import app.sideping.core.database.entity.ConversationType
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.database.entity.GroupRecipientEntity
import app.sideping.core.database.entity.MemberRole
import app.sideping.core.database.entity.MessageEntity
import app.sideping.core.database.entity.MessageType
import app.sideping.core.messaging.ChatMessage
import app.sideping.core.security.RecordCipher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject
import javax.inject.Named

/** Room-backed [GroupStore]; message bodies sealed with [RecordCipher] like 1:1 messages. */
class RoomGroupStore @Inject constructor(
    private val db: SidePingDatabase,
    private val cipher: RecordCipher,
    @Named(IO_DISPATCHER) private val io: CoroutineDispatcher,
) : GroupStore {
    private val groups = db.groupDao()
    private val messages = db.messageDao()

    override fun observeGroups(): Flow<List<Group>> =
        combine(groups.observeGroups(), groups.observeGroupMembers()) { convs, members ->
            val byConv = members.groupBy { it.conversationId }
            convs.map { it.toGroup(byConv[it.conversationId].orEmpty()) }
        }

    override suspend fun get(groupId: String): Group? {
        val conv = groups.conversation(GroupIds.conversationId(groupId)) ?: return null
        return conv.toGroup(groups.members(conv.conversationId))
    }

    override suspend fun applyUpdate(group: Group, at: Long): Boolean = db.withTransaction {
        val id = GroupIds.conversationId(group.id)
        val existing = groups.conversation(id)
        if (existing != null && (existing.type != ConversationType.GROUP || group.version <= existing.membershipVersion)) return@withTransaction false
        if (existing == null) {
            groups.insertConversation(
                ConversationEntity(id, ConversationType.GROUP, group.name, at, null, group.version, group.adminId, if (group.left) at else null),
            )
        } else {
            groups.updateGroup(id, group.name, group.version, group.adminId, if (group.left) at else existing.leftAt)
        }
        val current = group.members.associateBy { it.fingerprint }
        val known = groups.members(id).associateBy { it.userId }
        for (member in group.members) {
            val role = if (member.fingerprint == group.adminId) MemberRole.ADMIN else MemberRole.MEMBER
            if (member.fingerprint !in known) {
                groups.insertMember(ConversationMemberEntity(0, id, member.fingerprint, role, at, null, member.username))
            } else {
                groups.updateMember(id, member.fingerprint, member.username, null)
            }
        }
        known.values.filter { it.userId !in current && it.removedAt == null }.forEach {
            groups.updateMember(id, it.userId, it.displayName, at)
        }
        true
    }

    override suspend fun markLeft(groupId: String, at: Long) = groups.setLeft(GroupIds.conversationId(groupId), at)

    override suspend fun insertOutgoingText(id: String, groupId: String, me: String, body: String, at: Long, recipients: List<String>) {
        db.withTransaction {
            messages.insertMessage(entity(id, groupId, me, body, at, DeliveryState.QUEUED))
            groups.insertRecipients(recipients.map { GroupRecipientEntity(id, it, DeliveryState.QUEUED) })
        }
    }

    override suspend fun insertIncomingText(id: String, groupId: String, sender: String, body: String, at: Long): Boolean =
        messages.insertMessage(entity(id, groupId, sender, body, at, DeliveryState.DELIVERED))

    override suspend fun pendingFor(peer: String): List<PendingGroupMessage> =
        groups.pendingFor(peer).map { PendingGroupMessage(it.message.conversationId.removePrefix("group:"), it.message.toChat(outgoing = true)) }

    override suspend fun setRecipientState(id: String, recipient: String, state: DeliveryState) =
        groups.setRecipientState(id, recipient, state.name)

    override suspend fun isRecipient(id: String, recipient: String) = groups.isRecipient(id, recipient) > 0

    override suspend fun expireUnconfirmed(cutoff: Long) = groups.expireUnconfirmed(cutoff)

    override fun observeMessages(groupId: String, me: String): Flow<List<GroupChatMessage>> {
        val conv = GroupIds.conversationId(groupId)
        return combine(messages.observeConversation(conv), groups.observeRecipientCounts(conv)) { list, counts ->
            val byId = counts.associateBy { it.messageId }
            list.map { m ->
                val c = byId[m.messageId]
                GroupChatMessage(m.toChat(outgoing = m.senderId == me), m.senderId, c?.delivered ?: 0, c?.total ?: 0)
            }
        }.flowOn(io)
    }

    override suspend fun markRead(groupId: String, me: String) {
        val ids = messages.unreadIncomingIds(GroupIds.conversationId(groupId), me)
        if (ids.isNotEmpty()) messages.markRead(ids)
    }

    private fun entity(id: String, groupId: String, sender: String, body: String, at: Long, state: DeliveryState) = MessageEntity(
        messageId = id,
        conversationId = GroupIds.conversationId(groupId),
        senderId = sender,
        recipientId = null,
        encryptedPayload = cipher.seal(body.toByteArray(Charsets.UTF_8), aad(id)),
        messageType = MessageType.TEXT,
        createdAt = at,
        expiresAt = null,
        deliveryState = state,
        sequenceNumber = null,
    )

    private fun MessageEntity.toChat(outgoing: Boolean) = ChatMessage(
        id = messageId,
        outgoing = outgoing,
        body = String(cipher.open(encryptedPayload, aad(messageId)), Charsets.UTF_8),
        createdAt = createdAt,
        state = deliveryState,
    )

    private fun aad(id: String) = "messages|$id".toByteArray()

    private fun ConversationEntity.toGroup(members: List<ConversationMemberEntity>) = Group(
        id = conversationId.removePrefix("group:"),
        name = title.orEmpty(),
        adminId = adminId.orEmpty(),
        version = membershipVersion,
        members = members.filter { it.removedAt == null }.map { GroupMember(it.userId, it.displayName ?: "Member") },
        left = leftAt != null,
    )
}
