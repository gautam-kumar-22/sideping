package app.sideping.core.messaging

import android.util.Log
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.Clock
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.media.ImageCodec
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.Receipt
import app.sideping.core.protocol.proto.TextMessage
import app.sideping.core.relay.RelayRouter
import app.sideping.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Direct messaging on top of [SecureChannel] (docs/PROTOCOL.md §8).
 *
 * Delivery is at-least-once with deduplication by message id. A message for a peer that
 * isn't connected is also handed to [RelayRouter]; unconfirmed outgoing messages are resent
 * directly whenever the peer reconnects, until an authenticated receipt arrives or
 * [RETRY_WINDOW_MS] passes. "Delivered" is set only from a receipt sent by the recipient
 * inside its libsignal session — never because the radio accepted the bytes.
 */
/** A newly stored incoming text (for notifications). */
class IncomingNotice(val peer: String, val id: String, val body: String)

@Singleton
class MessagingEngine @Inject constructor(
    private val channel: SecureChannel,
    private val relay: RelayRouter,
    private val store: MessageStore,
    private val codec: ImageCodec,
    private val identity: IdentityRepository,
    private val settings: SettingsRepository,
    private val clock: Clock,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    sealed interface SendResult {
        /** Stored; sent now if the peer is connected, otherwise queued. */
        data class Accepted(val id: String) : SendResult
        data object Empty : SendResult
        data object TooLong : SendResult
        data object Blocked : SendResult
        /** Not an image SidePing can send. */
        data object Invalid : SendResult
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val sendLock = Mutex()
    private val assembler = AttachmentAssembler { clock.nowMillis() }
    private val assemblerLock = Mutex()
    private val _newIncoming = MutableSharedFlow<IncomingNotice>(extraBufferCapacity = 32)

    /** New (non-duplicate) incoming texts. */
    val newIncoming: SharedFlow<IncomingNotice> = _newIncoming.asSharedFlow()
    private var started = false

    /** Starts listening. Call once from Application.onCreate so no inbound message is missed. */
    fun start() {
        if (started) return
        started = true
        scope.launch { channel.inbound.collect { handleSafely(it) } }
        scope.launch { relay.delivered.collect { handleSafely(it) } }
        // Group ("g|…") and SOS ("s|…") copies use tagged ids handled by their own components.
        scope.launch { relay.relayedMessageIds.collect { if ('|' !in it) store.markRelayed(it) } }
        scope.launch {
            var previous = emptySet<String>()
            channel.connectedPeers.collect { now ->
                (now - previous).forEach { peer -> scope.launch { flush(peer) } }
                (previous - now).forEach { peer -> assemblerLock.withLock { assembler.dropPeer(peer) } }
                previous = now
            }
        }
        scope.launch {
            store.expireUnconfirmed(me(), clock.nowMillis() - RETRY_WINDOW_MS)
        }
    }

    suspend fun send(peer: String, text: String): SendResult {
        if (text.isBlank()) return SendResult.Empty
        if (text.length > MAX_TEXT_CHARS) return SendResult.TooLong
        if (store.isBlocked(peer)) return SendResult.Blocked
        val me = me()
        val id = UUID.randomUUID().toString()
        val now = clock.nowMillis()
        store.insertOutgoing(id, peer, me, text, now)
        sendLock.withLock {
            // Not directly connected: hand an end-to-end encrypted copy to the relay queue.
            if (!transmit(peer, id, text, now)) relay.originate(peer, textPayload(id, text, now), id)
        }
        return SendResult.Accepted(id)
    }

    /**
     * Sends a photo picked by the user. It is sanitised (resized, re-encoded, metadata
     * stripped) first. Photos go only directly to a connected peer, never via relays; if the
     * peer isn't connected the photo waits for the next direct connection.
     */
    suspend fun sendImage(peer: String, picked: ByteArray): SendResult {
        if (store.isBlocked(peer)) return SendResult.Blocked
        val jpeg = codec.photoFromPick(picked) ?: return SendResult.Invalid
        val me = me()
        val id = UUID.randomUUID().toString()
        val now = clock.nowMillis()
        store.insertOutgoingImage(id, peer, me, jpeg, now)
        sendLock.withLock { transmitImage(peer, id, jpeg, now) }
        return SendResult.Accepted(id)
    }

    /** Marks the conversation read and, if enabled, tells the sender. */
    suspend fun markRead(peer: String) {
        val ids = store.markIncomingRead(peer, me())
        if (ids.isNotEmpty() && settings.settings.first().readReceipts) {
            ids.chunked(MAX_RECEIPT_IDS).forEach { sendReceipt(peer, it, Receipt.Kind.READ) }
        }
    }

    suspend fun setBlocked(peer: String, blocked: Boolean) = store.setBlocked(peer, blocked, clock.nowMillis())

    /** Resends everything still unconfirmed for [peer], oldest first. */
    private suspend fun flush(peer: String) = sendLock.withLock {
        val me = me()
        val cutoff = clock.nowMillis() - RETRY_WINDOW_MS
        store.expireUnconfirmed(me, cutoff)
        if (store.isBlocked(peer)) return@withLock
        for (message in store.pendingOutgoing(peer, me)) {
            val sent = when (message.kind) {
                MessageKind.TEXT -> transmit(peer, message.id, message.body, message.createdAt)
                MessageKind.IMAGE -> store.attachment(message.id)?.let { transmitImage(peer, message.id, it, message.createdAt) } ?: true
            }
            if (!sent) break
        }
    }

    private suspend fun transmit(peer: String, id: String, body: String, sentAt: Long): Boolean {
        val sent = channel.send(peer, textPayload(id, body, sentAt))
        if (sent) store.markSent(id)
        return sent
    }

    private suspend fun transmitImage(peer: String, id: String, jpeg: ByteArray, sentAt: Long): Boolean {
        for (chunk in AttachmentAssembler.split(id, jpeg, sentAt)) {
            if (!channel.send(peer, AppMessage.newBuilder().setAttachmentChunk(chunk).build().toByteArray())) return false
            // Pace pieces so a photo doesn't trip the receiver's per-peer frame limit.
            delay(CHUNK_PACING_MS)
        }
        store.markSent(id)
        return true
    }

    private fun textPayload(id: String, body: String, sentAt: Long): ByteArray = AppMessage.newBuilder()
        .setText(TextMessage.newBuilder().setMessageId(id).setSentAt(sentAt).setBody(body))
        .build()
        .toByteArray()

    private suspend fun handleSafely(inbound: InboundMessage) {
        try {
            handle(inbound)
        } catch (e: Exception) {
            // Never let one bad message stop the collector.
            Log.w(TAG, "Inbound message dropped: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun handle(inbound: InboundMessage) {
        val peer = inbound.fingerprint
        val message = try {
            AppMessage.parseFrom(inbound.plaintext)
        } catch (_: InvalidProtocolBufferException) {
            return
        }
        if (store.isBlocked(peer)) return
        val me = me()
        when (message.bodyCase) {
            AppMessage.BodyCase.TEXT -> {
                val text = message.text
                if (!isValidId(text.messageId) || text.body.isBlank() || text.body.length > MAX_TEXT_CHARS) return
                if (store.insertIncoming(text.messageId, peer, me, text.body, clock.nowMillis())) {
                    _newIncoming.tryEmit(IncomingNotice(peer, text.messageId, text.body))
                }
                // Acknowledge duplicates too: our earlier receipt may have been lost.
                sendReceipt(peer, listOf(text.messageId), Receipt.Kind.DELIVERED)
            }
            AppMessage.BodyCase.ATTACHMENT_CHUNK -> {
                val chunk = message.attachmentChunk
                if (!isValidId(chunk.messageId)) return
                val result = assemblerLock.withLock { assembler.add(peer, chunk) }
                if (result !is AttachmentAssembler.Result.Complete) return
                val jpeg = codec.photoFromPeer(result.data) ?: return
                if (store.insertIncomingImage(result.messageId, peer, me, jpeg, clock.nowMillis())) {
                    _newIncoming.tryEmit(IncomingNotice(peer, result.messageId, PHOTO_PREVIEW))
                }
                sendReceipt(peer, listOf(result.messageId), Receipt.Kind.DELIVERED)
            }
            AppMessage.BodyCase.RECEIPT -> {
                val receipt = message.receipt
                val read = when (receipt.kind) {
                    Receipt.Kind.DELIVERED -> false
                    Receipt.Kind.READ -> true
                    else -> return
                }
                receipt.messageIdsList.take(MAX_RECEIPT_IDS).filter(::isValidId).forEach {
                    store.applyReceipt(it, from = peer, me = me, read = read, at = clock.nowMillis())
                }
            }
            else -> Unit
        }
    }

    private suspend fun sendReceipt(peer: String, ids: List<String>, kind: Receipt.Kind) {
        val payload = AppMessage.newBuilder()
            .setReceipt(Receipt.newBuilder().setKind(kind).addAllMessageIds(ids))
            .build()
            .toByteArray()
        // Directly if connected, otherwise via relays.
        if (!channel.send(peer, payload)) relay.originate(peer, payload, null)
    }

    private suspend fun me(): String = identity.observeLocalIdentity().filterNotNull().map { it.fingerprint }.first()

    private fun isValidId(id: String): Boolean =
        id.length == 36 && runCatching { UUID.fromString(id) }.isSuccess

    companion object {
        const val MAX_TEXT_CHARS = 4_000
        const val MAX_RECEIPT_IDS = 100
        const val RETRY_WINDOW_MS = 7L * 24 * 60 * 60 * 1000
        const val CHUNK_PACING_MS = 40L
        const val PHOTO_PREVIEW = "📷 Photo"
        private const val TAG = "Messaging"
    }
}
