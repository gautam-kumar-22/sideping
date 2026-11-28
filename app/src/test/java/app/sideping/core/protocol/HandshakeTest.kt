package app.sideping.core.protocol

import com.google.protobuf.ByteString
import app.sideping.core.protocol.proto.Frame
import app.sideping.core.signal.LocalProtocolMaterial
import app.sideping.core.signal.StagedProtocolStore
import app.sideping.testing.localMaterial
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.message.SignalMessage

class HandshakeTest {
    private val alice = localMaterial("alice")
    private val bob = localMaterial("bob")

    private fun session(m: LocalProtocolMaterial) = HandshakeSession(m, StagedProtocolStore(m.store))

    private class Outcome(val a: HandshakeStep.Complete?, val b: HandshakeStep.Complete?, val failures: List<String>)

    /** Pumps frames between two sessions until both finish; [tamper] can rewrite frames in flight. */
    private fun run(
        a: HandshakeSession,
        b: HandshakeSession,
        tamper: (from: String, bytes: ByteArray) -> ByteArray = { _, it -> it },
    ): Outcome {
        val queue = ArrayDeque<Pair<String, ByteArray>>()
        queue += "a" to a.start()
        queue += "b" to b.start()
        var doneA: HandshakeStep.Complete? = null
        var doneB: HandshakeStep.Complete? = null
        val failures = mutableListOf<String>()
        while (queue.isNotEmpty()) {
            val (from, raw) = queue.removeFirst()
            val target = if (from == "a") b else a
            when (val step = target.onBytes(tamper(from, raw))) {
                is HandshakeStep.Send -> queue += (if (from == "a") "b" else "a") to step.frame
                is HandshakeStep.Complete -> {
                    if (from == "a") doneB = step else doneA = step
                    step.reply?.let { queue += (if (from == "a") "b" else "a") to it }
                }
                is HandshakeStep.Fail -> failures += step.reason
                HandshakeStep.Wait -> Unit
            }
        }
        return Outcome(doneA, doneB, failures)
    }

    @Test fun `both peers authenticate each other`() {
        val a = session(alice)
        val b = session(bob)
        val out = run(a, b)

        assertEquals(emptyList<String>(), out.failures)
        assertEquals("bob", out.a!!.peer.username)
        assertEquals("alice", out.b!!.peer.username)
        assertArrayEquals(bob.identityKeyPair.publicKey.serialize(), out.a.peer.identityKey)
        assertArrayEquals(alice.identityKeyPair.publicKey.serialize(), out.b.peer.identityKey)
    }

    @Test fun `committed sessions can exchange messages afterwards`() {
        run(session(alice), session(bob)).also { assertEquals(emptyList<String>(), it.failures) }
        // Not yet committed: nothing in the real stores.
        val aAddr = SignalProtocolAddress(alice.fingerprint, 1)
        val bAddr = SignalProtocolAddress(bob.fingerprint, 1)
        assertFalse(alice.store.containsSession(bAddr))

        val a = session(alice)
        val b = session(bob)
        run(a, b)
        a.store.commit()
        b.store.commit()
        assertTrue(alice.store.containsSession(bAddr))
        assertTrue(bob.store.containsSession(aAddr))

        // Responder has received a message, so it can send a SignalMessage the initiator decrypts.
        val (responder, initiator) = if (out(alice, bob)) bob to alice else alice to bob
        val rAddr = SignalProtocolAddress(responder.fingerprint, 1)
        val iAddr = SignalProtocolAddress(initiator.fingerprint, 1)
        val ct = SessionCipher(responder.store, rAddr, iAddr).encrypt("hi".toByteArray())
        val pt = SessionCipher(initiator.store, iAddr, rAddr).decrypt(SignalMessage(ct.serialize()))
        assertEquals("hi", String(pt))
    }

    /** True if alice is the initiator (smaller identity key). */
    private fun out(a: LocalProtocolMaterial, b: LocalProtocolMaterial): Boolean {
        val x = a.identityKeyPair.publicKey.serialize()
        val y = b.identityKeyPair.publicKey.serialize()
        for (i in x.indices) {
            val c = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (c != 0) return c < 0
        }
        return false
    }

    @Test fun `nothing is persisted when the handshake is not committed`() {
        val a = session(alice)
        val b = session(bob)
        run(a, b)
        a.store.discard()
        b.store.discard()
        assertFalse(alice.store.containsSession(SignalProtocolAddress(bob.fingerprint, 1)))
        assertNull(bob.store.getIdentity(SignalProtocolAddress(alice.fingerprint, 1)))
    }

    @Test fun `tampered auth ciphertext is rejected`() {
        val out = run(session(alice), session(bob)) { _, bytes ->
            val f = Frame.parseFrom(bytes)
            if (!f.hasAuth()) bytes else {
                val ct = f.auth.ciphertext.toByteArray().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
                f.toBuilder().setAuth(f.auth.toBuilder().setCiphertext(ByteString.copyFrom(ct))).build().toByteArray()
            }
        }
        assertTrue(out.failures.isNotEmpty())
        assertNull(out.a)
        assertNull(out.b)
    }

    @Test fun `swapped hello bundle (man in the middle) is rejected`() {
        val mallory = localMaterial("mallory")
        val malloryHello = session(mallory).start()
        // Replace alice's Hello with mallory's in flight; alice's key no longer matches what bob sees.
        var swapped = false
        val out = run(session(alice), session(bob)) { from, bytes ->
            if (from == "a" && !swapped) { swapped = true; malloryHello } else bytes
        }
        // Neither side may authenticate. Depending on which random key sorts first (the
        // initiator role), the exchange either fails explicitly or stalls; a stall ends with
        // the 20 s handshake timeout in PeerConnectionManager.
        assertNull(out.a)
        assertNull(out.b)
    }

    @Test fun `replaying an old auth message into a new handshake fails`() {
        // Record the initiator's Auth frame from a first handshake.
        var recorded: ByteArray? = null
        run(session(alice), session(bob)) { _, bytes ->
            if (Frame.parseFrom(bytes).hasAuth() && recorded == null) recorded = bytes
            bytes
        }
        val initiatorIsAlice = out(alice, bob)
        val responder = session(if (initiatorIsAlice) bob else alice)
        val attackerHello = (if (initiatorIsAlice) session(alice) else session(bob)).start()
        responder.start()
        assertEquals(HandshakeStep.Wait, responder.onBytes(attackerHello))
        val step = responder.onBytes(recorded!!)
        assertTrue("expected failure, got $step", step is HandshakeStep.Fail)
    }

    @Test fun `reflected hello with our own identity is rejected`() {
        val a = session(alice)
        val step = a.onBytes(session(alice).start())
        assertEquals(HandshakeStep.Fail("peer presented our own identity"), step)
    }

    @Test fun `garbage and unexpected frames are rejected without crashing`() {
        val random = java.util.Random(42)
        repeat(200) {
            val bytes = ByteArray(random.nextInt(600)).also(random::nextBytes)
            val step = session(alice).onBytes(bytes)
            assertTrue(step is HandshakeStep.Fail)
        }
        val oversized = session(alice).onBytes(ByteArray(FrameCodec.MAX_FRAME_BYTES + 1))
        assertEquals(HandshakeStep.Fail("frame too large"), oversized)
    }

    @Test fun `frames after the limit are rejected`() {
        val a = session(alice)
        val bobHello = session(bob).start()
        a.onBytes(bobHello)
        repeat(HandshakeSession.MAX_FRAMES) { a.onBytes(bobHello) }
        assertTrue(a.onBytes(bobHello) is HandshakeStep.Fail)
    }
}
