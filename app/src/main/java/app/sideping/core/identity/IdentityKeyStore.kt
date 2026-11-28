package app.sideping.core.identity

import org.signal.libsignal.protocol.IdentityKeyPair

/**
 * Owns the local libsignal identity key pair (docs/SECURITY.md §3). Most callers only
 * need [publicKey]; [identityKeyPair] exists for the libsignal protocol store.
 */
interface IdentityKeyStore {
    /** Serialized public identity key, or null if no identity exists. */
    suspend fun publicKey(): ByteArray?

    /** Generates the identity key pair if none exists, then returns the serialized public key. */
    suspend fun getOrCreate(): ByteArray

    /**
     * Decrypts and returns the full key pair. Only the libsignal protocol store may call
     * this; never log, persist or transmit the result.
     */
    suspend fun identityKeyPair(): IdentityKeyPair?

    /** Irreversibly deletes the identity key (used by "reset identity"). */
    suspend fun delete()
}
