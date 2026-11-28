package app.sideping.core.sos

import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.SosAlert
import app.sideping.core.relay.RelayRouter
import app.sideping.core.transport.ConnectionState
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.InMemoryRelayStore
import app.sideping.testing.InMemorySosStore
import app.sideping.testing.localMaterial
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class SosMessagingTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()

    private inner class Node(val id: String, val name: String, relay: Boolean = false) {
        val transport = radio.node(id)
        val settings = FakeSettingsRepository()
        val material = localMaterial(name)
        val contacts = FakeContactRepository()
        val blocked = mutableSetOf<String>()
        val policy = PeerPolicy { it !in blocked }
        val manager = PeerConnectionManager(transport, { material }, contacts, settings, policy, clock, dispatcher)
        val router = RelayRouter(manager, manager, InMemoryRelayStore(), contacts, settings, clock, dispatcher)
        val store = InMemorySosStore()
        private val identity = object : IdentityRepository {
            override fun observeLocalIdentity(): Flow<LocalIdentity?> = flowOf(LocalIdentity("u-$id", name, name, material.fingerprint))
            override suspend fun createLocalIdentity(username: String) = error("unused")
        }
        val sos = SosMessaging(manager, router, store, contacts, identity, policy, clock, dispatcher)
        val fp get() = material.fingerprint

        init {
            TestScope(dispatcher).runTest {
                settings.setDiscoverable(true)
                settings.setRelayEnabled(relay)
            }
            router.start()
            sos.start()
        }
    }

    private fun TestScope.settle() = runCurrent()

    private fun TestScope.nodes(vararg n: Pair<String, Boolean>) =
        n.map { Node(it.first.uppercase(), it.first, it.second) }.also { l -> l.forEach { it.manager.startScanning() }; settle() }

    private fun TestScope.connect(a: Node, b: Node) {
        a.manager.connect(b.id); settle()
        b.manager.accept(a.id); settle()
        check(a.manager.state.value.peers.first { it.peerId == b.id }.state == ConnectionState.CONNECTED)
    }

    private val here = SosLocation(51.5007, -0.1246, 12f)

    @Test fun `SOS with location reaches connected contacts and each confirms`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice" to false, "bob" to false, "carol" to false)
        connect(a, b); connect(a, c)
        val r = a.sos.send("Hurt my ankle", here, listOf(b.fp, c.fp)) as SosMessaging.Result.Sent
        settle()
        val got = b.store.incoming().single()
        assertEquals("Hurt my ankle", got.alert.note)
        assertEquals(51.5007, got.alert.latitude, 1e-9)
        assertEquals(a.fp, got.sender)
        assertEquals(DeliveryState.DELIVERED, a.store.state(r.id, b.fp))
        assertEquals(DeliveryState.DELIVERED, a.store.state(r.id, c.fp))
    }

    @Test fun `location is absent unless provided`() = runTest(dispatcher) {
        val (a, b) = nodes("alice" to false, "bob" to false)
        connect(a, b)
        a.sos.send("", null, listOf(b.fp)); settle()
        assertEquals(false, b.store.incoming().single().alert.hasLocation)
    }

    @Test fun `SOS travels through a relay to a contact met before`() = runTest(dispatcher) {
        val (a, b, r) = nodes("alice" to false, "bob" to false, "relay" to true)
        connect(a, b); a.manager.disconnect(b.id); settle()
        connect(a, r)
        val sent = a.sos.send("help", null, listOf(b.fp)) as SosMessaging.Result.Sent
        settle()
        assertEquals(DeliveryState.RELAYED, a.store.state(sent.id, b.fp))
        connect(b, r)
        assertEquals("help", b.store.incoming().single().alert.note)
        assertEquals(DeliveryState.DELIVERED, a.store.state(sent.id, b.fp))
    }

    @Test fun `SOS waits for a contact who is away, then sends on reconnect`() = runTest(dispatcher) {
        val (a, b) = nodes("alice" to false, "bob" to false)
        connect(a, b); a.manager.disconnect(b.id); settle()
        val sent = a.sos.send("help", null, listOf(b.fp)) as SosMessaging.Result.Sent
        settle()
        assertEquals(DeliveryState.QUEUED, a.store.state(sent.id, b.fp))
        connect(a, b)
        assertNotNull(b.store.get(sent.id))
    }

    @Test fun `I'm safe cancels for everyone, including those reached later`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice" to false, "bob" to false, "carol" to false)
        connect(a, b); connect(a, c); a.manager.disconnect(c.id); settle()
        val sent = a.sos.send("help", null, listOf(b.fp, c.fp)) as SosMessaging.Result.Sent
        settle()
        a.sos.cancel(); settle()
        assertNotNull(b.store.incoming().single().cancelledAt)
        assertNull(a.store.activeOutgoing())

        connect(a, c)
        val atCarol = c.store.get(sent.id)!!
        assertTrue("carol only ever sees the cancelled state", atCarol.alert.cancelled)
    }

    @Test fun `one active alert at a time and recipients must be contacts`() = runTest(dispatcher) {
        val (a, b) = nodes("alice" to false, "bob" to false)
        assertEquals(SosMessaging.Result.NoRecipients, a.sos.send("x", null, listOf(b.fp)))
        connect(a, b)
        assertTrue(a.sos.send("x", null, listOf(b.fp)) is SosMessaging.Result.Sent)
        assertEquals(SosMessaging.Result.AlreadyActive, a.sos.send("again", null, listOf(b.fp)))
        assertEquals(SosMessaging.Result.NoteTooLong, a.sos.send("x".repeat(SosMessaging.MAX_NOTE_CHARS + 1), null, listOf(b.fp)))
    }

    @Test fun `blocked contact's SOS is dropped`() = runTest(dispatcher) {
        val (a, b) = nodes("alice" to false, "bob" to false)
        connect(a, b)
        b.blocked += a.fp
        a.sos.send("help", null, listOf(b.fp)); settle()
        assertTrue(b.store.incoming().isEmpty())
    }

    @Test fun `alerts per sender are rate limited`() = runTest(dispatcher) {
        val (a, b) = nodes("alice" to false, "bob" to false)
        connect(a, b)
        repeat(SosMessaging.MAX_PER_SENDER_PER_HOUR + 2) {
            a.sos.send("help $it", null, listOf(b.fp)); settle()
            a.sos.cancel(); settle()
        }
        assertEquals(SosMessaging.MAX_PER_SENDER_PER_HOUR, b.store.incoming().size)
        clock.now += 61 * 60_000
        a.sos.send("later", null, listOf(b.fp)); settle()
        assertEquals(SosMessaging.MAX_PER_SENDER_PER_HOUR + 1, b.store.incoming().size)
    }

    @Test fun `invalid alerts are rejected`() = runTest(dispatcher) {
        val (a, b) = nodes("alice" to false, "bob" to false)
        connect(a, b)
        suspend fun send(alert: SosAlert) = a.manager.send(b.fp, AppMessage.newBuilder().setSos(alert).build().toByteArray())
        val base = SosAlert.newBuilder().setAlertId(UUID.randomUUID().toString()).setSentAt(1)
        send(base.clone().setAlertId("nope").build())
        send(base.clone().setAlertId(UUID.randomUUID().toString()).setHasLocation(true).setLatitude(123.0).build())
        send(base.clone().setAlertId(UUID.randomUUID().toString()).setHasLocation(true).setLongitude(Double.NaN).build())
        send(base.clone().setAlertId(UUID.randomUUID().toString()).setNote("x".repeat(SosMessaging.MAX_NOTE_CHARS + 1)).build())
        settle()
        assertTrue(b.store.incoming().isEmpty())
    }

    @Test fun `someone else can't cancel your alert`() = runTest(dispatcher) {
        val (a, b, m) = nodes("alice" to false, "bob" to false, "mallory" to false)
        connect(a, b); connect(m, b)
        val sent = a.sos.send("help", null, listOf(b.fp)) as SosMessaging.Result.Sent
        settle()
        val forged = AppMessage.newBuilder().setSos(SosAlert.newBuilder().setAlertId(sent.id).setCancelled(true)).build().toByteArray()
        m.manager.send(b.fp, forged); settle()
        assertNull(b.store.incoming().single().cancelledAt)
    }
}
