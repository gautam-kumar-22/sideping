package app.sideping.testing

import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.groups.Group
import app.sideping.core.groups.GroupChatMessage
import app.sideping.core.groups.GroupStore
import app.sideping.core.groups.PendingGroupMessage
import app.sideping.core.messaging.ChatMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Mirrors RoomGroupStore's rules without a database. Test-only. */
class InMemoryGroupStore : GroupStore {
    data class Msg(val groupId: String, val m: ChatMessage, val sender: String)

    val groups = MutableStateFlow<Map<String, Group>>(emptyMap())
    val messages = MutableStateFlow<List<Msg>>(emptyList())
    val recipients = MutableStateFlow<Map<Pair<String, String>, DeliveryState>>(emptyMap())

    fun texts(groupId: String) = messages.value.filter { it.groupId == groupId }
    fun state(id: String, peer: String) = recipients.value[id to peer]

    override fun observeGroups(): Flow<List<Group>> = groups.map { it.values.toList() }
    override suspend fun get(groupId: String) = groups.value[groupId]

    override suspend fun applyUpdate(group: Group, at: Long): Boolean {
        val existing = groups.value[group.id]
        if (existing != null && group.version <= existing.version) return false
        groups.update { it + (group.id to group) }
        return true
    }

    override suspend fun markLeft(groupId: String, at: Long) =
        groups.update { m -> m[groupId]?.let { m + (groupId to it.copy(left = true)) } ?: m }

    override suspend fun insertOutgoingText(id: String, groupId: String, me: String, body: String, at: Long, recipients: List<String>) {
        messages.update { it + Msg(groupId, ChatMessage(id, true, body, at, DeliveryState.QUEUED), me) }
        this.recipients.update { r -> r + recipients.associate { (id to it) to DeliveryState.QUEUED } }
    }

    override suspend fun insertIncomingText(id: String, groupId: String, sender: String, body: String, at: Long): Boolean {
        if (messages.value.any { it.m.id == id }) return false
        messages.update { it + Msg(groupId, ChatMessage(id, false, body, at, DeliveryState.DELIVERED), sender) }
        return true
    }

    override suspend fun pendingFor(peer: String) = recipients.value
        .filter { (k, v) -> k.second == peer && v in PENDING }
        .mapNotNull { (k, _) -> messages.value.firstOrNull { it.m.id == k.first } }
        .sortedBy { it.m.createdAt }
        .map { PendingGroupMessage(it.groupId, it.m) }

    override suspend fun setRecipientState(id: String, recipient: String, state: DeliveryState) = recipients.update { r ->
        val cur = r[id to recipient] ?: return@update r
        if (cur == DeliveryState.DELIVERED || cur == DeliveryState.READ) return@update r
        if (state == DeliveryState.RELAYED && cur !in setOf(DeliveryState.QUEUED, DeliveryState.PENDING_UNKNOWN)) return@update r
        r + ((id to recipient) to state)
    }

    override suspend fun isRecipient(id: String, recipient: String) = (id to recipient) in recipients.value

    override suspend fun expireUnconfirmed(cutoff: Long) = recipients.update { r ->
        r.mapValues { (k, v) ->
            val created = messages.value.firstOrNull { it.m.id == k.first }?.m?.createdAt ?: Long.MAX_VALUE
            if (v in PENDING && created < cutoff) DeliveryState.EXPIRED else v
        }
    }

    override fun observeMessages(groupId: String, me: String): Flow<List<GroupChatMessage>> =
        combine(messages, recipients) { list, r ->
            list.filter { it.groupId == groupId }.map { msg ->
                val mine = r.filterKeys { it.first == msg.m.id }
                GroupChatMessage(msg.m, msg.sender, mine.values.count { it == DeliveryState.DELIVERED || it == DeliveryState.READ }, mine.size)
            }
        }

    override suspend fun markRead(groupId: String, me: String) = Unit

    private companion object {
        val PENDING = setOf(DeliveryState.QUEUED, DeliveryState.SENT_TO_PEER, DeliveryState.RELAYED, DeliveryState.PENDING_UNKNOWN)
    }
}
