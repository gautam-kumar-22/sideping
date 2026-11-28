package app.sideping.core.groups

import com.google.protobuf.ByteString
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.networking.PeerPolicy
import app.sideping.core.protocol.proto.AppMessage
import app.sideping.core.protocol.proto.GroupMessage
import app.sideping.core.protocol.proto.GroupUpdate
import app.sideping.core.relay.RelayRouter
import app.sideping.core.transport.ConnectionState
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeContactRepository
import app.sideping.testing.FakeRadio
import app.sideping.testing.FakeSettingsRepository
import app.sideping.testing.InMemoryGroupStore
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Full stacks over the fake radio with real libsignal sessions. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupMessagingTest {
    private val dispatcher = StandardTestDispatcher()
    private val radio = FakeRadio()
    private val clock = FakeClock()

    private inner class Node(val id: String, val name: String) {
        val transport = radio.node(id)
        val settings = FakeSettingsRepository()
        val material = localMaterial(name)
        val contacts = FakeContactRepository()
        val blocked = mutableSetOf<String>()
        val policy = PeerPolicy { it !in blocked }
        val manager = PeerConnectionManager(transport, { material }, contacts, settings, policy, clock, dispatcher)
        val router = RelayRouter(manager, manager, InMemoryRelayStore(), contacts, settings, clock, dispatcher)
        val store = InMemoryGroupStore()
        private val identity = object : IdentityRepository {
            override fun observeLocalIdentity(): Flow<LocalIdentity?> = flowOf(LocalIdentity("u-$id", name, name, material.fingerprint))
            override suspend fun createLocalIdentity(username: String) = error("unused")
        }
        val groups = GroupMessaging(manager, router, store, contacts, identity, policy, clock, dispatcher)
        val fp get() = material.fingerprint

        init {
            TestScope(dispatcher).runTest { settings.setDiscoverable(true) }
            router.start()
            groups.start()
        }
    }

    private fun TestScope.settle() = runCurrent()

    private fun TestScope.connect(a: Node, b: Node) {
        a.manager.connect(b.id); settle()
        b.manager.accept(a.id); settle()
        check(a.manager.state.value.peers.first { it.peerId == b.id }.state == ConnectionState.CONNECTED)
    }

    private fun TestScope.disconnect(a: Node, b: Node) { a.manager.disconnect(b.id); settle() }

    private fun TestScope.nodes(vararg names: String): List<Node> =
        names.map { Node(it.uppercase(), it) }.also { list -> list.forEach { it.manager.startScanning() }; settle() }

    private suspend fun TestScope.create(admin: Node, vararg members: Node): String {
        val r = admin.groups.createGroup("Hikers", members.map { it.fp })
        settle()
        return (r as GroupMessaging.Result.Ok).id
    }

    @Test fun `admin creates a group and every member sees it`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice", "bob", "carol")
        connect(a, b); connect(a, c)
        val id = create(a, b, c)
        listOf(a, b, c).forEach { n ->
            val g = n.store.get(id)!!
            assertEquals("Hikers", g.name)
            assertEquals(setOf(a.fp, b.fp, c.fp), g.members.map { it.fingerprint }.toSet())
            assertEquals(a.fp, g.adminId)
        }
    }

    @Test fun `message fans out to members and each confirms separately`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice", "bob", "carol")
        connect(a, b); connect(a, c); connect(b, c)
        val id = create(a, b, c)
        val r = b.groups.sendText(id, "hello group") as GroupMessaging.Result.Ok
        settle()
        assertEquals("hello group", a.store.texts(id).single().m.body)
        assertEquals("hello group", c.store.texts(id).single().m.body)
        assertEquals(b.fp, c.store.texts(id).single().sender)
        assertEquals(DeliveryState.DELIVERED, b.store.state(r.id, a.fp))
        assertEquals(DeliveryState.DELIVERED, b.store.state(r.id, c.fp))
    }

    @Test fun `copy for a member not met yet waits, then sends when they meet`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice", "bob", "carol")
        connect(a, b); connect(a, c) // bob and carol have never met
        val id = create(a, b, c)
        val r = b.groups.sendText(id, "hi carol?") as GroupMessaging.Result.Ok
        settle()
        assertEquals(1, a.store.texts(id).size)
        assertTrue(c.store.texts(id).isEmpty())
        assertEquals(DeliveryState.QUEUED, b.store.state(r.id, c.fp))

        connect(b, c)
        assertEquals("hi carol?", c.store.texts(id).single().m.body)
        assertEquals(DeliveryState.DELIVERED, b.store.state(r.id, c.fp))
    }

    @Test fun `update from a non-admin is ignored`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice", "bob", "carol")
        connect(a, b); connect(a, c); connect(b, c)
        val id = create(a, b, c)
        // Bob forges an update claiming to be admin with himself as admin.
        val forged = AppMessage.newBuilder().setGroup(
            GroupMessage.newBuilder().setGroupId(id).setUpdate(
                GroupUpdate.newBuilder().setVersion(99).setName("Pwned").setAdmin(b.fp)
                    .addMembers(app.sideping.core.protocol.proto.GroupMember.newBuilder().setFingerprint(b.fp).setUsername("bob"))
                    .addMembers(app.sideping.core.protocol.proto.GroupMember.newBuilder().setFingerprint(c.fp).setUsername("carol")),
            ),
        ).build().toByteArray()
        b.manager.send(c.fp, forged); settle()
        assertEquals("Hikers", c.store.get(id)!!.name)
        assertEquals(a.fp, c.store.get(id)!!.adminId)
    }

    @Test fun `older or replayed update is ignored`() = runTest(dispatcher) {
        val (a, b) = nodes("alice", "bob")
        connect(a, b)
        val id = create(a, b)
        a.groups.rename(id, "Climbers"); settle()
        assertEquals("Climbers", b.store.get(id)!!.name)
        val replay = AppMessage.newBuilder().setGroup(
            GroupMessage.newBuilder().setGroupId(id).setUpdate(
                GroupUpdate.newBuilder().setVersion(1).setName("Hikers").setAdmin(a.fp)
                    .addMembers(app.sideping.core.protocol.proto.GroupMember.newBuilder().setFingerprint(a.fp).setUsername("alice"))
                    .addMembers(app.sideping.core.protocol.proto.GroupMember.newBuilder().setFingerprint(b.fp).setUsername("bob")),
            ),
        ).build().toByteArray()
        a.manager.send(b.fp, replay); settle()
        assertEquals("Climbers", b.store.get(id)!!.name)
    }

    @Test fun `removed member is told, can't send, and others ignore them`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice", "bob", "carol")
        connect(a, b); connect(a, c); connect(b, c)
        val id = create(a, b, c)
        assertTrue(a.groups.removeMembers(id, listOf(c.fp)) is GroupMessaging.Result.Ok)
        settle()
        assertTrue(c.store.get(id)!!.left)
        assertFalse(b.store.get(id)!!.isMember(c.fp))
        assertEquals(GroupMessaging.Result.NotMember, c.groups.sendText(id, "still here?"))

        // Even a crafted message from carol is dropped by bob.
        val crafted = AppMessage.newBuilder().setGroup(
            GroupMessage.newBuilder().setGroupId(id).setText(
                app.sideping.core.protocol.proto.GroupText.newBuilder().setMessageId("00000000-0000-0000-0000-0000000000cc").setBody("sneaky"),
            ),
        ).build().toByteArray()
        c.manager.send(b.fp, crafted); settle()
        assertTrue(b.store.texts(id).isEmpty())
    }

    @Test fun `member leaving is removed by the admin for everyone`() = runTest(dispatcher) {
        val (a, b, c) = nodes("alice", "bob", "carol")
        connect(a, b); connect(a, c)
        val id = create(a, b, c)
        assertTrue(b.groups.leave(id) is GroupMessaging.Result.Ok)
        settle()
        assertTrue(b.store.get(id)!!.left)
        assertFalse(a.store.get(id)!!.isMember(b.fp))
        assertFalse(c.store.get(id)!!.isMember(b.fp))
        assertEquals(GroupMessaging.Result.NotAdmin, a.groups.leave(id))
    }

    @Test fun `message from a non-member to someone who isn't in the group is ignored`() = runTest(dispatcher) {
        val (a, b, d) = nodes("alice", "bob", "dave")
        connect(a, b); connect(b, d)
        val id = create(a, b)
        val crafted = AppMessage.newBuilder().setGroup(
            GroupMessage.newBuilder().setGroupId(id).setText(
                app.sideping.core.protocol.proto.GroupText.newBuilder().setMessageId("00000000-0000-0000-0000-0000000000dd").setBody("hi"),
            ),
        ).build().toByteArray()
        d.manager.send(b.fp, crafted); settle()
        assertTrue(b.store.texts(id).isEmpty())
        assertNull(d.store.get(id))
    }

    @Test fun `limits on name, members and size`() = runTest(dispatcher) {
        val (a, b) = nodes("alice", "bob")
        connect(a, b)
        assertEquals(GroupMessaging.Result.InvalidName, a.groups.createGroup("  ", listOf(b.fp)))
        assertEquals(GroupMessaging.Result.InvalidMembers, a.groups.createGroup("x", emptyList()))
        assertEquals(GroupMessaging.Result.InvalidMembers, a.groups.createGroup("x", listOf("F".repeat(64))))
        val many = (1..GroupMessaging.MAX_MEMBERS).map { "%064X".format(it) }
        assertEquals(GroupMessaging.Result.TooManyMembers, a.groups.createGroup("x", many))
    }

    @Test fun `group copy reaches a met member through a relay`() = runTest(dispatcher) {
        val (a, b, c, r) = nodes("alice", "bob", "carol", "relay")
        TestScope(dispatcher).runTest { r.settings.setRelayEnabled(true) }
        connect(a, b); connect(a, c)
        val id = create(a, b, c)
        disconnect(a, c)
        connect(a, r)
        val msg = a.groups.sendText(id, "via relay") as GroupMessaging.Result.Ok
        settle()
        assertEquals(DeliveryState.RELAYED, a.store.state(msg.id, c.fp))
        connect(c, r)
        assertEquals("via relay", c.store.texts(id).single().m.body)
        assertEquals(DeliveryState.DELIVERED, a.store.state(msg.id, c.fp))
    }
}
