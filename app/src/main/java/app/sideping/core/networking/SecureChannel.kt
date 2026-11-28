package app.sideping.core.networking

import kotlinx.coroutines.flow.Flow

/** Decrypted application bytes from an authenticated peer, identified by key fingerprint. */
class InboundMessage(val fingerprint: String, val plaintext: ByteArray)

/**
 * End-to-end encrypted, authenticated byte channel to directly connected peers.
 * Implemented by [PeerConnectionManager]; the messaging layer depends only on this.
 */
interface SecureChannel {
    /** Fingerprints of peers that are connected and authenticated right now. */
    val connectedPeers: Flow<Set<String>>

    /** Plaintext received from authenticated peers. Hot; collect from app start. */
    val inbound: Flow<InboundMessage>

    /**
     * Encrypts [plaintext] in the peer's libsignal session and hands it to the transport.
     * Returns false if the peer isn't connected or the send failed. True means "given to the
     * radio", not "delivered".
     */
    suspend fun send(fingerprint: String, plaintext: ByteArray): Boolean
}
