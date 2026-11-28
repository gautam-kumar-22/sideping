package app.sideping.core.sos

import androidx.room.withTransaction
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.database.entity.SosAlertEntity
import app.sideping.core.database.entity.SosRecipientEntity
import app.sideping.core.protocol.proto.SosAlert
import app.sideping.core.security.RecordCipher
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

data class SosLocation(val latitude: Double, val longitude: Double, val accuracyMeters: Float)

data class SosAlertView(
    val id: String,
    val senderId: String,
    val outgoing: Boolean,
    val note: String,
    val location: SosLocation?,
    val sentAt: Long,
    val receivedAt: Long,
    val cancelled: Boolean,
    val delivered: Int = 0,
    val recipients: Int = 0,
)

/** Stored alert: its latest protobuf state and who sent it. */
class StoredSos(val alert: SosAlert, val senderId: String, val outgoing: Boolean)

interface SosStore {
    fun observeAlerts(): Flow<List<SosAlertView>>
    suspend fun get(id: String): StoredSos?
    suspend fun activeOutgoing(): SosAlert?
    suspend fun insertOutgoing(alert: SosAlert, me: String, recipients: Collection<String>, at: Long)

    /** Returns false for a duplicate. */
    suspend fun insertIncoming(alert: SosAlert, sender: String, at: Long): Boolean

    /** Replaces the stored state with [cancelled]; false if it was already cancelled. */
    suspend fun cancel(cancelled: SosAlert, at: Long): Boolean
    suspend fun countFromSince(sender: String, since: Long): Int
    suspend fun pendingFor(peer: String): List<SosAlert>
    suspend fun recipients(id: String): List<String>
    suspend fun setRecipientState(id: String, peer: String, state: DeliveryState)
    suspend fun isRecipient(id: String, peer: String): Boolean
    suspend fun clearResolvedIncoming()
}

/** Note and location are kept only inside the sealed protobuf payload (encrypted at rest). */
class RoomSosStore @Inject constructor(
    private val db: SidePingDatabase,
    private val cipher: RecordCipher,
) : SosStore {
    private val dao = db.sosDao()

    override fun observeAlerts(): Flow<List<SosAlertView>> = combine(dao.observeAll(), dao.observeCounts()) { alerts, counts ->
        val byId = counts.associateBy { it.alertId }
        alerts.map { e ->
            val a = open(e)
            SosAlertView(
                id = e.alertId,
                senderId = e.senderId,
                outgoing = e.outgoing,
                note = a.note,
                location = if (a.hasLocation) SosLocation(a.latitude, a.longitude, a.accuracyM) else null,
                sentAt = a.sentAt,
                receivedAt = e.receivedAt,
                cancelled = e.cancelledAt != null,
                delivered = byId[e.alertId]?.delivered ?: 0,
                recipients = byId[e.alertId]?.total ?: 0,
            )
        }
    }

    override suspend fun get(id: String): StoredSos? = dao.get(id)?.let { StoredSos(open(it), it.senderId, it.outgoing) }

    override suspend fun activeOutgoing(): SosAlert? = dao.activeOutgoing()?.let(::open)

    override suspend fun insertOutgoing(alert: SosAlert, me: String, recipients: Collection<String>, at: Long) {
        db.withTransaction {
            dao.insert(SosAlertEntity(alert.alertId, me, outgoing = true, payload = seal(alert), receivedAt = at, cancelledAt = null))
            dao.insertRecipients(recipients.map { SosRecipientEntity(alert.alertId, it, DeliveryState.QUEUED) })
        }
    }

    override suspend fun insertIncoming(alert: SosAlert, sender: String, at: Long): Boolean =
        dao.insert(SosAlertEntity(alert.alertId, sender, outgoing = false, payload = seal(alert), receivedAt = at, cancelledAt = if (alert.cancelled) at else null)) != -1L

    override suspend fun cancel(cancelled: SosAlert, at: Long): Boolean {
        val before = dao.get(cancelled.alertId) ?: return false
        if (before.cancelledAt != null) return false
        dao.cancel(cancelled.alertId, seal(cancelled), at)
        return true
    }

    override suspend fun countFromSince(sender: String, since: Long) = dao.countFromSince(sender, since)
    override suspend fun pendingFor(peer: String) = dao.pendingFor(peer).map(::open)
    override suspend fun recipients(id: String) = dao.recipients(id)
    override suspend fun setRecipientState(id: String, peer: String, state: DeliveryState) = dao.setRecipientState(id, peer, state.name)
    override suspend fun isRecipient(id: String, peer: String) = dao.isRecipient(id, peer) > 0
    override suspend fun clearResolvedIncoming() = dao.clearResolvedIncoming()

    private fun seal(alert: SosAlert) = cipher.seal(alert.toByteArray(), aad(alert.alertId))
    private fun open(e: SosAlertEntity) = SosAlert.parseFrom(cipher.open(e.payload, aad(e.alertId)))
    private fun aad(id: String) = "sos_alerts|$id".toByteArray()
}
