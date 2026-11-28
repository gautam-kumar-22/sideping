package app.sideping.core.signal

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.security.EnvelopeRecordCipher
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeKeyWrapper
import app.sideping.testing.localMaterial
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.io.File

@RunWith(AndroidJUnit4::class)
class PersistentProtocolStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: SidePingDatabase
    private lateinit var store: PersistentProtocolStore
    private val identity = IdentityKeyPair.generate()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java)
            .allowMainThreadQueries().build()
        val cipher = EnvelopeRecordCipher(File(tmp.root, "dek.bin"), FakeKeyWrapper())
        store = PersistentProtocolStore(db, cipher, FakeClock(), identity, 1234)
    }

    @After fun tearDown() = db.close()

    private fun storeLocalPrekeys(): Pair<SignedPreKeyRecord, KyberPreKeyRecord> {
        val spk = ECKeyPair.generate()
        val signed = SignedPreKeyRecord(1, 0, spk, identity.privateKey.calculateSignature(spk.publicKey.serialize()))
        val kpk = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kyber = KyberPreKeyRecord(1, 0, kpk, identity.privateKey.calculateSignature(kpk.publicKey.serialize()))
        store.storeSignedPreKey(1, signed)
        store.storeKyberPreKey(1, kyber)
        return signed to kyber
    }

    @Test fun `prekeys round-trip and are not stored in plaintext`() {
        val (signed, kyber) = storeLocalPrekeys()
        assertArrayEquals(signed.serialize(), store.loadSignedPreKey(1).serialize())
        assertArrayEquals(kyber.serialize(), store.loadKyberPreKey(1).serialize())
        val raw = db.signalDao().signedPreKey(1)!!.record
        val privateKey = signed.keyPair.privateKey.serialize()
        assertFalse("private prekey visible in DB", raw.containsSubsequence(privateKey))
    }

    @Test fun `full session established with the persistent store as responder`() {
        val (signed, kyber) = storeLocalPrekeys()
        val local = SignalProtocolAddress("me", 1)
        val alice = localMaterial("alice")
        val aliceAddr = SignalProtocolAddress("alice", 1)
        val bundle = PreKeyBundle(1234, 1, PreKeyBundle.NULL_PRE_KEY_ID, null, 1, signed.keyPair.publicKey, signed.signature,
            identity.publicKey, 1, kyber.keyPair.publicKey, kyber.signature)
        SessionBuilder(alice.store, local, aliceAddr).process(bundle)
        val first = SessionCipher(alice.store, aliceAddr, local).encrypt("hello".toByteArray())
        val pt = SessionCipher(store, local, aliceAddr).decrypt(PreKeySignalMessage(first.serialize()))
        assertEquals("hello", String(pt))
        assertTrue(store.containsSession(aliceAddr))

        // Replaying the same PreKeySignalMessage reuses the base key with the last-resort Kyber key.
        store.deleteSession(aliceAddr)
        try {
            SessionCipher(store, local, aliceAddr).decrypt(PreKeySignalMessage(first.serialize()))
            fail("replay accepted")
        } catch (e: Exception) {
            assertTrue("unexpected $e", e is ReusedBaseKeyException || e.cause is ReusedBaseKeyException ||
                e.javaClass.simpleName.contains("Reused") || e is org.signal.libsignal.protocol.InvalidMessageException)
        }
    }

    @Test fun `staged writes are invisible until commit`() {
        val staged = StagedProtocolStore(store)
        val addr = SignalProtocolAddress("bob", 1)
        val bobKey = IdentityKeyPair.generate().publicKey
        staged.saveIdentity(addr, bobKey)
        assertEquals(bobKey, staged.getIdentity(addr))
        assertEquals(null, store.getIdentity(addr))
        staged.commit()
        assertEquals(bobKey, store.getIdentity(addr))
    }

    private fun ByteArray.containsSubsequence(needle: ByteArray): Boolean =
        (0..size - needle.size).any { i -> needle.indices.all { this[i + it] == needle[it] } }
}
