package app.sideping.core.security

/**
 * Encrypts small secrets (key material) with a key-encryption key that never leaves
 * secure hardware. [associatedData] binds a blob to its purpose so it cannot be
 * swapped for a blob made for something else.
 */
interface KeyWrapper {
    fun wrap(plaintext: ByteArray, associatedData: ByteArray): ByteArray

    /** Throws if the blob was tampered with, was wrapped for other [associatedData], or the KEK is gone. */
    fun unwrap(blob: ByteArray, associatedData: ByteArray): ByteArray

    /** Deletes the KEK. Every blob it wrapped becomes permanently unreadable. */
    fun destroy()
}
