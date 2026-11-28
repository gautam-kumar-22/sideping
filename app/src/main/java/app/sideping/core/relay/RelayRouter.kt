package app.sideping.core.relay

import android.util.Log
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException
import app.sideping.core.common.Clock
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.database.entity.RelayPacketEntity
import app.sideping.core.networking.EndToEndCrypto
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.RoutingId
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.PeerInfo
import app.sideping.core.protocol.proto.RelayPacket
import app.sideping.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Store-and-forward (docs/PROTOCOL.md §8). Carries end-to-end encrypted packets between
 * directly connected peers: hands them to the destination when it is connected, or gives a
 * bounded number of copies to relay-enabled neighbours. Relays never see plaintext.
 *
 * All queue changes and forwarding decisions happen under [lock].
 */
@Singleton
class RelayRouter @Inject constructor(
    private val channel: SecureChannel,
    private val crypto: EndToEndCrypto,
    private val store: RelayStore,
    private val contacts: ContactRepository,
    private val settings: SettingsRepository,
    private val clock: Clock,
    @Named(IO_DISPATCHER) dispatcher: CoroutineDispatcher,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Mutex()
    private val random = SecureRandom()
    private var connected: Set<String> = emptySet()
    private val neighbourRelays = HashMap<String, Boolean>()
    private var started = false
    private val powerPaused = MutableStateFlow(false)

    private val _neighbours = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** Connected neighbours and whether each currently relays (from its PeerInfo). */
    val neighbours: StateFlow<Map<String, Boolean>> = _neighbours.asStateFlow()

    /** This phone's own packets still waiting to reach a relay or the recipient. */
    val ownWaiting: Flow<Int> = store.observeOwnCount()

    private val _delivered = MutableSharedFlow<InboundMessage>(extraBufferCapacity = 64)

    /** Decrypted messages that reached this phone through relays. */
    val delivered: SharedFlow<InboundMessage> = _delivered.asSharedFlow()

    private val _relayed = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** Local message ids whose packet a relay has taken. */
    val relayedMessageIds: SharedFlow<String> = _relayed.asSharedFlow()

    /** What this phone is carrying for other people. */
    val usage: Flow<RelayUsageStats> = store.observeForeignUsage()

    fun start() {
        if (started) return
        started = true
        scope.launch { channel.inbound.collect { onInboundSafely(it) } }
        scope.launch { channel.connectedPeers.collect { onConnectedChanged(it) } }
        scope.launch {
            settings.settings.map { it.relayEnabled }.distinctUntilChanged().collect { enabled ->
                if (!enabled) lock.withLock { store.deleteForeign() }
            }
        }
        scope.launch {
            combine(settings.settings, powerPaused) { s, paused -> s.relayEnabled && !s.relayPaused && !paused }
                .distinctUntilChanged()
                .collect { active -> announce(active) }
        }
        scope.launch { lock.withLock { store.deleteExpired(clock.nowMillis()) } }
    }

    /**
     * Queues [appMessage] for [peer] via relays. Returns false if there is no session with
     * the peer (never met) or the message is too large.
     */
    suspend fun originate(peer: String, appMessage: ByteArray, messageId: String?): Boolean {
        val ciphertext = crypto.encryptFor(peer, appMessage) ?: return false
        if (ciphertext.size > MAX_CIPHERTEXT_BYTES) return false
        val now = clock.nowMillis()
        val packet = RelayPacketEntity(
            packetId = randomId(),
            destination = RoutingId.of(peer),
            ciphertext = ciphertext,
            hopCount = 0,
            hopLimit = DEFAULT_HOP_LIMIT,
            expiresAt = now + DEFAULT_TTL_MS,
            storedAt = now,
            receivedFrom = null,
            originMessageId = messageId,
        )
        lock.withLock {
            store.insert(packet)
            store.markSeen(packet.packetId, packet.expiresAt)
        }
        pump()
        return true
    }

    /** Pause relaying for others (e.g. low battery). Carried packets are kept. */
    fun setPowerPaused(paused: Boolean) {
        powerPaused.value = paused
    }

    /** Relaying for others is on and not paused by the user or the battery. */
    private suspend fun relayingActive(): Boolean {
        val s = settings.settings.first()
        return s.relayEnabled && !s.relayPaused && !powerPaused.value
    }

    private suspend fun onConnectedChanged(now: Set<String>) {
        val added = lock.withLock {
            val added = now - connected
            (connected - now).forEach { neighbourRelays.remove(it) }
            connected = now
            _neighbours.value = neighbourRelays.filterKeys { it in now }.toMap() + (added - neighbourRelays.keys).associateWith { false }
            added
        }
        val active = relayingActive()
        added.forEach { sendPeerInfo(it, active) }
        pump()
    }

    private suspend fun announce(active: Boolean) {
        val peers = lock.withLock { connected }
        peers.forEach { sendPeerInfo(it, active) }
        if (active) pump()
    }

    private suspend fun onInboundSafely(inbound: InboundMessage) {
        try {
            onInbound(inbound)
        } catch (e: Exception) {
            Log.w(TAG, "Relay frame dropped: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun onInbound(inbound: InboundMessage) {
        val message = try {
            AppMessage.parseFrom(inbound.plaintext)
        } catch (_: InvalidProtocolBufferException) {
            return
        }
        when (message.bodyCase) {
            AppMessage.BodyCase.PEER_INFO -> {
                lock.withLock {
                    if (inbound.fingerprint in connected) {
                        neighbourRelays[inbound.fingerprint] = message.peerInfo.relayEnabled
                        _neighbours.value = _neighbours.value + (inbound.fingerprint to message.peerInfo.relayEnabled)
                    }
                }
                pump()
            }
            AppMessage.BodyCase.RELAY -> onPacket(inbound.fingerprint, message.relay)
            else -> Unit
        }
    }

    private suspend fun onPacket(from: String, p: RelayPacket) {
        val now = clock.nowMillis()
        if (p.packetId.size() != ID_BYTES || p.destination.size() != RoutingId.BYTES) return
        if (p.ciphertext.size() !in 1..MAX_CIPHERTEXT_BYTES) return
        if (p.hopLimit !in 1..MAX_HOP_LIMIT || p.hopCount > p.hopLimit) return
        if (p.expiresAt <= now) return
        val expiresAt = minOf(p.expiresAt, now + MAX_TTL_MS)
        val id = p.packetId.toByteArray().toHex()
        val destination = p.destination.toByteArray()

        if (destination.contentEquals(crypto.localRoutingId())) {
            if (!lock.withLock { store.markSeen(id, expiresAt) }) return
            val candidates = contacts.observeContacts().first().map { it.fingerprint }
            crypto.decryptFromAny(p.ciphertext.toByteArray(), candidates)?.let { _delivered.emit(it) }
            return
        }

        if (!relayingActive()) return
        val accepted = lock.withLock {
            when {
                !store.markSeen(id, expiresAt) -> false
                store.foreignCount() >= MAX_PACKETS -> false
                store.foreignBytes() + p.ciphertext.size() > MAX_BYTES -> false
                store.countFrom(from) >= MAX_PER_NEIGHBOUR -> false
                store.countForDestination(destination) >= MAX_PER_DESTINATION -> false
                else -> store.insert(
                    RelayPacketEntity(
                        packetId = id,
                        destination = destination,
                        ciphertext = p.ciphertext.toByteArray(),
                        hopCount = p.hopCount,
                        hopLimit = p.hopLimit,
                        expiresAt = expiresAt,
                        storedAt = now,
                        receivedFrom = from,
                        originMessageId = null,
                    ),
                )
            }
        }
        if (accepted) pump()
    }

    /** Delivers or spreads every live packet given who is connected right now. */
    private suspend fun pump() = lock.withLock {
        val now = clock.nowMillis()
        store.deleteExpired(now)
        val routes = connected.associateBy { RoutingId.of(it).toHex() }
        val relays = connected.filter { neighbourRelays[it] == true }
        val relayingForOthers = relayingActive()
        for (packet in store.live(now)) {
            val destination = routes[packet.destination.toHex()]
            if (destination != null) {
                if (channel.send(destination, wrap(packet, packet.hopCount))) store.delete(packet.packetId)
                continue
            }
            if (packet.hopCount + 1 > packet.hopLimit) continue
            // While paused, still hand packets to their destination (above) but don't spread others' packets.
            if (packet.receivedFrom != null && !relayingForOthers) continue
            val already = store.forwardedTo(packet.packetId)
            val maxCopies = if (packet.receivedFrom == null) ORIGIN_COPIES else RELAY_COPIES
            var copies = already.size
            for (relay in relays) {
                if (copies >= maxCopies) break
                if (relay in already || relay == packet.receivedFrom) continue
                if (channel.send(relay, wrap(packet, packet.hopCount + 1))) {
                    store.recordForward(packet.packetId, relay)
                    copies++
                    packet.originMessageId?.let { _relayed.emit(it) }
                }
            }
        }
    }

    private suspend fun sendPeerInfo(peer: String, relayEnabled: Boolean) {
        channel.send(peer, AppMessage.newBuilder().setPeerInfo(PeerInfo.newBuilder().setRelayEnabled(relayEnabled)).build().toByteArray())
    }

    private fun wrap(packet: RelayPacketEntity, hopCount: Int): ByteArray = AppMessage.newBuilder()
        .setRelay(
            RelayPacket.newBuilder()
                .setPacketId(ByteString.copyFrom(packet.packetId.fromHex()))
                .setDestination(ByteString.copyFrom(packet.destination))
                .setExpiresAt(packet.expiresAt)
                .setHopCount(hopCount)
                .setHopLimit(packet.hopLimit)
                .setCiphertext(ByteString.copyFrom(packet.ciphertext)),
        )
        .build()
        .toByteArray()

    private fun randomId(): String = ByteArray(ID_BYTES).also(random::nextBytes).toHex()

    companion object {
        const val ID_BYTES = 16
        const val DEFAULT_HOP_LIMIT = 3
        const val MAX_HOP_LIMIT = 5
        const val DEFAULT_TTL_MS = 48L * 60 * 60 * 1000
        const val MAX_TTL_MS = 72L * 60 * 60 * 1000
        const val MAX_CIPHERTEXT_BYTES = 20 * 1024
        const val MAX_PACKETS = 300
        const val MAX_BYTES = 3L * 1024 * 1024
        const val MAX_PER_NEIGHBOUR = 50
        const val MAX_PER_DESTINATION = 30
        const val ORIGIN_COPIES = 3
        const val RELAY_COPIES = 2
        private const val TAG = "Relay"

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
        private fun String.fromHex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
