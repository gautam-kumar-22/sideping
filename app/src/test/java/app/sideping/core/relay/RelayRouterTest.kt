package app.sideping.core.relay

import com.google.protobuf.ByteString
import app.sideping.core.networking.EndToEndCrypto
import app.sideping.core.networking.InboundMessage
import app.sideping.core.networking.RoutingId
import app.sideping.core.networking.SecureChannel
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.PeerInfo
import app.sideping.core.protocol.proto.RelayPacket
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.InMemoryRelayStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Router rules in isolation: a scripted channel and a fake crypto layer. */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayRouterTest {
    private val dispatcher = StandardTestDispatcher()
    private val clock = FakeClock()
    private val store = InMemoryRelayStore()
    private val settings = FakeSettingsRepository()

    private class Sent(val to: String, val message: AppMessage)

    private val channel = object : SecureChannel {
        val connected = MutableStateFlow<Set<String>>(emptySet())
        val incoming = MutableSharedFlow<InboundMessage>(extraBufferCapacity = 64)
        val sent = mutableListOf<Sent>()
        override val connectedPeers = connected
        override val inbound = incoming
        override suspend fun send(fingerprint: String, plaintext: ByteArray): Boolean {
            if (fingerprint !in connected.value) return false
            sent += Sent(fingerprint, AppMessage.parseFrom(plaintext))
            return true
        }
    }

    private val crypto = object : EndToEndCrypto {
        override suspend fun localRoutingId() = RoutingId.of("ME")
        override suspend fun encryptFor(fingerprint: String, plaintext: ByteArray) = plaintext
        override suspend fun decryptFromAny(ciphertext: ByteArray, candidates: Collection<String>) =
            InboundMessage("SENDER", ciphertext)
    }

    private val router = RelayRouter(channel, crypto, store, FakeContactRepository(), settings, clock, dispatcher)

    private fun TestScope.setUp(relay: Boolean = true, vararg peers: String) {
        if (relay) TestScope(dispatcher).runTest { settings.setRelayEnabled(true) }
        router.start()
        runCurrent()
        channel.connected.value = peers.toSet()
        runCurrent()
    }

    private fun TestScope.receive(from: String, message: AppMessage) {
        channel.incoming.tryEmit(InboundMessage(from, message.toByteArray()))
        runCurrent()
    }

    private fun peerInfo(relay: Boolean) = AppMessage.newBuilder().setPeerInfo(PeerInfo.newBuilder().setRelayEnabled(relay)).build()

    private fun packet(
        dest: String = "C",
        hop: Int = 1,
        limit: Int = 3,
        expiresAt: Long = clock.now + 60_000,
        id: ByteArray = Random.nextBytes(16),
        size: Int = 100,
    ) = AppMessage.newBuilder().setRelay(
        RelayPacket.newBuilder()
            .setPacketId(ByteString.copyFrom(id))
            .setDestination(ByteString.copyFrom(RoutingId.of(dest)))
            .setExpiresAt(expiresAt)
            .setHopCount(hop)
            .setHopLimit(limit)
            .setCiphertext(ByteString.copyFrom(ByteArray(size) { 7 })),
    ).build()

    private fun relayed() = channel.sent.filter { it.message.hasRelay() }

    @Test fun `announces relay capability to new neighbours`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        val info = channel.sent.single { it.message.hasPeerInfo() }
        assertEquals("A", info.to)
        assertTrue(info.message.peerInfo.relayEnabled)
    }

    @Test fun `carries a packet and hands it to the destination when it connects`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        receive("A", packet(dest = "C"))
        assertEquals(1, store.foreign().size)
        assertTrue(relayed().isEmpty())

        channel.connected.value = setOf("A", "C"); runCurrent()
        val delivered = relayed().single()
        assertEquals("C", delivered.to)
        assertTrue("copy deleted after hand-off", store.foreign().isEmpty())
    }

    @Test fun `refuses packets for others when relay is off`() = runTest(dispatcher) {
        setUp(relay = false, "A")
        receive("A", packet())
        assertTrue(store.foreign().isEmpty())
    }

    @Test fun `turning relay off deletes carried packets and tells neighbours`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        receive("A", packet())
        settings.setRelayEnabled(false); runCurrent()
        assertTrue(store.foreign().isEmpty())
        assertFalse(channel.sent.last { it.message.hasPeerInfo() }.message.peerInfo.relayEnabled)
    }

    @Test fun `duplicate packet ids are ignored`() = runTest(dispatcher) {
        setUp(relay = true, "A", "B")
        val id = Random.nextBytes(16)
        receive("A", packet(id = id))
        receive("B", packet(id = id))
        assertEquals(1, store.foreign().size)
    }

    @Test fun `invalid packets are rejected`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        receive("A", packet(expiresAt = clock.now - 1))
        receive("A", packet(hop = 4, limit = 3))
        receive("A", packet(limit = RelayRouter.MAX_HOP_LIMIT + 1))
        receive("A", packet(id = ByteArray(3)))
        receive("A", packet(size = RelayRouter.MAX_CIPHERTEXT_BYTES + 1))
        receive("A", packet(size = 0))
        assertTrue(store.foreign().isEmpty())
    }

    @Test fun `expiry is clamped to the relay's maximum`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        receive("A", packet(expiresAt = clock.now + 365L * 24 * 3600 * 1000))
        assertEquals(clock.now + RelayRouter.MAX_TTL_MS, store.foreign().single().expiresAt)
    }

    @Test fun `per-neighbour quota is enforced`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        repeat(RelayRouter.MAX_PER_NEIGHBOUR + 5) { i -> receive("A", packet(dest = "D$i")) }
        assertEquals(RelayRouter.MAX_PER_NEIGHBOUR, store.foreign().size)
    }

    @Test fun `per-destination quota is enforced`() = runTest(dispatcher) {
        setUp(relay = true, "A", "B")
        repeat(RelayRouter.MAX_PER_DESTINATION + 5) { i -> receive(if (i % 2 == 0) "A" else "B", packet(dest = "C")) }
        assertEquals(RelayRouter.MAX_PER_DESTINATION, store.foreign().size)
    }

    @Test fun `spreads limited copies to relays, never back to the source, with hop+1`() = runTest(dispatcher) {
        setUp(relay = true, "A", "R1", "R2", "R3")
        listOf("A", "R1", "R2", "R3").forEach { receive(it, peerInfo(true)) }
        receive("A", packet(dest = "C", hop = 1))
        val copies = relayed()
        assertEquals(RelayRouter.RELAY_COPIES, copies.size)
        assertTrue(copies.none { it.to == "A" })
        assertTrue(copies.all { it.message.relay.hopCount == 2 })
    }

    @Test fun `packets at the hop limit are not forwarded to other relays`() = runTest(dispatcher) {
        setUp(relay = true, "A", "R1")
        receive("R1", peerInfo(true))
        receive("A", packet(dest = "C", hop = 3, limit = 3))
        assertTrue(relayed().isEmpty())
        channel.connected.value = setOf("A", "R1", "C"); runCurrent()
        assertEquals("but still delivered to the destination", "C", relayed().single().to)
    }

    @Test fun `does not forward to neighbours that have relay off`() = runTest(dispatcher) {
        setUp(relay = true, "A", "R1")
        receive("R1", peerInfo(false))
        receive("A", packet(dest = "C"))
        assertTrue(relayed().isEmpty())
    }

    @Test fun `packet addressed to this phone is decrypted and surfaced once`() = runTest(dispatcher) {
        setUp(relay = false, "A")
        val got = mutableListOf<InboundMessage>()
        backgroundScope.launchCollect(got)
        runCurrent()
        val id = Random.nextBytes(16)
        receive("A", packet(dest = "ME", id = id))
        receive("A", packet(dest = "ME", id = id))
        assertEquals(1, got.size)
        assertTrue("never stored as a relay packet", store.packets.value.isEmpty())
    }

    @Test fun `originated packets go to relays and report the message as relayed`() = runTest(dispatcher) {
        setUp(relay = false, "R1")
        receive("R1", peerInfo(true))
        val ids = mutableListOf<String>()
        backgroundScope.launchRelayed(ids)
        runCurrent()
        assertTrue(router.originate("C", byteArrayOf(1, 2, 3), "msg-1"))
        runCurrent()
        assertEquals(1, relayed().single().message.relay.hopCount)
        assertEquals(listOf("msg-1"), ids)
    }

    @Test fun `expired packets are dropped`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        receive("A", packet(expiresAt = clock.now + 1_000))
        clock.now += 2_000
        channel.connected.value = setOf("A", "C"); runCurrent()
        assertTrue(relayed().isEmpty())
        assertTrue(store.packets.value.isEmpty())
    }

    @Test fun `paused relay refuses new packets, keeps carried ones and still hands off to the destination`() = runTest(dispatcher) {
        setUp(relay = true, "A", "R1")
        receive("R1", peerInfo(true))
        receive("A", packet(dest = "C"))
        val spread = relayed().size
        settings.setRelayPaused(true); runCurrent()
        assertFalse("announced as not relaying", channel.sent.last { it.message.hasPeerInfo() }.message.peerInfo.relayEnabled)

        receive("A", packet(dest = "D"))
        assertEquals("new packets refused", 1, store.foreign().size)

        channel.connected.value = setOf("A", "R1", "R2"); runCurrent()
        receive("R2", peerInfo(true))
        assertEquals("no spreading while paused", spread, relayed().size)

        channel.connected.value = setOf("A", "R1", "R2", "C"); runCurrent()
        assertEquals("C", relayed().last().to)
    }

    @Test fun `low battery pauses relaying like the user pause`() = runTest(dispatcher) {
        setUp(relay = true, "A")
        router.setPowerPaused(true); runCurrent()
        receive("A", packet())
        assertTrue(store.foreign().isEmpty())
        router.setPowerPaused(false); runCurrent()
        receive("A", packet())
        assertEquals(1, store.foreign().size)
    }

    @Test fun `neighbours flow reflects peer relay announcements`() = runTest(dispatcher) {
        setUp(relay = false, "A", "B")
        receive("A", peerInfo(true))
        receive("B", peerInfo(false))
        assertEquals(mapOf("A" to true, "B" to false), router.neighbours.value)
        channel.connected.value = setOf("A"); runCurrent()
        assertEquals(mapOf("A" to true), router.neighbours.value)
    }

    private fun CoroutineScope.launchCollect(into: MutableList<InboundMessage>) =
        launch(dispatcher) { router.delivered.collect { into += it } }

    private fun CoroutineScope.launchRelayed(into: MutableList<String>) =
        launch(dispatcher) { router.relayedMessageIds.collect { into += it } }
}
