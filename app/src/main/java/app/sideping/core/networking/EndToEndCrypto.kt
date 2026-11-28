package app.sideping.core.networking

import java.security.MessageDigest

/**
 * libsignal encryption to contacts who need not be connected, using the session from the
 * last handshake with them. Used for relayed packets (docs/PROTOCOL.md §8).
 */
interface EndToEndCrypto {
    /** This phone's routing id. */
    suspend fun localRoutingId(): ByteArray

    /** SignalMessage bytes for [fingerprint], or null if there is no usable session. */
    suspend fun encryptFor(fingerprint: String, plaintext: ByteArray): ByteArray?

    /** Tries each candidate's session; returns the sender and plaintext of the first that decrypts. */
    suspend fun decryptFromAny(ciphertext: ByteArray, candidates: Collection<String>): InboundMessage?
}

object RoutingId {
    const val BYTES = 16
    private val DOMAIN = "SidePing/route/v1".toByteArray()

    fun of(fingerprint: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(DOMAIN)
        digest.update(fingerprint.toByteArray())
        return digest.digest().copyOf(BYTES)
    }
}
