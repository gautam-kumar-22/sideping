package app.sideping.core.transport

import kotlinx.coroutines.flow.Flow

/**
 * Radio-agnostic transport. The first implementation is Nearby Connections
 * ([NearbyConnectionsTransport]); others can be added behind this interface.
 *
 * A transport only moves bytes. It never decides whether a peer or payload is trusted;
 * everything it delivers is untrusted input for the protocol/security layers.
 * [peerId] is a transport endpoint id, not a user identity.
 * Methods throw [TransportException] on failure.
 */
interface PeerTransport {
    /** Largest payload [send] accepts. */
    val maxPayloadBytes: Int

    /** How long to wait after a last message before disconnecting, so it gets out. */
    val disconnectFlushMs: Long get() = 0L

    suspend fun startAdvertising(endpointInfo: ByteArray)
    suspend fun stopAdvertising()
    suspend fun startDiscovery()
    suspend fun stopDiscovery()
    suspend fun requestConnection(peerId: String, localEndpointInfo: ByteArray)
    suspend fun acceptConnection(peerId: String)
    suspend fun rejectConnection(peerId: String)
    suspend fun disconnect(peerId: String)
    suspend fun send(peerId: String, payload: ByteArray)

    /** Hot stream of events; intended for a single collector. */
    fun observeEvents(): Flow<TransportEvent>
}

class TransportException(message: String, cause: Throwable? = null) : Exception(message, cause)

sealed interface TransportEvent {
    class PeerFound(val peerId: String, val endpointInfo: ByteArray) : TransportEvent
    data class PeerLost(val peerId: String) : TransportEvent
    /** Both sides get this; the local user (or app, for outgoing) must accept or reject. */
    class ConnectionRequested(val peerId: String, val endpointInfo: ByteArray, val incoming: Boolean) : TransportEvent
    data class Connected(val peerId: String) : TransportEvent
    data class Disconnected(val peerId: String) : TransportEvent
    data class ConnectionFailed(val peerId: String, val reason: String) : TransportEvent
    /** Raw bytes from a peer. Must be size-checked and authenticated before use. */
    class PayloadReceived(val peerId: String, val payload: ByteArray) : TransportEvent
}

/** Explicit connection lifecycle (spec §5.2). Discovered ≠ connected ≠ authenticated. */
enum class ConnectionState {
    FOUND,
    AWAITING_ACCEPTANCE,
    CONNECTING,
    AUTHENTICATING,
    /** Transport connected and peer identity proven by the handshake. */
    CONNECTED,
    DISCONNECTED,
    FAILED,
}
