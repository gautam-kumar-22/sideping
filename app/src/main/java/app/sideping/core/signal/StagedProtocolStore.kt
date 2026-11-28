package app.sideping.core.signal

import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.SessionRecord

/**
 * Runs a handshake without touching persisted sessions or identities until [commit]
 * (docs/PROTOCOL.md §4 "Staged state"). Session and identity writes go to an in-memory
 * overlay; reads see the overlay first. Everything else, including the Kyber
 * "base key used" record that blocks replays, goes straight to [base].
 */
class StagedProtocolStore(
    private val base: CommittableProtocolStore,
) : CommittableProtocolStore by base {

    private val sessions = LinkedHashMap<SignalProtocolAddress, ByteArray>()
    private val identities = LinkedHashMap<SignalProtocolAddress, IdentityKey>()

    override fun loadSession(address: SignalProtocolAddress): SessionRecord? =
        sessions[address]?.let { SessionRecord(it) } ?: base.loadSession(address)

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        addresses.map { loadSession(it) ?: throw NoSessionException(it, "No session for $it") }

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
        sessions[address] = record.serialize()
    }

    override fun containsSession(address: SignalProtocolAddress): Boolean =
        sessions[address]?.let { SessionRecord(it).hasSenderChain() } ?: base.containsSession(address)

    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val previous = identities[address] ?: base.getIdentity(address)
        identities[address] = identityKey
        return if (previous != null && previous != identityKey) {
            IdentityKeyStore.IdentityChange.REPLACED_EXISTING
        } else {
            IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        }
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? = identities[address] ?: base.getIdentity(address)

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
        direction: IdentityKeyStore.Direction,
    ): Boolean = identities[address]?.let { it == identityKey } ?: base.isTrustedIdentity(address, identityKey, direction)

    /** Atomically persists staged sessions and identities. */
    fun commit() {
        base.inTransaction {
            identities.forEach { (address, key) -> base.saveIdentity(address, key) }
            sessions.forEach { (address, record) -> base.storeSession(address, SessionRecord(record)) }
        }
        discard()
    }

    fun discard() {
        sessions.values.forEach { it.fill(0) }
        sessions.clear()
        identities.clear()
    }
}
