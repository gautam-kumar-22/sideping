package app.sideping.core.identity

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.sideping.core.database.SidePingDatabase
import app.sideping.testing.FakeClock
import app.sideping.testing.FakeIdentityKeyStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IdentityRepositoryTest {
    private lateinit var db: SidePingDatabase
    private val keyStore = FakeIdentityKeyStore()
    private lateinit var repo: DefaultIdentityRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SidePingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = DefaultIdentityRepository(keyStore, db.userProfileDao(), FakeClock())
    }

    @After fun tearDown() = db.close()

    @Test fun `creates identity with fingerprint of the keystore public key`() = runTest {
        assertNull(repo.observeLocalIdentity().first())

        val id = repo.createLocalIdentity(" alice ")

        assertEquals("alice", id.username)
        assertEquals(Fingerprint.of(keyStore.key!!), id.fingerprint)
        assertEquals(id, repo.observeLocalIdentity().first())
        val stored = db.userProfileDao().getSelf()!!
        assertTrue(stored.isSelf)
        assertArrayEquals(keyStore.key, stored.publicKey)
    }

    @Test fun `is idempotent and never replaces an existing identity`() = runTest {
        val first = repo.createLocalIdentity("alice")
        val second = repo.createLocalIdentity("mallory")
        assertEquals(first, second)
        assertEquals(1, keyStore.createCalls)
    }

    @Test fun `reuses a key left by an interrupted attempt`() = runTest {
        val leftover = keyStore.getOrCreate()
        val id = repo.createLocalIdentity("alice")
        assertEquals(Fingerprint.of(leftover), id.fingerprint)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects invalid username before touching the keystore`() = runTest {
        try {
            repo.createLocalIdentity("x")
        } finally {
            assertEquals(0, keyStore.createCalls)
        }
    }
}
