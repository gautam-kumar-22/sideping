package app.sideping.core.status

import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.settings.UserStatus
import app.sideping.core.transport.ConnectionState
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.localMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StatusSyncTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()

    private inner class Node(val id: String, name: String) {
        val settings = FakeSettingsRepository()
        val material = localMaterial(name)
        val manager = PeerConnectionManager(radio.node(id), { material }, FakeContactRepository(), settings, PeerPolicy { true }, clock, dispatcher)
        val sync = StatusSync(manager, settings, PeerPolicy { true }, dispatcher).also { it.start() }
        val fp get() = material.fingerprint
    }

    private fun TestScope.settle() = runCurrent()

    private fun TestScope.connect(a: Node, b: Node) {
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect(b.id); settle()
        b.manager.accept(a.id); settle()
        check(a.manager.state.value.peers.single().state == ConnectionState.CONNECTED)
    }

    @Test fun `busy status reaches a contact on connect and when it changes`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        a.settings.setStatus(UserStatus.BUSY)
        connect(a, b)
        assertEquals(ContactStatus.BUSY, b.sync.statuses.value[a.fp])

        a.settings.setStatus(UserStatus.AVAILABLE); settle()
        assertEquals(ContactStatus.AVAILABLE, b.sync.statuses.value[a.fp])
    }

    @Test fun `invisible is shown to connected contacts as offline, and stops advertising`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        connect(a, b)
        a.settings.setStatus(UserStatus.INVISIBLE); settle()
        assertEquals(ContactStatus.INVISIBLE, b.sync.statuses.value[a.fp])
        assertEquals(setOf(a.fp), b.sync.invisible.first())
        assertFalse(a.manager.state.value.advertising)

        a.settings.setStatus(UserStatus.AVAILABLE); settle()
        assertTrue(b.sync.invisible.first().isEmpty())
    }

    @Test fun `status is forgotten when the contact disconnects`() = runTest(dispatcher) {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        a.settings.setStatus(UserStatus.BUSY)
        connect(a, b)
        a.manager.disconnect("B"); settle()
        assertNull(b.sync.statuses.value[a.fp])
        assertTrue(b.sync.statuses.value.isEmpty())
    }
}
