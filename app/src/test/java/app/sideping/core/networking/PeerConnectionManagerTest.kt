package app.sideping.core.networking

import app.sideping.core.transport.ConnectionState
import app.sideping.core.transport.TransportEvent
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.FakeTransport
import app.sideping.testing.localMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PeerConnectionManagerTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()

    private inner class Node(id: String, username: String, discoverable: Boolean = true) {
        val transport: FakeTransport = radio.node(id)
        val settings = FakeSettingsRepository()
        val contacts = FakeContactRepository()
        val blocked = mutableSetOf<String>()
        val policy = PeerPolicy { it !in blocked }
        val material = localMaterial(username)
        val manager = PeerConnectionManager(transport, { material }, contacts, settings, policy, clock, dispatcher)

        init {
            TestScope(dispatcher).runTest { settings.setDiscoverable(discoverable) }
        }

        fun peers() = manager.state.value.peers
        fun peer(id: String) = peers().firstOrNull { it.peerId == id }
    }

    private fun node(id: String, name: String, discoverable: Boolean = true) = Node(id, name, discoverable)

    private fun TestScope.settle() = runCurrent()

    @Test fun `discover, request, accept and authenticate`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()

        assertEquals(ConnectionState.FOUND, a.peer("B")!!.state)
        assertNull("no name before authentication", a.peer("B")!!.username)
        assertEquals(b.manager.state.value.localDeviceCode, a.peer("B")!!.deviceCode)

        a.manager.connect("B"); settle()
        assertEquals(ConnectionState.CONNECTING, a.peer("B")!!.state)
        assertEquals(ConnectionState.AWAITING_ACCEPTANCE, b.peer("A")!!.state)
        assertTrue(b.peer("A")!!.incoming)

        b.manager.accept("A"); settle()
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
        assertEquals(ConnectionState.CONNECTED, b.peer("A")!!.state)
        assertEquals("bob", a.peer("B")!!.username)
        assertEquals("alice", b.peer("A")!!.username)
        assertEquals(b.material.fingerprint, a.peer("B")!!.fingerprint)
        assertEquals(listOf("bob"), a.contacts.contacts.value.map { it.username })
        assertFalse("new contacts start unverified", a.contacts.contacts.value.single().verified)
    }

    @Test fun `declined request leaves no contact`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect("B"); settle()
        b.manager.reject("A"); settle()
        assertEquals(ConnectionState.FAILED, a.peer("B")!!.state)
        assertNull(b.peer("A"))
        assertTrue(a.contacts.contacts.value.isEmpty())
    }

    @Test fun `unanswered incoming request is declined after timeout`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect("B"); settle()
        advanceTimeBy(PeerConnectionManager.ACCEPT_TIMEOUT_MS + 1); settle()
        assertNull(b.peer("A"))
        assertEquals(ConnectionState.FAILED, a.peer("B")!!.state)
    }

    @Test fun `silent peer fails the identity check after timeout`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        b.transport.outgoingFilter = { null } // bob's frames never arrive
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect("B"); settle()
        b.manager.accept("A"); settle()
        assertEquals(ConnectionState.AUTHENTICATING, a.peer("B")!!.state)
        advanceTimeBy(PeerConnectionManager.HANDSHAKE_TIMEOUT_MS + 1); settle()
        assertEquals(ConnectionState.FAILED, a.peer("B")!!.state)
        assertEquals("Identity check timed out", a.peer("B")!!.failure)
        assertTrue(a.contacts.contacts.value.isEmpty())
    }

    @Test fun `corrupted handshake frames fail and persist nothing`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        b.transport.outgoingFilter = { bytes -> bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x55).toByte() } }
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect("B"); settle()
        b.manager.accept("A"); settle()
        assertEquals(ConnectionState.FAILED, a.peer("B")!!.state)
        assertTrue(a.contacts.contacts.value.isEmpty())
        assertTrue(b.contacts.contacts.value.isEmpty())
    }

    @Test fun `non-SidePing endpoints are ignored`() = runTest(dispatcher) {
        val a = node("A", "alice")
        a.manager.startScanning(); settle()
        a.transport.inject(TransportEvent.PeerFound("X", byteArrayOf(9, 9, 9, 9))); settle()
        assertNull(a.peer("X"))
    }

    @Test fun `unsolicited connection without acceptance is dropped`() = runTest(dispatcher) {
        val a = node("A", "alice")
        a.manager.startScanning(); settle()
        a.transport.inject(TransportEvent.Connected("Z")); settle()
        assertNull(a.peer("Z"))
    }

    @Test fun `pending incoming requests are capped`() = runTest(dispatcher) {
        val target = node("T", "target")
        target.manager.startScanning(); settle()
        val callers = (1..PeerConnectionManager.MAX_PENDING_REQUESTS + 1).map { node("C$it", "caller$it") }
        callers.forEach { it.manager.startScanning() }; settle()
        callers.forEach { it.manager.connect("T") }; settle()
        assertEquals(
            PeerConnectionManager.MAX_PENDING_REQUESTS,
            target.peers().count { it.state == ConnectionState.AWAITING_ACCEPTANCE },
        )
    }

    @Test fun `not discoverable means not advertised, but can still connect out`() = runTest(dispatcher) {
        val a = node("A", "alice", discoverable = false)
        val b = node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()
        assertNull(a.manager.state.value.localDeviceCode)
        assertNull("B can't see A", b.peer("A"))
        a.manager.connect("B"); settle()
        b.manager.accept("A"); settle()
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
    }

    @Test fun `going to background stops discovery but keeps connections`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect("B"); settle(); b.manager.accept("A"); settle()

        a.manager.setForeground(false); settle()
        assertFalse(a.manager.state.value.scanning)
        assertFalse(a.manager.state.value.advertising)
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)

        a.manager.setForeground(true); settle()
        assertTrue("resumes because the user still wants to scan", a.manager.state.value.scanning)
    }

    private fun TestScope.connected(): Pair<Node, Node> {
        val a = node("A", "alice")
        val b = node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect("B"); settle(); b.manager.accept("A"); settle()
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)
        return a to b
    }

    @Test fun `authenticated peers exchange encrypted bytes both ways`() = runTest(dispatcher) {
        val (a, b) = connected()
        val atB = mutableListOf<InboundMessage>()
        val atA = mutableListOf<InboundMessage>()
        backgroundScope.launch(dispatcher) { b.manager.inbound.collect { atB += it } }
        backgroundScope.launch(dispatcher) { a.manager.inbound.collect { atA += it } }
        settle()

        assertTrue(a.manager.send(b.material.fingerprint, "hello bob".toByteArray()))
        assertTrue(b.manager.send(a.material.fingerprint, "hi alice".toByteArray()))
        settle()

        assertEquals("hello bob", String(atB.single().plaintext))
        assertEquals(a.material.fingerprint, atB.single().fingerprint)
        assertEquals("hi alice", String(atA.single().plaintext))
        // What crossed the radio is not the plaintext.
        val wire = a.transport.sent.last()
        assertFalse(String(wire, Charsets.ISO_8859_1).contains("hello bob"))
    }

    @Test fun `send to a peer that isn't connected returns false`() = runTest(dispatcher) {
        val a = node("A", "alice")
        assertFalse(a.manager.send("unknown", byteArrayOf(1)))
    }

    @Test fun `connected peers flow tracks authentication`() = runTest(dispatcher) {
        val (a, b) = connected()
        assertEquals(setOf(b.material.fingerprint), a.manager.connectedPeers.first())
        a.manager.disconnect("B"); settle()
        assertEquals(emptySet<String>(), a.manager.connectedPeers.first())
    }

    @Test fun `invalid envelopes from an authenticated peer eventually disconnect it`() = runTest(dispatcher) {
        val (a, _) = connected()
        repeat(PeerConnectionManager.MAX_BAD_FRAMES + 1) {
            a.transport.inject(TransportEvent.PayloadReceived("B", byteArrayOf(1, 2, 3)))
        }
        settle()
        assertEquals(ConnectionState.FAILED, a.peer("B")!!.state)
    }

    @Test fun `replayed envelope is dropped`() = runTest(dispatcher) {
        val (a, b) = connected()
        val atB = mutableListOf<InboundMessage>()
        backgroundScope.launch(dispatcher) { b.manager.inbound.collect { atB += it } }
        settle()
        a.manager.send(b.material.fingerprint, "once".toByteArray()); settle()
        b.transport.inject(TransportEvent.PayloadReceived("A", a.transport.sent.last())); settle()
        assertEquals(1, atB.size)
    }

    @Test fun `flooding peer is disconnected`() = runTest(dispatcher) {
        val (a, b) = connected()
        repeat(PeerConnectionManager.MAX_FRAMES_PER_WINDOW + 1) { a.manager.send(b.material.fingerprint, byteArrayOf(1)) }
        settle()
        assertEquals(ConnectionState.FAILED, b.peer("A")!!.state)
    }

    @Test fun `stop scanning clears sightings`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()
        assertEquals(1, a.peers().size)
        a.manager.stopScanning(); settle()
        assertTrue(a.peers().isEmpty())
    }

    @Test fun `stay reachable keeps looking in the background with duty-cycled discovery`() = runTest(dispatcher) {
        val a = node("A", "alice")
        a.manager.startScanning(); settle()
        a.manager.setKeepAlive(true)
        a.manager.setForeground(false); settle()
        assertTrue(a.manager.state.value.scanning)
        assertTrue(a.manager.state.value.background)
        assertTrue("still advertising", a.manager.state.value.advertising)
        assertTrue(a.transport.discovering)

        advanceTimeBy(PeerConnectionManager.DUTY_ON_MS + 1); settle()
        assertFalse("discovery rests between bursts", a.transport.discovering)
        val starts = a.transport.discoveryStarts
        advanceTimeBy(PeerConnectionManager.DUTY_OFF_MS); settle()
        assertTrue(a.transport.discovering)
        assertEquals(starts + 1, a.transport.discoveryStarts)

        a.manager.setForeground(true); settle()
        assertFalse(a.manager.state.value.background)
        assertTrue(a.transport.discovering)
    }

    @Test fun `without stay reachable, going to background stops discovery`() = runTest(dispatcher) {
        val a = node("A", "alice")
        a.manager.startScanning(); settle()
        a.manager.setForeground(false); settle()
        assertFalse(a.manager.state.value.scanning)
        assertFalse(a.transport.discovering)
    }

    @Test fun `low battery pauses discovery and advertising but keeps connections`() = runTest(dispatcher) {
        val (a, _) = connected()
        a.manager.setPowerPaused(true); settle()
        val s = a.manager.state.value
        assertEquals(PauseReason.LOW_BATTERY, s.paused)
        assertFalse(s.scanning)
        assertFalse(s.advertising)
        assertEquals(ConnectionState.CONNECTED, a.peer("B")!!.state)

        a.manager.setPowerPaused(false); settle()
        assertTrue(a.manager.state.value.scanning)
        assertNull(a.manager.state.value.paused)
    }

    @Test fun `endpoint that keeps failing the identity check is refused for a while`() = runTest(dispatcher) {
        val target = node("T", "target")
        val caller = node("C", "caller")
        caller.transport.outgoingFilter = { bytes -> bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x55).toByte() } }
        target.manager.startScanning(); caller.manager.startScanning(); settle()
        repeat(PeerConnectionManager.BACKOFF_FAILURES) {
            caller.manager.connect("T"); settle()
            target.manager.accept("C"); settle()
            assertEquals(ConnectionState.FAILED, target.peer("C")!!.state)
        }
        caller.manager.connect("T"); settle()
        assertEquals("auto-declined", ConnectionState.FAILED, target.peer("C")!!.state)

        clock.now += PeerConnectionManager.BACKOFF_WINDOW_MS + 1
        caller.manager.connect("T"); settle()
        assertEquals(ConnectionState.AWAITING_ACCEPTANCE, target.peer("C")!!.state)
    }

    @Test fun `incoming requests are rate limited`() = runTest(dispatcher) {
        val target = node("T", "target")
        target.manager.startScanning(); settle()
        val reachedPrompt = (0 until PeerConnectionManager.MAX_INCOMING_PER_MINUTE + 2).map { i ->
            val caller = node("X$i", "caller$i", discoverable = false)
            caller.manager.startScanning(); settle()
            caller.manager.connect("T"); settle()
            val prompted = target.peer("X$i")?.state == ConnectionState.AWAITING_ACCEPTANCE
            target.manager.reject("X$i"); settle() // keep pending slots free
            prompted
        }
        assertEquals(List(PeerConnectionManager.MAX_INCOMING_PER_MINUTE) { true } + listOf(false, false), reachedPrompt)

        clock.now += 61_000
        val late = node("Y", "late", discoverable = false)
        late.manager.startScanning(); settle()
        late.manager.connect("T"); settle()
        assertEquals(ConnectionState.AWAITING_ACCEPTANCE, target.peer("Y")!!.state)
    }

    @Test fun `blocked contact is disconnected after authenticating`() = runTest(dispatcher) {
        val a = node("A", "alice")
        val b = node("B", "bob")
        a.blocked += b.material.fingerprint
        a.manager.startScanning(); b.manager.startScanning(); settle()
        b.manager.connect("A"); settle()
        a.manager.accept("B"); settle()
        assertEquals(ConnectionState.FAILED, a.peer("B")!!.state)
        assertEquals("Blocked contact", a.peer("B")!!.failure)
        assertTrue(a.contacts.contacts.value.isEmpty())
    }
}
