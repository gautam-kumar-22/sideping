package app.sideping.service

import app.sideping.core.networking.NearbyPeer
import app.sideping.core.transport.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestNoticesTest {
    private fun request(id: String) = NearbyPeer(id, "AB12", ConnectionState.AWAITING_ACCEPTANCE, incoming = true)

    @Test fun `background request is notified once`() {
        val first = RequestNotices.plan(emptySet(), listOf(request("p1")), appVisible = false)
        assertEquals(listOf("p1"), first.post.map { it.peerId })
        val again = RequestNotices.plan(first.shown, listOf(request("p1")), appVisible = false)
        assertTrue(again.post.isEmpty())
        assertTrue(again.cancel.isEmpty())
    }

    @Test fun `answered or expired request is cancelled`() {
        val shown = setOf("p1")
        val plan = RequestNotices.plan(shown, listOf(request("p1").copy(state = ConnectionState.CONNECTING)), appVisible = false)
        assertEquals(setOf("p1"), plan.cancel)
        assertTrue(plan.shown.isEmpty())
    }

    @Test fun `nothing is notified while the app is visible, and open notices are cleared`() {
        val plan = RequestNotices.plan(setOf("p1"), listOf(request("p1"), request("p2")), appVisible = true)
        assertTrue(plan.post.isEmpty())
        assertEquals(setOf("p1"), plan.cancel)
    }

    @Test fun `our own outgoing requests and plain sightings are never notified`() {
        val peers = listOf(
            NearbyPeer("p1", "AB12", ConnectionState.AWAITING_ACCEPTANCE, incoming = false),
            NearbyPeer("p2", "CD34", ConnectionState.FOUND),
        )
        assertTrue(RequestNotices.plan(emptySet(), peers, appVisible = false).post.isEmpty())
    }
}
