package app.sideping.core.location

import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.relay.RelayRouter
import app.sideping.core.sos.SosLocation
import app.sideping.core.transport.ConnectionState
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeLocationProvider
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.InMemoryLocationShareStore
import app.sideping.testing.InMemoryRelayStore
import app.sideping.testing.localMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocationSharingTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()
    private val hour = 60 * 60_000L

    private inner class Node(val id: String, name: String) {
        val settings = FakeSettingsRepository()
        val material = localMaterial(name)
        val contacts = FakeContactRepository()
        val blocked = mutableSetOf<String>()
        val policy = PeerPolicy { it !in blocked }
        val manager = PeerConnectionManager(radio.node(id), { material }, contacts, settings, policy, clock, dispatcher)
        val router = RelayRouter(manager, manager, InMemoryRelayStore(), contacts, settings, clock, dispatcher)
        val store = InMemoryLocationShareStore()
        val gps = FakeLocationProvider()
        val visible = MutableStateFlow(true)
        val sharing = LocationSharing(manager, router, store, contacts, policy, gps, visible, clock, dispatcher)
        val fp get() = material.fingerprint

        init {
            router.start()
            sharing.start()
        }
    }

    private fun TestScope.settle() = runCurrent()

    private fun TestScope.pair(): Pair<Node, Node> {
        val a = Node("A", "alice")
        val b = Node("B", "bob")
        a.manager.startScanning(); b.manager.startScanning(); settle()
        a.manager.connect("B"); settle()
        b.manager.accept("A"); settle()
        check(a.manager.state.value.peers.single().state == ConnectionState.CONNECTED)
        return a to b
    }

    @Test fun `shared location reaches a connected contact with its expiry`() = runTest(dispatcher) {
        val (a, b) = pair()
        assertEquals(LocationSharing.Result.Started, a.sharing.startSharing(listOf(b.fp), hour))
        settle()
        val got = b.store.incoming(a.fp)
        assertNotNull(got)
        assertEquals(SosLocation(51.5007, -0.1246, 10f), got!!.location)
        assertEquals(clock.now + hour, got.expiresAt)
        a.sharing.stopSharing(); settle()
    }

    @Test fun `the contact is told once when a share starts, not on every update`() = runTest(dispatcher) {
        val (a, b) = pair()
        val started = mutableListOf<StartedShare>()
        val stopped = mutableListOf<String>()
        val jobs = listOf(
            backgroundScope.launch { b.sharing.sharesStarted.collect { started += it } },
            backgroundScope.launch { b.sharing.sharesStopped.collect { stopped += it } },
        )
        settle()
        a.sharing.startSharing(listOf(b.fp), hour); settle()
        clock.now += LocationSharing.UPDATE_INTERVAL_MS
        advanceTimeBy(LocationSharing.UPDATE_INTERVAL_MS + 1); settle()
        assertEquals(listOf(StartedShare(a.fp, started.first().until)), started)
        assertEquals(a.fp, started.single().sender)

        a.sharing.stopSharing(); settle()
        assertEquals(listOf(a.fp), stopped)
        jobs.forEach { it.cancel() }
    }

    @Test fun `stopping removes it on the contact's phone`() = runTest(dispatcher) {
        val (a, b) = pair()
        a.sharing.startSharing(listOf(b.fp), hour); settle()
        a.sharing.stopSharing(); settle()
        assertNull(b.store.incoming(a.fp))
        assertNull(a.store.outgoing())
    }

    @Test fun `only contacts can be chosen, and duration is bounded`() = runTest(dispatcher) {
        val (a, _) = pair()
        assertEquals(LocationSharing.Result.NoRecipients, a.sharing.startSharing(listOf("NOT-A-CONTACT"), hour))
        assertEquals(LocationSharing.Result.BadDuration, a.sharing.startSharing(listOf("x"), 9 * hour))
    }

    @Test fun `blocked sender's location is ignored`() = runTest(dispatcher) {
        val (a, b) = pair()
        b.blocked += a.fp
        a.sharing.startSharing(listOf(b.fp), hour); settle()
        assertNull(b.store.incoming(a.fp))
        a.sharing.stopSharing(); settle()
    }

    @Test fun `no location is read or sent while SidePing is in the background`() = runTest(dispatcher) {
        val (a, b) = pair()
        a.visible.value = false
        a.sharing.startSharing(listOf(b.fp), hour); settle()
        assertEquals(0, a.gps.calls)
        assertNull(b.store.incoming(a.fp))

        a.visible.value = true; settle()
        assertEquals(1, a.gps.calls)
        assertNotNull(b.store.incoming(a.fp))
        a.sharing.stopSharing(); settle()
    }

    @Test fun `updates follow while open, and the share ends by itself when it expires`() = runTest(dispatcher) {
        val (a, b) = pair()
        a.sharing.startSharing(listOf(b.fp), 15 * 60_000L); settle()
        a.gps.fix = SosLocation(51.51, -0.12, 5f)
        clock.now += LocationSharing.UPDATE_INTERVAL_MS
        advanceTimeBy(LocationSharing.UPDATE_INTERVAL_MS + 1); settle()
        assertEquals(51.51, b.store.incoming(a.fp)!!.location!!.latitude, 1e-9)

        clock.now += 15 * 60_000L
        advanceTimeBy(LocationSharing.UPDATE_INTERVAL_MS + 1); settle()
        assertNull(a.store.outgoing())
        assertNull("receiver got the stop", b.store.incoming(a.fp))
    }

    @Test fun `without a fix the share starts but shows no position`() = runTest(dispatcher) {
        val (a, b) = pair()
        a.gps.fix = null
        a.sharing.startSharing(listOf(b.fp), hour); settle()
        val got = b.store.incoming(a.fp)!!
        assertNull(got.location)
        assertTrue(got.expiresAt > clock.now)
        a.sharing.stopSharing(); settle()
    }
}
