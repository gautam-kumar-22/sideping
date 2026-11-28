package app.sideping.core.presence

import android.util.Log
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.messaging.MessageStore
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.PresenceKey
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Gives this phone's presence secret to every authenticated, directly connected contact
 * (never via relays), and stores theirs. Blocking someone forgets their secret and replaces
 * ours, so they can no longer recognise this phone nearby; other contacts get the new
 * secret the next time they connect.
 */
@Singleton
class PresenceSync @Inject constructor(
    private val channel: SecureChannel,
    private val registry: PresenceRegistry,
    private val policy: PeerPolicy,
    private val messages: MessageStore,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    private var connected: Set<String> = emptySet()
    private var blocked: Set<String>? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            channel.connectedPeers.collect { now ->
                val added = lock.withLock { (now - connected).also { connected = now } }
                if (added.isNotEmpty()) {
                    val payload = ownPayload()
                    added.filter { policy.allows(it) }.forEach { channel.send(it, payload) }
                }
            }
        }
        scope.launch { channel.inbound.collect { onInboundSafely(it) } }
        scope.launch { messages.observeBlocked().collect { onBlockedChanged(it) } }
    }

    private suspend fun onBlockedChanged(now: Set<String>) {
        val previous = blocked
        blocked = now
        val newlyBlocked = if (previous == null) emptySet() else now - previous
        if (newlyBlocked.isEmpty()) return
        newlyBlocked.forEach { registry.forget(it) }
        registry.rotateOwnSecret()
        val payload = ownPayload()
        lock.withLock { connected }.filter { it !in now }.forEach { channel.send(it, payload) }
    }

    private suspend fun ownPayload(): ByteArray =
        AppMessage.newBuilder()
            .setPresence(PresenceKey.newBuilder().setSecret(ByteString.copyFrom(registry.ownSecret())))
            .build()
            .toByteArray()

    private suspend fun onInboundSafely(inbound: InboundMessage) {
        try {
            val message = try {
                AppMessage.parseFrom(inbound.plaintext)
            } catch (_: InvalidProtocolBufferException) {
                return
            }
            if (!message.hasPresence() || !policy.allows(inbound.fingerprint)) return
            registry.setContactSecret(inbound.fingerprint, message.presence.secret.toByteArray())
        } catch (e: Exception) {
            Log.w(TAG, "Presence key dropped: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "PresenceSync"
    }
}
