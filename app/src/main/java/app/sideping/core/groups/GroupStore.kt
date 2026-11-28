package app.sideping.core.groups

import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.messaging.ChatMessage
import kotlinx.coroutines.flow.Flow

data class GroupMember(val fingerprint: String, val username: String)

/** Group state as last set by its admin. [left] = this phone left or was removed. */
data class Group(
    val id: String,
    val name: String,
    val adminId: String,
    val version: Long,
    val members: List<GroupMember>,
    val left: Boolean = false,
) {
    fun isMember(fingerprint: String) = members.any { it.fingerprint == fingerprint }
}

/** An outgoing group message's per-member progress, or the sender of an incoming one. */
data class GroupChatMessage(
    val message: ChatMessage,
    val senderId: String,
    val delivered: Int = 0,
    val recipients: Int = 0,
)

data class PendingGroupMessage(val groupId: String, val message: ChatMessage)

interface GroupStore {
    fun observeGroups(): Flow<List<Group>>
    suspend fun get(groupId: String): Group?

    /** Stores [group] if new or its version is higher; returns false otherwise. */
    suspend fun applyUpdate(group: Group, at: Long): Boolean
    suspend fun markLeft(groupId: String, at: Long)

    suspend fun insertOutgoingText(id: String, groupId: String, me: String, body: String, at: Long, recipients: List<String>)

    /** Returns false for a duplicate. */
    suspend fun insertIncomingText(id: String, groupId: String, sender: String, body: String, at: Long): Boolean

    suspend fun pendingFor(peer: String): List<PendingGroupMessage>
    suspend fun setRecipientState(id: String, recipient: String, state: DeliveryState)

    /** True if [recipient] is one of the recipients of outgoing group message [id]. */
    suspend fun isRecipient(id: String, recipient: String): Boolean
    suspend fun expireUnconfirmed(cutoff: Long)

    fun observeMessages(groupId: String, me: String): Flow<List<GroupChatMessage>>

    /** Marks incoming messages in the group read (locally; no read receipts in groups yet). */
    suspend fun markRead(groupId: String, me: String)
}

object GroupIds {
    fun conversationId(groupId: String) = "group:$groupId"
}
