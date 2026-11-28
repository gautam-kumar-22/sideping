package app.sideping.testing

import app.sideping.core.transport.PeerTransport
import app.sideping.core.transport.TransportEvent
import app.sideping.core.transport.TransportException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/** In-process "radio" connecting [FakeTransport]s, mimicking Nearby's two-sided accept flow. */
class FakeRadio {
    internal val nodes = LinkedHashMap<String, FakeTransport>()
    private val accepted = HashMap<Pair<String, String>, MutableSet<String>>()
    private val connected = HashSet<Pair<String, String>>()

    fun node(id: String) = FakeTransport(id, this).also { nodes[id] = it }

    private fun key(a: String, b: String) = if (a < b) a to b else b to a

    internal fun announce() {
        for (scanner in nodes.values.filter { it.discovering }) {
            for (adv in nodes.values.filter { it.advertisingInfo != null && it.id != scanner.id }) {
                if (scanner.seen.add(adv.id)) scanner.deliver(TransportEvent.PeerFound(adv.id, adv.advertisingInfo!!))
            }
        }
    }

    internal fun request(from: FakeTransport, to: String, info: ByteArray) {
        val target = nodes[to] ?: throw TransportException("unknown endpoint")
        if (!target.reachable) throw TransportException("STATUS_ENDPOINT_UNKNOWN")
        accepted[key(from.id, to)] = HashSet()
        from.deliver(TransportEvent.ConnectionRequested(to, target.advertisingInfo ?: info, incoming = false))
        target.deliver(TransportEvent.ConnectionRequested(from.id, info, incoming = true))
    }

    internal fun accept(by: String, peer: String) {
        val set = accepted[key(by, peer)] ?: throw TransportException("no pending connection")
        set += by
        if (set.size == 2) {
            connected += key(by, peer)
            nodes[by]!!.deliver(TransportEvent.Connected(peer))
            nodes[peer]!!.deliver(TransportEvent.Connected(by))
        }
    }

    internal fun reject(by: String, peer: String) {
        accepted.remove(key(by, peer)) ?: return
        nodes[by]!!.deliver(TransportEvent.ConnectionFailed(peer, "STATUS_CONNECTION_REJECTED"))
        nodes[peer]!!.deliver(TransportEvent.ConnectionFailed(by, "STATUS_CONNECTION_REJECTED"))
    }

    internal fun send(from: String, to: String, bytes: ByteArray) {
        if (key(from, to) !in connected) throw TransportException("not connected")
        nodes[to]!!.deliver(TransportEvent.PayloadReceived(from, bytes.copyOf()))
    }

    internal fun disconnect(a: String, b: String) {
        if (connected.remove(key(a, b))) {
            nodes[a]!!.deliver(TransportEvent.Disconnected(b))
            nodes[b]!!.deliver(TransportEvent.Disconnected(a))
        }
    }
}

class FakeTransport(val id: String, private val radio: FakeRadio) : PeerTransport {
    private val events = Channel<TransportEvent>(Channel.UNLIMITED)
    var discovering = false
        internal set
    var discoveryStarts = 0
        private set
    internal var advertisingInfo: ByteArray? = null
    internal val seen = HashSet<String>()
    var reachable = true
    /** Optional hook to drop or rewrite outgoing payloads (attack simulation). */
    var outgoingFilter: (ByteArray) -> ByteArray? = { it }
    val sent = mutableListOf<ByteArray>()

    internal fun deliver(event: TransportEvent) {
        events.trySend(event)
    }

    /** Inject a raw event as if it came from the radio. */
    fun inject(event: TransportEvent) = deliver(event)

    override val maxPayloadBytes = 32 * 1024
    override suspend fun startAdvertising(endpointInfo: ByteArray) { advertisingInfo = endpointInfo; radio.announce() }
    override suspend fun stopAdvertising() { advertisingInfo = null }
    override suspend fun startDiscovery() { discovering = true; discoveryStarts++; seen.clear(); radio.announce() }
    override suspend fun stopDiscovery() { discovering = false }
    override suspend fun requestConnection(peerId: String, localEndpointInfo: ByteArray) = radio.request(this, peerId, localEndpointInfo)
    override suspend fun acceptConnection(peerId: String) = radio.accept(id, peerId)
    override suspend fun rejectConnection(peerId: String) = radio.reject(id, peerId)
    override suspend fun disconnect(peerId: String) = radio.disconnect(id, peerId)
    override suspend fun send(peerId: String, payload: ByteArray) {
        sent += payload
        outgoingFilter(payload)?.let { radio.send(id, peerId, it) }
    }
    override fun observeEvents(): Flow<TransportEvent> = events.receiveAsFlow()
}
