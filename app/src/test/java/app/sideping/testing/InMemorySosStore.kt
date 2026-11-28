package app.sideping.testing

import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.protocol.proto.SosAlert
import app.sideping.core.sos.SosAlertView
import app.sideping.core.sos.SosLocation
import app.sideping.core.sos.SosStore
import app.sideping.core.sos.StoredSos
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update

/** Mirrors RoomSosStore without a database. Test-only. */
class InMemorySosStore : SosStore {
    data class Row(val alert: SosAlert, val sender: String, val outgoing: Boolean, val receivedAt: Long, val cancelledAt: Long?)

    val rows = MutableStateFlow<Map<String, Row>>(emptyMap())
    val recipients = MutableStateFlow<Map<Pair<String, String>, DeliveryState>>(emptyMap())

    fun incoming() = rows.value.values.filter { !it.outgoing }
    fun state(id: String, peer: String) = recipients.value[id to peer]

    override fun observeAlerts(): Flow<List<SosAlertView>> = combine(rows, recipients) { r, rec ->
        r.values.map { row ->
            val a = row.alert
            val mine = rec.filterKeys { it.first == a.alertId }
            SosAlertView(
                a.alertId, row.sender, row.outgoing, a.note,
                if (a.hasLocation) SosLocation(a.latitude, a.longitude, a.accuracyM) else null,
                a.sentAt, row.receivedAt, row.cancelledAt != null,
                mine.values.count { it == DeliveryState.DELIVERED }, mine.size,
            )
        }
    }

    override suspend fun get(id: String) = rows.value[id]?.let { StoredSos(it.alert, it.sender, it.outgoing) }
    override suspend fun activeOutgoing() = rows.value.values.firstOrNull { it.outgoing && it.cancelledAt == null }?.alert

    override suspend fun insertOutgoing(alert: SosAlert, me: String, recipients: Collection<String>, at: Long) {
        rows.update { it + (alert.alertId to Row(alert, me, true, at, null)) }
        this.recipients.update { r -> r + recipients.associate { (alert.alertId to it) to DeliveryState.QUEUED } }
    }

    override suspend fun insertIncoming(alert: SosAlert, sender: String, at: Long): Boolean {
        if (alert.alertId in rows.value) return false
        rows.update { it + (alert.alertId to Row(alert, sender, false, at, if (alert.cancelled) at else null)) }
        return true
    }

    override suspend fun cancel(cancelled: SosAlert, at: Long): Boolean {
        val row = rows.value[cancelled.alertId] ?: return false
        if (row.cancelledAt != null) return false
        rows.update { it + (cancelled.alertId to row.copy(alert = cancelled, cancelledAt = at)) }
        return true
    }

    override suspend fun countFromSince(sender: String, since: Long) =
        rows.value.values.count { !it.outgoing && it.sender == sender && it.receivedAt > since }

    override suspend fun pendingFor(peer: String) = recipients.value
        .filter { (k, v) -> k.second == peer && v in setOf(DeliveryState.QUEUED, DeliveryState.SENT_TO_PEER, DeliveryState.RELAYED) }
        .mapNotNull { rows.value[it.key.first]?.alert }

    override suspend fun recipients(id: String) = recipients.value.keys.filter { it.first == id }.map { it.second }

    override suspend fun setRecipientState(id: String, peer: String, state: DeliveryState) = recipients.update { r ->
        val cur = r[id to peer] ?: return@update r
        if (cur == DeliveryState.DELIVERED) return@update r
        if (state == DeliveryState.RELAYED && cur != DeliveryState.QUEUED) return@update r
        r + ((id to peer) to state)
    }

    override suspend fun isRecipient(id: String, peer: String) = (id to peer) in recipients.value
    override suspend fun clearResolvedIncoming() = rows.update { m -> m.filterValues { it.outgoing || it.cancelledAt == null } }
}
