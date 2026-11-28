package app.sideping.core.signal

import app.sideping.core.common.Clock
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.dao.UserProfileDao
import app.sideping.core.identity.Fingerprint
import app.sideping.core.identity.IdentityKeyStore
import app.sideping.core.security.RecordCipher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.util.KeyHelper
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** Everything the handshake needs about the local side. */
class LocalProtocolMaterial(
    val identityKeyPair: IdentityKeyPair,
    val registrationId: Int,
    val signedPreKey: SignedPreKeyRecord,
    val kyberPreKey: KyberPreKeyRecord,
    val username: String,
    val store: CommittableProtocolStore,
) {
    val fingerprint: String = Fingerprint.of(identityKeyPair.publicKey.serialize())
}

fun interface ProtocolMaterialSource {
    suspend fun get(): LocalProtocolMaterial
}

/**
 * Loads the local libsignal material, generating the registration id, signed prekey and
 * last-resort Kyber prekey on first use. Prekeys are signed with the identity key the same
 * way libsignal clients do; rotation is not implemented yet (PROTOCOL.md §4 ⚠2).
 */
@Singleton
class LocalProtocolKeys @Inject constructor(
    private val identityKeys: IdentityKeyStore,
    private val profiles: UserProfileDao,
    private val db: SidePingDatabase,
    private val cipher: RecordCipher,
    private val clock: Clock,
    @Named(IO_DISPATCHER) private val io: CoroutineDispatcher,
) : ProtocolMaterialSource {
    private val mutex = Mutex()
    private var cached: LocalProtocolMaterial? = null

    override suspend fun get(): LocalProtocolMaterial = mutex.withLock {
        cached ?: withContext(io) { load() }.also { cached = it }
    }

    private suspend fun load(): LocalProtocolMaterial {
        val profile = checkNotNull(profiles.getSelf()) { "No local identity" }
        val identity = checkNotNull(identityKeys.identityKeyPair()) { "Identity key missing" }
        val registrationId = profile.registrationId
            ?: KeyHelper.generateRegistrationId(false).also { profiles.setSelfRegistrationId(it) }
        val store = PersistentProtocolStore(db, cipher, clock, identity, registrationId)

        val signed = store.loadSignedPreKeys().lastOrNull() ?: run {
            val pair = ECKeyPair.generate()
            val signature = identity.privateKey.calculateSignature(pair.publicKey.serialize())
            SignedPreKeyRecord(SIGNED_PREKEY_ID, clock.nowMillis(), pair, signature)
                .also { store.storeSignedPreKey(it.id, it) }
        }
        val kyber = store.loadKyberPreKeys().lastOrNull() ?: run {
            val pair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
            val signature = identity.privateKey.calculateSignature(pair.publicKey.serialize())
            KyberPreKeyRecord(KYBER_PREKEY_ID, clock.nowMillis(), pair, signature)
                .also { store.storeKyberPreKey(it.id, it) }
        }
        return LocalProtocolMaterial(identity, registrationId, signed, kyber, profile.username, store)
    }

    private companion object {
        const val SIGNED_PREKEY_ID = 1
        const val KYBER_PREKEY_ID = 1
    }
}
