package app.sideping.feature.nearby

import app.sideping.core.contacts.Contact
import app.sideping.core.database.entity.TrustLevel
import app.sideping.core.networking.NearbyPeer
import app.sideping.core.networking.NetworkState
import app.sideping.core.settings.UserSettings
import app.sideping.core.transport.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailableListTest {
    private fun contact(fp: String, name: String) = Contact(fp, name, ByteArray(0), TrustLevel.UNVERIFIED, null, false)

    private val alice = contact("AAAA", "alice")
    private val bob = contact("BBBB", "bob")
    private val carol = contact("CCCC", "carol")

    @Test fun `contacts get their best endpoint and online ones come first`() {
        val network = NetworkState(
            peers = listOf(
                NearbyPeer("old", "1111", ConnectionState.DISCONNECTED, fingerprint = bob.fingerprint),
                NearbyPeer("new", "2222", ConnectionState.FOUND, recognizedAs = bob.fingerprint),
                NearbyPeer("x", "3333", ConnectionState.FOUND),
            ),
        )
        val ui = AvailableList.build(network, listOf(alice, bob, carol), emptySet(), mapOf(carol.fingerprint to 5L), UserSettings())
        assertEquals(listOf("bob", "carol", "alice"), ui.contacts.map { it.contact.username })
        assertEquals("new", ui.contacts[0].peer!!.peerId)
        assertTrue(ui.contacts[0].online)
        assertFalse(ui.contacts[1].online)
        assertEquals(5L, ui.contacts[1].lastSeen)
        assertEquals(listOf("x"), ui.others.map { it.peer.peerId })
    }

    @Test fun `blocked contacts are left out of the contact list`() {
        val ui = AvailableList.build(NetworkState(), listOf(alice, bob), setOf(bob.fingerprint), emptyMap(), UserSettings())
        assertEquals(listOf("alice"), ui.contacts.map { it.contact.username })
        assertNull(ui.contacts.single().peer)
    }
}
