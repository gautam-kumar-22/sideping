package app.sideping.testing

import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.messaging.ChatMessage
import app.sideping.core.messaging.ConversationSummary
import app.sideping.core.messaging.MessageKind
import app.sideping.core.messaging.MessageStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Mirrors RoomMessageStore's state rules without a database. Test-only. */
class InMemoryMessageStore : MessageStore {
    data class Row(val m: ChatMessage, val peer: String, val sender: String)

    val rows = MutableStateFlow<List<Row>>(emptyList())
    val images = HashMap<String, ByteArray>()
    private val blocked = MutableStateFlow<Set<String>>(emptySet())

    fun messages(peer: String) = rows.value.filter { it.peer == peer }.map { it.m }

    private fun set(id: String, f: (ChatMessage) -> ChatMessage) =
        rows.update { list -> list.map { if (it.m.id == id) it.copy(m = f(it.m)) else it } }

    override suspend fun insertOutgoing(id: String, peer: String, me: String, body: String, at: Long) {
        rows.update { it + Row(ChatMessage(id, true, body, at, DeliveryState.QUEUED), peer, me) }
    }

    override suspend fun insertIncoming(id: String, peer: String, me: String, body: String, at: Long): Boolean {
        if (rows.value.any { it.m.id == id }) return false
        rows.update { it + Row(ChatMessage(id, false, body, at, DeliveryState.DELIVERED), peer, peer) }
        return true
    }

    override suspend fun insertOutgoingImage(id: String, peer: String, me: String, jpeg: ByteArray, at: Long) {
        images[id] = jpeg
        rows.update { it + Row(ChatMessage(id, true, "", at, DeliveryState.QUEUED, MessageKind.IMAGE), peer, me) }
    }

    override suspend fun insertIncomingImage(id: String, peer: String, me: String, jpeg: ByteArray, at: Long): Boolean {
        if (rows.value.any { it.m.id == id }) return false
        images[id] = jpeg
        rows.update { it + Row(ChatMessage(id, false, "", at, DeliveryState.DELIVERED, MessageKind.IMAGE), peer, peer) }
        return true
    }

    override suspend fun attachment(id: String) = images[id]

    override suspend fun pendingOutgoing(peer: String, me: String) = rows.value
        .filter { it.peer == peer && it.m.outgoing && it.m.state in PENDING }.map { it.m }

    override suspend fun markSent(id: String) =
        set(id) { if (it.state == DeliveryState.QUEUED || it.state == DeliveryState.RELAYED) it.copy(state = DeliveryState.SENT_TO_PEER) else it }

    override suspend fun markRelayed(id: String) =
        set(id) { if (it.state == DeliveryState.QUEUED) it.copy(state = DeliveryState.RELAYED) else it }

    override suspend fun expireUnconfirmed(me: String, cutoff: Long) = rows.update { list ->
        list.map { if (it.m.outgoing && it.m.createdAt < cutoff && it.m.state in PENDING) it.copy(m = it.m.copy(state = DeliveryState.EXPIRED)) else it }
    }

    override suspend fun applyReceipt(id: String, from: String, me: String, read: Boolean, at: Long) {
        val row = rows.value.firstOrNull { it.m.id == id } ?: return
        if (!row.m.outgoing || row.peer != from) return
        set(id) { if (it.state == DeliveryState.READ) it else it.copy(state = if (read) DeliveryState.READ else DeliveryState.DELIVERED) }
    }

    override suspend fun markIncomingRead(peer: String, me: String): List<String> {
        val ids = rows.value.filter { it.peer == peer && !it.m.outgoing && it.m.state == DeliveryState.DELIVERED }.map { it.m.id }
        ids.forEach { id -> set(id) { it.copy(state = DeliveryState.READ) } }
        return ids
    }

    override suspend fun isBlocked(peer: String) = peer in blocked.value
    override suspend fun setBlocked(peer: String, blocked: Boolean, at: Long) =
        this.blocked.update { if (blocked) it + peer else it - peer }
    override fun observeBlocked(): Flow<Set<String>> = blocked
    override fun observeConversation(peer: String, me: String) = rows.map { list -> list.filter { it.peer == peer }.map { it.m } }
    override fun observeSummaries(me: String): Flow<List<ConversationSummary>> = rows.map { list ->
        list.groupBy { it.peer }.map { (peer, r) ->
            ConversationSummary(peer, r.last().m, r.count { !it.m.outgoing && it.m.state == DeliveryState.DELIVERED })
        }
    }

    private companion object {
        val PENDING = setOf(DeliveryState.QUEUED, DeliveryState.SENT_TO_PEER, DeliveryState.RELAYED, DeliveryState.PENDING_UNKNOWN)
    }
}
