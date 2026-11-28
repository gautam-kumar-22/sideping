package app.sideping.core.presence

import app.sideping.testing.InMemoryPresenceStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresenceTagsTest {
    private val secret = ByteArray(32) { it.toByte() }
    private val other = ByteArray(32) { (it + 1).toByte() }

    @Test fun `tag is deterministic, 8 bytes, and differs per epoch and secret`() {
        val t = PresenceTags.tag(secret, 100)
        assertEquals(PresenceTags.TAG_BYTES, t.size)
        assertArrayEquals(t, PresenceTags.tag(secret, 100))
        assertFalse(t.contentEquals(PresenceTags.tag(secret, 101)))
        assertFalse(t.contentEquals(PresenceTags.tag(other, 100)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `short secret is rejected`() {
        PresenceTags.tag(ByteArray(16), 1)
    }

    @Test fun `epochs are 15 minutes and matching tolerates one epoch either way`() {
        val now = 10 * PresenceTags.EPOCH_MS + 5
        assertEquals(10, PresenceTags.epochOf(now))
        assertEquals(11 * PresenceTags.EPOCH_MS, PresenceTags.nextEpochStart(now))
        assertEquals(9L..11L, PresenceTags.acceptedEpochs(now))
    }

    @Test fun `registry recognises a contact within one epoch of clock skew only`() = runTest {
        val store = InMemoryPresenceStore()
        val registry = PresenceRegistry(store)
        assertTrue(registry.setContactSecret("BOB", secret))
        val now = 50 * PresenceTags.EPOCH_MS
        assertEquals("BOB", registry.identify(PresenceTags.tag(secret, 49), now))
        assertEquals("BOB", registry.identify(PresenceTags.tag(secret, 51), now))
        assertNull(registry.identify(PresenceTags.tag(secret, 52), now))
        assertNull(registry.identify(PresenceTags.tag(other, 50), now))
    }

    @Test fun `malformed contact secret is refused`() = runTest {
        val registry = PresenceRegistry(InMemoryPresenceStore())
        assertFalse(registry.setContactSecret("BOB", ByteArray(31)))
        assertNull(registry.identify(PresenceTags.tag(secret, 1), PresenceTags.EPOCH_MS))
    }

    @Test fun `forgetting a contact stops recognising them`() = runTest {
        val registry = PresenceRegistry(InMemoryPresenceStore())
        registry.setContactSecret("BOB", secret)
        val now = 7 * PresenceTags.EPOCH_MS
        assertEquals("BOB", registry.identify(PresenceTags.tag(secret, 7), now))
        registry.forget("BOB")
        assertNull(registry.identify(PresenceTags.tag(secret, 7), now))
    }

    @Test fun `own secret is created once, persisted, and rotation changes the tag`() = runTest {
        val store = InMemoryPresenceStore()
        val registry = PresenceRegistry(store)
        val first = registry.ownTag(3)
        assertArrayEquals(first, PresenceRegistry(store).ownTag(3))
        assertEquals(0, registry.ownSecretChanges.first())
        registry.rotateOwnSecret()
        assertEquals(1, registry.ownSecretChanges.first())
        assertFalse(first.contentEquals(registry.ownTag(3)))
    }

    @Test fun `last seen is written at most once a minute per contact`() = runTest {
        val store = InMemoryPresenceStore()
        val registry = PresenceRegistry(store)
        registry.markSeen("BOB", 1_000)
        registry.markSeen("BOB", 30_000)
        registry.markSeen("BOB", 61_000)
        assertEquals(2, store.seenWrites)
        assertEquals(61_000L, store.seen.value["BOB"])
    }
}
