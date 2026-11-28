package app.sideping.core.messaging

import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.media.MediaLimits
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.relay.RelayRouter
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two full stacks (manager + engine) over the fake radio, with real libsignal sessions. */
@OptIn(ExperimentalCoroutinesApi::class)
class MessagingEngineTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()

    private inner class Node(val id: String, name: String) {
        val transport = radio.node(id)
        val settings = FakeSettingsRepository()
        val material = localMaterial(name)
        val contacts = FakeContactRepository()
        val policy = PeerPolicy { true }
        val manager = PeerConnectionManager(transport, { material }, contacts, settings, policy, clock, dispatcher)
        val store = InMemoryMessageStore()
        val relayStore = InMemoryRelayStore()
        val router = RelayRouter(manager, manager, relayStore, contacts, settings, clock, dispatcher).also { it.start() }
        private val identity = object : IdentityRepository {
            override fun observeLocalIdentity(): Flow<LocalIdentity?> =
                flowOf(LocalIdentity("u-$id", name, name, material.fingerprint))
            override suspend fun createLocalIdentity(username: String) = error("unused")
        }
        val engine = MessagingEngine(manager, router, store, FakeImageCodec(), identity, settings, clock, dispatcher).also { it.start() }
        val fp get() = material.fingerprint
    }

    private fun TestScope.settle() = runCurrent()

    private fun TestScope.pair(): Pair<Node, Node> {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        TestScope(dispatcher).runTest { b.settings.setDiscoverable(true) }
        a.manager.startScanning(); b.manager.startScanning(); settle()
        return a to b
    }

    private fun TestScope.connect(a: Node, b: Node) {
        a.manager.connect(b.id); settle()
        b.manager.accept(a.id); settle()
        check(a.manager.state.value.peers.first { it.peerId == b.id }.state == ConnectionState.CONNECTED)
    }

    @Test fun `message to a connected peer is delivered and confirmed`() = runTest(dispatcher) {
        val (a, b) = pair()
        connect(a, b)
        a.engine.send(b.fp, "hello bob"); settle()

        val received = b.store.messages(a.fp).single()
        assertEquals("hello bob", received.body)
        assertEquals(DeliveryState.DELIVERED, a.store.messages(b.fp).single().state)
    }

    @Test fun `message written while apart waits, then sends on reconnect`() = runTest(dispatcher) {
        val (a, b) = pair()
        a.engine.send(b.fp, "see you later"); settle()
        assertEquals(DeliveryState.QUEUED, a.store.messages(b.fp).single().state)
        assertTrue(b.store.messages(a.fp).isEmpty())

        connect(a, b)
        assertEquals("see you later", b.store.messages(a.fp).single().body)
        assertEquals(DeliveryState.DELIVERED, a.store.messages(b.fp).single().state)
    }

    @Test fun `lost receipt leads to a resend that is deduplicated`() = runTest(dispatcher) {
        val (a, b) = pair()
        connect(a, b)
        b.transport.outgoingFilter = { null } // bob's receipts never arrive
        a.engine.send(b.fp, "hi"); settle()
        assertEquals(DeliveryState.SENT_TO_PEER, a.store.messages(b.fp).single().state)

        b.transport.outgoingFilter = { it }
        a.manager.disconnect(b.id); settle()
        connect(a, b)

        assertEquals(1, b.store.messages(a.fp).size)
        assertEquals(DeliveryState.DELIVERED, a.store.messages(b.fp).single().state)
    }

    @Test fun `read receipts are sent only when enabled`() = runTest(dispatcher) {
        val (a, b) = pair()
        connect(a, b)
        a.engine.send(b.fp, "one"); settle()
        b.engine.markRead(a.fp); settle()
        assertEquals(DeliveryState.DELIVERED, a.store.messages(b.fp).single().state)

        b.settings.setReadReceipts(true)
        a.engine.send(b.fp, "two"); settle()
        b.engine.markRead(a.fp); settle()
        assertEquals(DeliveryState.READ, a.store.messages(b.fp).last().state)
    }

    @Test fun `messages from a blocked contact are dropped`() = runTest(dispatcher) {
        val (a, b) = pair()
        connect(a, b)
        b.engine.setBlocked(a.fp, true)
        a.engine.send(b.fp, "let me in"); settle()
        assertTrue(b.store.messages(a.fp).isEmpty())
        assertEquals("no receipt for blocked", DeliveryState.SENT_TO_PEER, a.store.messages(b.fp).single().state)
        assertEquals(MessagingEngine.SendResult.Blocked, b.engine.send(a.fp, "x"))
    }

    @Test fun `old unconfirmed messages expire and are not resent`() = runTest(dispatcher) {
        val (a, b) = pair()
        a.engine.send(b.fp, "too late"); settle()
        clock.now += MessagingEngine.RETRY_WINDOW_MS + 1
        connect(a, b)
        assertEquals(DeliveryState.EXPIRED, a.store.messages(b.fp).single().state)
        assertTrue(b.store.messages(a.fp).isEmpty())
    }

    @Test fun `empty and oversized messages are refused`() = runTest(dispatcher) {
        val (a, b) = pair()
        assertEquals(MessagingEngine.SendResult.Empty, a.engine.send(b.fp, "   "))
        assertEquals(MessagingEngine.SendResult.TooLong, a.engine.send(b.fp, "x".repeat(MessagingEngine.MAX_TEXT_CHARS + 1)))
        assertTrue(a.store.messages(b.fp).isEmpty())
    }

    @Test fun `photo is sent in pieces, reassembled, sanitised and confirmed`() = runTest(dispatcher) {
        val (a, b) = pair()
        connect(a, b)
        val photo = FakeImageCodec.image(100 * 1024) // 5 pieces
        assertTrue(a.engine.sendImage(b.fp, photo) is MessagingEngine.SendResult.Accepted)
        advanceUntilIdle()

        val received = b.store.messages(a.fp).single()
        assertEquals(MessageKind.IMAGE, received.kind)
        val stored = b.store.images[received.id]!!
        assertEquals("JPG", String(stored, 0, 3))
        assertEquals(photo.size, stored.size)
        assertEquals(DeliveryState.DELIVERED, a.store.messages(b.fp).single().state)
    }

    @Test fun `photo waits while apart and is never relayed`() = runTest(dispatcher) {
        val (a, b) = pair()
        a.engine.sendImage(b.fp, FakeImageCodec.image(30_000)); advanceUntilIdle()
        assertEquals(DeliveryState.QUEUED, a.store.messages(b.fp).single().state)
        assertTrue(a.relayStore.packets.value.isEmpty())

        connect(a, b); advanceUntilIdle()
        assertEquals(MessageKind.IMAGE, b.store.messages(a.fp).single().kind)
        assertEquals(DeliveryState.DELIVERED, a.store.messages(b.fp).single().state)
    }

    @Test fun `non-image or oversized picks are refused`() = runTest(dispatcher) {
        val (a, b) = pair()
        assertEquals(MessagingEngine.SendResult.Invalid, a.engine.sendImage(b.fp, "not an image".toByteArray()))
        assertEquals(MessagingEngine.SendResult.Invalid, a.engine.sendImage(b.fp, FakeImageCodec.image(MediaLimits.PHOTO_MAX_BYTES + 1)))
        assertTrue(a.store.messages(b.fp).isEmpty())
    }
}
