package app.sideping.core.identity

import java.security.MessageDigest

/**
 * Human-comparable fingerprint of a public key: SHA-256 over its encoding,
 * rendered as 16 groups of 4 uppercase hex characters. A display/verification aid only.
 */
object Fingerprint {
    fun of(publicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return digest.joinToString("") { "%02X".format(it) }
    }

    fun grouped(fingerprint: String): String = fingerprint.chunked(4).joinToString(" ")
}
