package app.sideping.core.presence

import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.transport.ConnectionState
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.InMemoryMessageStore
import app.sideping.testing.InMemoryPresenceStore
import app.sideping.testing.localMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PresenceSyncTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()

    private inner class Node(val id: String, name: String) {
        val material = localMaterial(name)
        val store = InMemoryPresenceStore()
        val registry = PresenceRegistry(store)
        val messages = InMemoryMessageStore()
        val policy = PeerPolicy { !messages.isBlocked(it) }
        val manager = PeerConnectionManager(
            radio.node(id), { material }, FakeContactRepository(), FakeSettingsRepository(), policy, clock, dispatcher, registry,
        )
        val sync = PresenceSync(manager, registry, policy, messages, dispatcher).also { it.start() }
        val fp get() = material.fingerprint
    }

    private fun TestScope.settle() = runCurrent()

    private suspend fun Node.recognises(other: Node): Boolean {
        val epoch = PresenceTags.epochOf(clock.now)
        return registry.identify(other.registry.ownTag(epoch), clock.now) == other.fp
    }

    private fun TestScope.connectManually(a: Node, b: Node) {
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect(b.id); settle()
        b.manager.accept(a.id); settle()
        check(a.manager.state.value.peers.first { it.peerId == b.id }.state == ConnectionState.CONNECTED)
    }

    @Test fun `connected contacts exchange presence secrets`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        connectManually(a, b)
        assertEquals(true, a.recognises(b))
        assertEquals(true, b.recognises(a))
        a.manager.stopScanning(); b.manager.stopScanning(); settle()
    }

    @Test fun `blocking forgets their secret and rotates ours so they can't recognise us`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        connectManually(a, b)
        val epoch = PresenceTags.epochOf(clock.now)
        val oldTag = a.registry.ownTag(epoch)

        a.messages.setBlocked(b.fp, true, clock.now); settle()

        assertEquals(false, a.recognises(b))
        assertEquals(false, oldTag.contentEquals(a.registry.ownTag(epoch)))
        assertNull("bob still has only the old secret", b.registry.identify(a.registry.ownTag(epoch), clock.now))
        a.manager.stopScanning(); b.manager.stopScanning(); settle()
    }
}
