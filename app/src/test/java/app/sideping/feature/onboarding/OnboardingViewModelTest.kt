package app.sideping.feature.onboarding

import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.identity.Username
import app.sideping.testing.FakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {
    private class FakeIdentityRepository(var fail: Boolean = false) : IdentityRepository {
        val identity = MutableStateFlow<LocalIdentity?>(null)
        var created = 0
        override fun observeLocalIdentity(): Flow<LocalIdentity?> = identity
        override suspend fun createLocalIdentity(username: String): LocalIdentity {
            if (fail) error("boom")
            created++
            return LocalIdentity("id", username, username, "AB".repeat(32)).also { identity.value = it }
        }
    }

    private val identity = FakeIdentityRepository()
    private val settings = FakeSettingsRepository()
    private lateinit var vm: OnboardingViewModel

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = OnboardingViewModel(identity, settings)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `invalid username shows an error and creates nothing`() = runTest {
        vm.onUsernameChanged("x")
        vm.getStarted()
        assertEquals(Username.Result.TooShort, vm.state.value.usernameError)
        assertFalse(vm.state.value.finished)
        assertNull(identity.identity.value)
        assertFalse(settings.settings.first().onboardingComplete)
    }

    @Test fun `get started creates the identity and keeps relay off by default`() = runTest {
        vm.onUsernameChanged("alice")
        vm.getStarted()
        assertTrue(vm.state.value.finished)
        assertEquals("alice", identity.identity.value!!.username)
        val s = settings.settings.first()
        assertTrue(s.onboardingComplete)
        assertFalse(s.relayEnabled)
        assertTrue("visible by default", s.discoverable)
    }

    @Test fun `relay opt-in is saved only when chosen`() = runTest {
        vm.onUsernameChanged("alice")
        vm.onRelayOptInChanged(true)
        vm.getStarted()
        assertTrue(settings.settings.first().relayEnabled)
    }

    @Test fun `identity failure surfaces an error and allows retry`() = runTest {
        identity.fail = true
        vm.onUsernameChanged("alice"); vm.getStarted()
        assertTrue(vm.state.value.identityError)
        assertFalse(vm.state.value.finished)

        identity.fail = false
        vm.getStarted()
        assertTrue(vm.state.value.finished)
        assertFalse(vm.state.value.identityError)
    }

    @Test fun `an identity left from an interrupted start is reused, not duplicated`() = runTest {
        identity.createLocalIdentity("alice")
        vm.onUsernameChanged("alice"); vm.getStarted()
        assertEquals(1, identity.created)
        assertTrue(vm.state.value.finished)
    }
}
