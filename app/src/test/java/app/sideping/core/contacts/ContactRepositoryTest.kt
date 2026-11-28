package app.sideping.core.contacts

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.TrustLevel
import app.sideping.core.protocol.AuthenticatedPeer
import app.sideping.testing.FakeClock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class ContactRepositoryTest {
    private lateinit var db: SidePingDatabase
    private lateinit var repo: DefaultContactRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = DefaultContactRepository(db, FakeClock())
    }

    @After fun tearDown() = db.close()

    private fun peer(name: String) = AuthenticatedPeer(Random.nextBytes(33), name)

    @Test fun `first authentication creates an unverified contact`() = runTest {
        val bob = peer("bob")
        val c = repo.recordAuthenticated(bob)
        assertEquals(TrustLevel.UNVERIFIED, c.trust)
        assertEquals(bob.fingerprint, c.fingerprint)
        assertEquals(listOf("bob"), repo.observeContacts().first().map { it.username })
    }

    @Test fun `re-authentication keeps trust and updates the name`() = runTest {
        val bob = peer("bob")
        repo.recordAuthenticated(bob)
        repo.markVerified(bob.fingerprint)
        val again = repo.recordAuthenticated(AuthenticatedPeer(bob.identityKey, "bobby"))
        assertEquals("bobby", again.username)
        assertTrue(again.verified)
        assertEquals(1, repo.observeContacts().first().size)
    }

    @Test fun `new key using a verified contact's name is flagged`() = runTest {
        val bob = peer("bob")
        repo.recordAuthenticated(bob)
        repo.markVerified(bob.fingerprint)
        val impostor = repo.recordAuthenticated(peer("bob"))
        assertTrue(impostor.nameConflict)
        assertFalse(impostor.verified)
        assertFalse(repo.get(bob.fingerprint)!!.nameConflict)
    }
}
