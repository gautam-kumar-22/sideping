package app.sideping.core.contacts

import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

/**
 * Safety numbers via libsignal's NumericFingerprintGenerator (PROTOCOL.md §6). Each
 * side's serialized identity key doubles as its stable identifier. Both phones show
 * the same 60 digits.
 */
object SafetyNumbers {
    private const val VERSION = 2
    private const val ITERATIONS = 5200

    fun compute(localIdentityKey: ByteArray, remoteIdentityKey: ByteArray): String =
        NumericFingerprintGenerator(ITERATIONS)
            .createFor(VERSION, localIdentityKey, IdentityKey(localIdentityKey), remoteIdentityKey, IdentityKey(remoteIdentityKey))
            .displayableFingerprint
            .displayText

    /** 12 groups of 5 digits, as Signal displays them. */
    fun grouped(number: String): List<String> = number.chunked(5)
}
