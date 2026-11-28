package app.sideping.core.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.signal.libsignal.protocol.IdentityKeyPair

class SafetyNumbersTest {
    private val alice = IdentityKeyPair.generate().publicKey.serialize()
    private val bob = IdentityKeyPair.generate().publicKey.serialize()
    private val mallory = IdentityKeyPair.generate().publicKey.serialize()

    @Test fun `both sides see the same 60 digits`() {
        val onAlice = SafetyNumbers.compute(alice, bob)
        val onBob = SafetyNumbers.compute(bob, alice)
        assertEquals(onAlice, onBob)
        assertEquals(60, onAlice.length)
        assertEquals(12, SafetyNumbers.grouped(onAlice).size)
    }

    @Test fun `an impostor key changes the number`() {
        assertNotEquals(SafetyNumbers.compute(alice, bob), SafetyNumbers.compute(alice, mallory))
    }
}
