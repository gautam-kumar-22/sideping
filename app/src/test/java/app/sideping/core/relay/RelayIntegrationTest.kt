package app.sideping.core.relay

import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.messaging.MessagingEngine
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.transport.ConnectionState
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeImageCodec
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.InMemoryMessageStore
import app.sideping.testing.InMemoryRelayStore
import app.sideping.testing.localMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Three or more full stacks over the fake radio with real libsignal: A reaches C through
 * relays after A and C met once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayIntegrationTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()

    private inner class Node(val id: String, name: String, relay: Boolean = false) {
        val transport = radio.node(id)
        val settings = FakeSettingsRepository()
        val material = localMaterial(name)
        val contacts = FakeContactRepository()
        val policy = PeerPolicy { true }
        val manager = PeerConnectionManager(transport, { material }, contacts, settings, policy, clock, dispatcher)
        val messages = InMemoryMessageStore()
        val relayStore = InMemoryRelayStore()
        val router = RelayRouter(manager, manager, relayStore, contacts, settings, clock, dispatcher)
        private val identity = object : IdentityRepository {
            override fun observeLocalIdentity(): Flow<LocalIdentity?> = flowOf(LocalIdentity("u-$id", name, name, material.fingerprint))
            override suspend fun createLocalIdentity(username: String) = error("unused")
        }
        val engine = MessagingEngine(manager, router, messages, FakeImageCodec(), identity, settings, clock, dispatcher)
        val fp get() = material.fingerprint

        init {
            TestScope(dispatcher).runTest {
                settings.setDiscoverable(true)
                settings.setRelayEnabled(relay)
            }
            router.start()
            engine.start()
        }
    }

    private fun TestScope.settle() = runCurrent()

    private fun TestScope.scanAll(vararg nodes: Node) {
        nodes.forEach { it.manager.startScanning() }
        settle()
    }

    private fun TestScope.connect(a: Node, b: Node) {
        a.manager.connect(b.id); settle()
        b.manager.accept(a.id); settle()
        check(a.manager.state.value.peers.first { it.peerId == b.id }.state == ConnectionState.CONNECTED) { "${a.id}-${b.id} not connected" }
    }

    private fun TestScope.disconnect(a: Node, b: Node) {
        a.manager.disconnect(b.id); settle()
    }

    /** A and C meet once (creating sessions), then part. */
    private fun TestScope.meetAndPart(a: Node, c: Node) {
        connect(a, c)
        disconnect(a, c)
    }

    @Test fun `message reaches C through relay B, and the receipt comes back`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob", relay = true)
        val c = Node("C", "carol")
        scanAll(a, b, c)
        meetAndPart(a, c)

        connect(a, b)
        a.engine.send(c.fp, "via bob"); settle()
        assertEquals(DeliveryState.RELAYED, a.messages.messages(c.fp).single().state)
        assertEquals(1, b.relayStore.foreign().size)
        assertTrue("bob has no copy of the text", b.messages.rows.value.isEmpty())

        connect(c, b)
        val got = c.messages.messages(a.fp).single()
        assertEquals("via bob", got.body)
        assertEquals("carol's receipt travels back through bob", DeliveryState.DELIVERED, a.messages.messages(c.fp).single().state)
        assertTrue(b.relayStore.foreign().isEmpty())
    }

    @Test fun `relay cannot read the packet`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob", relay = true)
        val c = Node("C", "carol")
        scanAll(a, b, c)
        meetAndPart(a, c)
        connect(a, b)
        a.engine.send(c.fp, "top secret"); settle()

        val carried = b.relayStore.foreign().single()
        assertFalse(String(carried.ciphertext, Charsets.ISO_8859_1).contains("top secret"))
        // Bob has no session with alice-as-sender for this packet's encryption, so even trying fails.
        assertEquals(null, b.manager.decryptFromAny(carried.ciphertext, listOf(a.fp, c.fp)))
    }

    @Test fun `tampered packet is rejected by the recipient`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob", relay = true)
        val c = Node("C", "carol")
        scanAll(a, b, c)
        meetAndPart(a, c)
        connect(a, b)
        a.engine.send(c.fp, "don't touch"); settle()

        val original = b.relayStore.foreign().single()
        val tampered = original.ciphertext.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        // Replace (not update in place): entities compare equal by id, which StateFlow would ignore.
        b.relayStore.delete(original.packetId)
        b.relayStore.insert(original.copy(ciphertext = tampered))
        check(b.relayStore.foreign().single().ciphertext.contentEquals(tampered))

        connect(c, b)
        assertTrue(c.messages.messages(a.fp).isEmpty())
        assertEquals(DeliveryState.RELAYED, a.messages.messages(c.fp).single().state)
    }

    @Test fun `relay with relaying off carries nothing`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob", relay = false)
        val c = Node("C", "carol")
        scanAll(a, b, c)
        meetAndPart(a, c)
        connect(a, b)
        a.engine.send(c.fp, "hello"); settle()
        assertEquals(DeliveryState.QUEUED, a.messages.messages(c.fp).single().state)
        assertTrue(b.relayStore.packets.value.isEmpty())
    }

    @Test fun `copies via two relays are delivered once`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b1 = Node("B1", "bob", relay = true)
        val b2 = Node("B2", "bea", relay = true)
        val c = Node("C", "carol")
        scanAll(a, b1, b2, c)
        meetAndPart(a, c)
        connect(a, b1); connect(a, b2)
        a.engine.send(c.fp, "once please"); settle()
        assertEquals(1, b1.relayStore.foreign().size)
        assertEquals(1, b2.relayStore.foreign().size)

        connect(c, b1)
        connect(c, b2)
        assertEquals(1, c.messages.messages(a.fp).size)
    }

    @Test fun `two-hop relay chain delivers`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob", relay = true)
        val d = Node("D", "dan", relay = true)
        val c = Node("C", "carol")
        scanAll(a, b, d, c)
        meetAndPart(a, c)
        connect(a, b)
        a.engine.send(c.fp, "far away"); settle()
        disconnect(a, b)

        connect(b, d) // bob passes a copy to dan
        assertEquals(1, d.relayStore.foreign().size)
        disconnect(b, d)

        connect(c, d)
        assertEquals("far away", c.messages.messages(a.fp).single().body)
    }

    @Test fun `cannot relay to someone never met`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob", relay = true)
        val c = Node("C", "carol")
        scanAll(a, b, c)
        connect(a, b)
        a.engine.send(c.fp, "who are you"); settle()
        assertEquals(DeliveryState.QUEUED, a.messages.messages(c.fp).single().state)
        assertTrue(b.relayStore.packets.value.isEmpty())
    }
}
