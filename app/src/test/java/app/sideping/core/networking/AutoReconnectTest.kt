package app.sideping.core.networking

import app.sideping.core.presence.PresenceDirectory
import app.sideping.core.presence.PresenceRegistry
import app.sideping.core.presence.PresenceTags
import app.sideping.core.transport.ConnectionState
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.InMemoryPresenceStore
import app.sideping.testing.localMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import app.sideping.core.settings.UserStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Presence tags, online status and automatic reconnection (docs/PROTOCOL.md, presence). */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoReconnectTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()
    private val nodes = mutableListOf<Node>()

    private inner class Node(val id: String, username: String, presenceOverride: PresenceDirectory? = null) {
        val transport = radio.node(id)
        val settings = FakeSettingsRepository()
        val contacts = FakeContactRepository()
        val blocked = mutableSetOf<String>()
        val policy = PeerPolicy { it !in blocked }
        val material = localMaterial(username)
        val registry = PresenceRegistry(InMemoryPresenceStore())
        val manager = PeerConnectionManager(
            transport, { material }, contacts, settings, policy, clock, dispatcher, presenceOverride ?: registry,
        )
        val fp get() = material.fingerprint

        init { nodes += this }

        fun peer(id: String) = manager.state.value.peers.firstOrNull { it.peerId == id }
    }

    /** As if the two had connected before: each holds the other's presence secret. */
    private suspend fun introduce(a: Node, b: Node) {
        a.registry.setContactSecret(b.fp, b.registry.ownSecret())
        b.registry.setContactSecret(a.fp, a.registry.ownSecret())
    }

    private fun TestScope.settle() = runCurrent()

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** Stops the endpoint rotation loops so the test scheduler can go idle. */
    private fun TestScope.finish() {
        nodes.forEach { it.manager.stopScanning() }
        runCurrent()
    }

    @Test fun `known contact coming into range connects without anyone tapping`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)

        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
        assertEquals(ConnectionState.CONNECTED, b.peer("A")!!.state)
        assertEquals(b.fp, a.peer("B")!!.fingerprint)
        finish()
    }

    @Test fun `contact is shown online before connecting, even with auto reconnect off`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        a.settings.setAutoReconnect(false); b.settings.setAutoReconnect(false)
        introduce(a, b)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(60_000)

        val seen = a.peer("B")!!
        assertEquals(ConnectionState.FOUND, seen.state)
        assertEquals(b.fp, seen.recognizedAs)
        assertNull("not authenticated yet", seen.fingerprint)
        finish()
    }

    @Test fun `an invisible phone doesn't connect by itself, and reconnects when visible again`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.settings.setStatus(UserStatus.INVISIBLE)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(60_000)
        assertEquals(ConnectionState.FOUND, a.peer("B")!!.state) // Alice sees Bob...
        assertNull(b.peer("A")) // ...but Bob can't see Alice, and she didn't ask.

        a.settings.setStatus(UserStatus.AVAILABLE); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
        finish()
    }

    @Test fun `strangers see no identity in the endpoint info`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val stranger = Node("S", "sam")
        a.manager.startScanning(); stranger.manager.startScanning(); settle()
        assertNull(stranger.peer("A")!!.recognizedAs)
        assertEquals(1 + 2 + PresenceTags.TAG_BYTES, a.transport.advertisingInfo!!.size)
        finish()
    }

    @Test fun `lost connection is re-established automatically`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)

        radio.disconnect("A", "B"); settle() // Link dropped (out of range, radio hiccup).
        assertEquals(ConnectionState.DISCONNECTED, a.peer("B")!!.state)
        assertTrue(b.fp in a.manager.state.value.reconnecting || a.fp in b.manager.state.value.reconnecting)

        wait(PeerConnectionManager.RECONNECT_DELAYS_MS[0] + PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
        assertEquals(ConnectionState.CONNECTED, b.peer("A")!!.state)
        assertTrue(a.manager.state.value.reconnecting.isEmpty())
        finish()
    }

    @Test fun `Disconnect stops auto-reconnect on both phones, and Connect then asks`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)

        a.manager.disconnect("B"); settle()
        wait(10 * 60_000)
        // Bob's phone got the goodbye: nobody reconnects or asks by itself.
        assertEquals(ConnectionState.DISCONNECTED, a.peer("B")!!.state)
        assertEquals(ConnectionState.DISCONNECTED, b.peer("A")!!.state)
        assertTrue(b.fp in a.manager.state.value.manuallyDisconnected)
        assertTrue(a.fp in b.manager.state.value.manuallyDisconnected)

        // Bob taps Connect: Alice is asked, not auto-accepted.
        b.manager.connect("A"); settle()
        assertEquals(ConnectionState.AWAITING_ACCEPTANCE, a.peer("B")!!.state)
        a.manager.accept("B"); settle()
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
        assertTrue(a.manager.state.value.manuallyDisconnected.isEmpty())
        assertTrue(b.manager.state.value.manuallyDisconnected.isEmpty())

        // Now a dropped link reconnects automatically again.
        radio.disconnect("A", "B"); settle()
        wait(PeerConnectionManager.RECONNECT_DELAYS_MS[0] + PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
        finish()
    }

    @Test fun `a Disconnect is remembered after the app restarts`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        a.manager.disconnect("B"); settle()
        a.manager.stopScanning(); b.manager.stopScanning(); settle()

        // Both phones restart (same stored data, new radios).
        val radio2 = FakeRadio()
        fun restart(old: Node, id: String) = PeerConnectionManager(
            radio2.node(id), { old.material }, old.contacts, old.settings, old.policy, clock, dispatcher, old.registry,
        )
        val a2 = restart(a, "A2")
        val b2 = restart(b, "B2")
        a2.startScanning(); b2.startScanning(); settle()
        wait(10 * 60_000)
        assertEquals(ConnectionState.FOUND, a2.state.value.peers.single().state)
        assertEquals(b.fp, a2.state.value.peers.single().recognizedAs)
        a2.stopScanning(); b2.stopScanning(); settle()
        finish()
    }

    @Test fun `declined request is not repeated on the next sighting`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        b.settings.setAutoReconnect(false) // Bob's phone will ask him.
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        assertEquals(ConnectionState.AWAITING_ACCEPTANCE, b.peer("A")!!.state)
        b.manager.reject("A"); settle()

        // Seen again later: Alice's phone doesn't ask again by itself.
        b.manager.stopScanning(); settle(); b.manager.startScanning(); settle()
        a.manager.stopScanning(); settle(); a.manager.startScanning(); settle()
        wait(10 * 60_000)
        assertNull(b.peer("A")?.takeIf { it.state == ConnectionState.AWAITING_ACCEPTANCE })
        assertTrue(b.fp in a.manager.state.value.manuallyDisconnected)
        finish()
    }

    @Test fun `retries are bounded when the contact is out of reach`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)

        a.transport.reachable = false
        b.transport.reachable = false
        radio.disconnect("A", "B"); settle()
        wait(30 * 60_000)

        assertTrue(a.manager.state.value.reconnecting.isEmpty())
        assertTrue(b.manager.state.value.reconnecting.isEmpty())
        assertEquals(ConnectionState.FAILED, a.peer("B")!!.state)
        finish()
    }

    @Test fun `auto reconnect off leaves a lost connection down`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        a.settings.setAutoReconnect(false); b.settings.setAutoReconnect(false)

        radio.disconnect("A", "B"); settle()
        wait(10 * 60_000)
        assertEquals(ConnectionState.DISCONNECTED, a.peer("B")!!.state)
        assertEquals(ConnectionState.DISCONNECTED, b.peer("A")!!.state)
        finish()
    }

    @Test fun `blocked contact is not recognised or reconnected`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        introduce(a, b)
        a.blocked += b.fp
        a.manager.startScanning(); b.manager.startScanning(); settle()
        wait(60_000)
        assertNull(a.peer("B")?.recognizedAs)
        assertFalse(a.peer("B")?.state == ConnectionState.CONNECTED)
        finish()
    }

    @Test fun `someone replaying a contact's tag fails the identity check and is not stored`() = runTest(dispatcher) {
        val alice = Node("A", "alice")
        val bob = Node("B", "bob")
        introduce(alice, bob)
        alice.manager.startScanning(); settle()
        alice.manager.stopScanning(); settle() // Alice leaves; Mallory copies her current tag.

        val copied = object : PresenceDirectory {
            override val ownSecretChanges: Flow<Int> = emptyFlow()
            override suspend fun ownTag(epoch: Long): ByteArray = alice.registry.ownTag(epoch)
            override suspend fun identify(tag: ByteArray, nowMillis: Long): String? = null
            override suspend fun markSeen(fingerprint: String, at: Long) = Unit
        }
        val mallory = Node("M", "alice", presenceOverride = copied)
        bob.manager.startScanning(); mallory.manager.startScanning(); settle()
        assertEquals("looks like Alice", alice.fp, bob.peer("M")!!.recognizedAs)

        wait(PeerConnectionManager.AUTO_YIELD_MS + 1_000)
        // Bob's phone asked; Mallory accepts to run the handshake.
        mallory.peer("B")?.takeIf { it.state == ConnectionState.AWAITING_ACCEPTANCE }?.let { mallory.manager.accept("B") }
        settle()

        val result = bob.peer("M")!!
        assertEquals(ConnectionState.FAILED, result.state)
        assertEquals("This device isn't the contact it appeared to be", result.failure)
        assertTrue("nothing about Mallory stored", bob.contacts.contacts.value.isEmpty())
        finish()
    }

    @Test fun `advertised code and tag rotate every epoch`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        a.manager.startScanning(); settle()
        val first = a.transport.advertisingInfo!!.copyOf()

        clock.now = PresenceTags.nextEpochStart(clock.now) + 1
        wait(PresenceTags.EPOCH_MS + 30_000)
        val second = a.transport.advertisingInfo!!
        assertFalse(first.contentEquals(second))
        assertEquals(2.toByte(), second[0])
        finish()
    }

    @Test fun `old version-1 endpoints are still listed, without presence`() = runTest(dispatcher) {
        val info = PeerConnectionManager.parseEndpointInfo(byteArrayOf(1, 0x12, 0x34))!!
        assertEquals("1234", info.deviceCode)
        assertNull(info.presenceTag)
        assertNull(PeerConnectionManager.parseEndpointInfo(byteArrayOf(2, 0x12, 0x34)))
    }
}
