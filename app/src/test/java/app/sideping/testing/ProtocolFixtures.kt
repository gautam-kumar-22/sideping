package app.sideping.testing

import app.sideping.core.signal.CommittableProtocolStore
import app.sideping.core.signal.LocalProtocolMaterial
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore
import org.signal.libsignal.protocol.util.KeyHelper

class InMemoryCommittableStore(identity: IdentityKeyPair, registrationId: Int) :
    CommittableProtocolStore,
    org.signal.libsignal.protocol.state.SignalProtocolStore by InMemorySignalProtocolStore(identity, registrationId) {
    override fun inTransaction(block: () -> Unit) = block()
}

/** Real libsignal keys with an in-memory store, generated the same way LocalProtocolKeys does. */
fun localMaterial(username: String, identity: IdentityKeyPair = IdentityKeyPair.generate()): LocalProtocolMaterial {
    val registrationId = KeyHelper.generateRegistrationId(false)
    val store = InMemoryCommittableStore(identity, registrationId)
    val spk = ECKeyPair.generate()
    val signed = SignedPreKeyRecord(1, 0, spk, identity.privateKey.calculateSignature(spk.publicKey.serialize()))
    val kpk = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
    val kyber = KyberPreKeyRecord(1, 0, kpk, identity.privateKey.calculateSignature(kpk.publicKey.serialize()))
    store.storeSignedPreKey(1, signed)
    store.storeKyberPreKey(1, kyber)
    return LocalProtocolMaterial(identity, registrationId, signed, kyber, username, store)
}
