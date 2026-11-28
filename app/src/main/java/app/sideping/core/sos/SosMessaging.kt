package app.sideping.core.sos

import android.util.Log
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.Clock
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.Receipt
import app.sideping.core.protocol.proto.SosAlert
import app.sideping.core.relay.RelayRouter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** A new SOS alert, or a cancellation of one, from a contact. */
class SosNotice(val alertId: String, val senderName: String, val note: String, val hasLocation: Boolean, val cancelled: Boolean)

/**
 * SOS alerts among SidePing contacts (spec §3.3, §11 Emergency). Not an emergency-services
 * integration. Each alert is end-to-end encrypted separately to every chosen contact in the
 * existing 1:1 sessions and sent directly or through relays, with per-contact receipts and
 * retry on reconnect, like messages. Receivers accept alerts only from contacts, at most
 * [MAX_PER_SENDER_PER_HOUR] new alerts per sender per hour.
 */
@Singleton
class SosMessaging @Inject constructor(
    private val channel: SecureChannel,
    private val relay: RelayRouter,
    private val store: SosStore,
    private val contacts: ContactRepository,
    private val identity: IdentityRepository,
    private val policy: PeerPolicy,
    private val clock: Clock,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    sealed interface Result {
        data class Sent(val id: String) : Result
        data object NoRecipients : Result
        data object NoteTooLong : Result
        data object AlreadyActive : Result
        data object NothingToCancel : Result
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    private var started = false
    private val _notices = MutableSharedFlow<SosNotice>(extraBufferCapacity = 16)
    val notices: SharedFlow<SosNotice> = _notices.asSharedFlow()

    fun start() {
        if (started) return
        started = true
        scope.launch { channel.inbound.collect { handleSafely(it) } }
        scope.launch { relay.delivered.collect { handleSafely(it) } }
        scope.launch {
            relay.relayedMessageIds.collect { tag ->
                parseRelayTag(tag)?.let { (id, peer) -> store.setRecipientState(id, peer, DeliveryState.RELAYED) }
            }
        }
        scope.launch {
            var previous = emptySet<String>()
            channel.connectedPeers.collect { now ->
                (now - previous).forEach { peer -> scope.launch { flush(peer) } }
                previous = now
            }
        }
    }

    /**
     * Sends an SOS to [recipients] (contact fingerprints). Call only after the user confirmed.
     * [location] is included only if the user explicitly chose to share it.
     */
    suspend fun send(note: String, location: SosLocation?, recipients: Collection<String>): Result {
        val text = note.trim()
        if (text.length > MAX_NOTE_CHARS) return Result.NoteTooLong
        val known = contacts.observeContacts().first().map { it.fingerprint }.toSet()
        val targets = recipients.filter { it in known }.toSet()
        if (targets.isEmpty()) return Result.NoRecipients
        if (store.activeOutgoing() != null) return Result.AlreadyActive
        val now = clock.nowMillis()
        val alert = SosAlert.newBuilder()
            .setAlertId(UUID.randomUUID().toString())
            .setSentAt(now)
            .setNote(text)
            .apply {
                if (location != null) {
                    setHasLocation(true).setLatitude(location.latitude).setLongitude(location.longitude).setAccuracyM(location.accuracyMeters)
                }
            }
            .build()
        store.insertOutgoing(alert, me(), targets, now)
        val payload = wrap(alert)
        lock.withLock {
            targets.forEach { peer ->
                if (channel.send(peer, payload)) {
                    store.setRecipientState(alert.alertId, peer, DeliveryState.SENT_TO_PEER)
                } else {
                    relay.originate(peer, payload, relayTag(alert.alertId, peer))
                }
            }
        }
        return Result.Sent(alert.alertId)
    }

    /** "I'm safe": cancels the active alert for everyone it was sent to. */
    suspend fun cancel(): Result {
        val active = store.activeOutgoing() ?: return Result.NothingToCancel
        val cancelled = active.toBuilder().setCancelled(true).build()
        store.cancel(cancelled, clock.nowMillis())
        val payload = wrap(cancelled)
        lock.withLock {
            // Recipients that haven't confirmed yet get the cancelled state from flush().
            store.recipients(active.alertId).forEach { peer ->
                if (!channel.send(peer, payload)) relay.originate(peer, payload, null)
            }
        }
        return Result.Sent(active.alertId)
    }

    private suspend fun flush(peer: String) = lock.withLock {
        for (alert in store.pendingFor(peer)) {
            if (!channel.send(peer, wrap(alert))) break
            store.setRecipientState(alert.alertId, peer, DeliveryState.SENT_TO_PEER)
        }
    }

    private suspend fun handleSafely(inbound: InboundMessage) {
        try {
            handle(inbound)
        } catch (e: Exception) {
            Log.w(TAG, "SOS frame dropped: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun handle(inbound: InboundMessage) {
        val message = try {
            AppMessage.parseFrom(inbound.plaintext)
        } catch (_: InvalidProtocolBufferException) {
            return
        }
        val sender = inbound.fingerprint
        if (message.hasReceipt()) {
            message.receipt.messageIdsList.take(100).forEach { id ->
                if (store.isRecipient(id, sender)) store.setRecipientState(id, sender, DeliveryState.DELIVERED)
            }
            return
        }
        if (!message.hasSos() || !policy.allows(sender)) return
        val contact = contacts.get(sender) ?: return
        val alert = message.sos
        if (!isValid(alert)) return

        val now = clock.nowMillis()
        val existing = store.get(alert.alertId)
        if (existing != null) {
            if (existing.senderId != sender || existing.outgoing) return
            if (alert.cancelled && store.cancel(alert, now)) {
                _notices.tryEmit(SosNotice(alert.alertId, contact.username, alert.note, alert.hasLocation, cancelled = true))
            }
        } else {
            if (store.countFromSince(sender, now - HOUR_MS) >= MAX_PER_SENDER_PER_HOUR) return
            store.insertIncoming(alert, sender, now)
            _notices.tryEmit(SosNotice(alert.alertId, contact.username, alert.note, alert.hasLocation, alert.cancelled))
        }
        val receipt = AppMessage.newBuilder()
            .setReceipt(Receipt.newBuilder().setKind(Receipt.Kind.DELIVERED).addMessageIds(alert.alertId))
            .build()
            .toByteArray()
        if (!channel.send(sender, receipt)) relay.originate(sender, receipt, null)
    }

    private fun isValid(a: SosAlert): Boolean {
        if (a.alertId.length != 36 || runCatching { UUID.fromString(a.alertId) }.isFailure) return false
        if (a.note.length > MAX_NOTE_CHARS) return false
        if (a.hasLocation) {
            if (!a.latitude.isFinite() || a.latitude !in -90.0..90.0) return false
            if (!a.longitude.isFinite() || a.longitude !in -180.0..180.0) return false
            if (!a.accuracyM.isFinite() || a.accuracyM < 0f || a.accuracyM > 100_000f) return false
        }
        return true
    }

    private fun wrap(alert: SosAlert) = AppMessage.newBuilder().setSos(alert).build().toByteArray()

    private suspend fun me() = identity.observeLocalIdentity().filterNotNull().first().fingerprint

    companion object {
        const val MAX_NOTE_CHARS = 200
        const val MAX_PER_SENDER_PER_HOUR = 5
        private const val HOUR_MS = 60 * 60_000L
        private const val TAG = "Sos"

        fun relayTag(id: String, peer: String) = "s|$id|$peer"
        fun parseRelayTag(tag: String): Pair<String, String>? =
            tag.split('|').takeIf { it.size == 3 && it[0] == "s" }?.let { it[1] to it[2] }
    }
}
