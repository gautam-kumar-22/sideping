package app.sideping.core.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `defaults and changes persist`() {
        val scope = TestScope(UnconfinedTestDispatcher())
        scope.runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                tmp.newFile("settings.preferences_pb").also { it.delete() }
            }
            val repo = DataStoreSettingsRepository(store)

            val defaults = repo.settings.first()
            assertEquals(UserSettings(), defaults)
            assertTrue("visible by default (device code only)", defaults.discoverable)
            assertEquals(false, defaults.relayEnabled)
            assertEquals(false, defaults.readReceipts)
            assertTrue("reachable when closed by default", defaults.stayReachable)
            assertTrue(defaults.lookForPhones && defaults.autoReconnect)

            repo.setRelayEnabled(true)
            repo.setDiscoverable(true)
            repo.setOnboardingComplete(true)
            val s = repo.settings.first()
            assertTrue(s.relayEnabled && s.discoverable && s.onboardingComplete)

            repo.setRelayEnabled(false)
            assertEquals(false, repo.settings.first().relayEnabled)

            repo.setStatus(UserStatus.INVISIBLE)
            assertEquals(false, repo.settings.first().discoverable)
            repo.setDiscoverable(true)
            assertEquals(UserStatus.AVAILABLE, repo.settings.first().status)
            repo.setStatus(UserStatus.BUSY)
            assertTrue(repo.settings.first().discoverable)

            repo.setAutoReconnect(false)
            repo.setLookForPhones(false)
            val off = repo.settings.first()
            assertEquals(false, off.autoReconnect)
            assertEquals(false, off.lookForPhones)
        }
    }
}
