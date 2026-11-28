package app.sideping.core.signal

import app.sideping.core.common.Clock
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.SignalIdentityEntity
import app.sideping.core.database.entity.SignalKyberPreKeyEntity
import app.sideping.core.database.entity.SignalKyberPreKeyUsedEntity
import app.sideping.core.database.entity.SignalPreKeyEntity
import app.sideping.core.database.entity.SignalSessionEntity
import app.sideping.core.database.entity.SignalSignedPreKeyEntity
import app.sideping.core.security.RecordCipher
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.util.UUID

/**
 * Room-backed libsignal store. Secret records are sealed with [cipher]; AAD names the
 * table and row. Blocking — call from a background dispatcher.
 *
 * Trust decisions are SidePing's (docs/PROTOCOL.md §5): libsignal is told every identity is
 * trusted, and the app tracks verification separately.
 */
class PersistentProtocolStore(
    private val db: SidePingDatabase,
    private val cipher: RecordCipher,
    private val clock: Clock,
    private val identityKeyPair: IdentityKeyPair,
    private val registrationId: Int,
) : CommittableProtocolStore {

    private val dao = db.signalDao()

    override fun inTransaction(block: () -> Unit) = db.runInTransaction(block)

    // Identity

    override fun getIdentityKeyPair(): IdentityKeyPair = identityKeyPair

    override fun getLocalRegistrationId(): Int = registrationId

    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityKeyStore.IdentityChange {
        val existing = dao.identity(address.name)
        dao.upsertIdentity(SignalIdentityEntity(address.name, identityKey.serialize(), clock.nowMillis()))
        return if (existing != null && !existing.identityKey.contentEquals(identityKey.serialize())) {
            IdentityKeyStore.IdentityChange.REPLACED_EXISTING
        } else {
            IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        }
    }

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
        direction: IdentityKeyStore.Direction,
    ): Boolean {
        // Addresses are derived from the identity key, so a stored key that differs means
        // corrupted state, not a legitimate key change.
        val existing = dao.identity(address.name) ?: return true
        return existing.identityKey.contentEquals(identityKey.serialize())
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? =
        dao.identity(address.name)?.let { IdentityKey(it.identityKey) }

    // Sessions

    override fun loadSession(address: SignalProtocolAddress): SessionRecord? =
        dao.session(address.name, address.deviceId)?.let { SessionRecord(open(it.record, sessionAad(address))) }

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        addresses.map { loadSession(it) ?: throw NoSessionException(it, "No session for $it") }

    override fun getSubDeviceSessions(name: String): List<Int> = dao.subDeviceIds(name)

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
        dao.upsertSession(SignalSessionEntity(address.name, address.deviceId, seal(record.serialize(), sessionAad(address))))
    }

    override fun containsSession(address: SignalProtocolAddress): Boolean =
        loadSession(address)?.let { it.hasSenderChain() } ?: false

    override fun deleteSession(address: SignalProtocolAddress) = dao.deleteSession(address.name, address.deviceId)

    override fun deleteAllSessions(name: String) = dao.deleteSessions(name)

    // One-time prekeys (not generated yet, see PROTOCOL.md §4)

    override fun loadPreKey(preKeyId: Int): PreKeyRecord =
        dao.preKey(preKeyId)?.let { PreKeyRecord(open(it.record, aad("prekey", preKeyId))) }
            ?: throw InvalidKeyIdException("No prekey $preKeyId")

    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) =
        dao.upsertPreKey(SignalPreKeyEntity(preKeyId, seal(record.serialize(), aad("prekey", preKeyId))))

    override fun containsPreKey(preKeyId: Int): Boolean = dao.preKey(preKeyId) != null

    override fun removePreKey(preKeyId: Int) = dao.deletePreKey(preKeyId)

    // Signed prekeys

    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord =
        dao.signedPreKey(signedPreKeyId)?.let { SignedPreKeyRecord(open(it.record, aad("signed", it.id))) }
            ?: throw InvalidKeyIdException("No signed prekey $signedPreKeyId")

    override fun loadSignedPreKeys(): List<SignedPreKeyRecord> =
        dao.signedPreKeys().map { SignedPreKeyRecord(open(it.record, aad("signed", it.id))) }

    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) = dao.upsertSignedPreKey(
        SignalSignedPreKeyEntity(signedPreKeyId, seal(record.serialize(), aad("signed", signedPreKeyId)), clock.nowMillis()),
    )

    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = dao.signedPreKey(signedPreKeyId) != null

    override fun removeSignedPreKey(signedPreKeyId: Int) = dao.deleteSignedPreKey(signedPreKeyId)

    // Kyber prekeys

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord =
        dao.kyberPreKey(kyberPreKeyId)?.let { KyberPreKeyRecord(open(it.record, aad("kyber", it.id))) }
            ?: throw InvalidKeyIdException("No kyber prekey $kyberPreKeyId")

    override fun loadKyberPreKeys(): List<KyberPreKeyRecord> =
        dao.kyberPreKeys().map { KyberPreKeyRecord(open(it.record, aad("kyber", it.id))) }

    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) = dao.upsertKyberPreKey(
        SignalKyberPreKeyEntity(kyberPreKeyId, seal(record.serialize(), aad("kyber", kyberPreKeyId)), clock.nowMillis()),
    )

    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = dao.kyberPreKey(kyberPreKeyId) != null

    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        val inserted = dao.insertKyberPreKeyUse(SignalKyberPreKeyUsedEntity(kyberPreKeyId, signedPreKeyId, baseKey.serialize()))
        if (inserted == -1L) throw ReusedBaseKeyException("Base key already used with kyber prekey $kyberPreKeyId")
    }

    // Sender keys (group messaging, MVP 3)

    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) =
        throw UnsupportedOperationException("Group messaging is not implemented")

    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? = null

    private fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray =
        try { cipher.seal(plaintext, aad) } finally { plaintext.fill(0) }

    private fun open(blob: ByteArray, aad: ByteArray): ByteArray = cipher.open(blob, aad)

    private fun sessionAad(address: SignalProtocolAddress) = "signal_sessions|${address.name}|${address.deviceId}".toByteArray()

    private fun aad(kind: String, id: Int) = "signal_$kind|$id".toByteArray()
}
