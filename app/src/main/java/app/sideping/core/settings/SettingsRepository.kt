package app.sideping.core.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * User-controlled privacy and participation settings. Relay and read receipts default off.
 * Visibility defaults on (owner decision, 2026-11-26): others see only a random device code,
 * and only while this phone is looking for phones.
 */
/** What contacts see (status), and whether this phone is visible to others at all. */
enum class UserStatus { AVAILABLE, BUSY, INVISIBLE }

data class UserSettings(
    val onboardingComplete: Boolean = false,
    val discoverable: Boolean = true,
    val relayEnabled: Boolean = false,
    /** Temporarily stop carrying/forwarding for others without deleting what is carried. */
    val relayPaused: Boolean = false,
    /** Tell senders when you've read their messages. */
    val readReceipts: Boolean = false,
    /**
     * Keep looking for phones and relaying while the app is closed (foreground service with a
     * visible notification). On by default (owner decision, 2026-11-27) so connection requests
     * and messages arrive while the app is closed.
     */
    val stayReachable: Boolean = true,
    /** Look for phones whenever SidePing runs; turned off when the user taps "Stop looking". */
    val lookForPhones: Boolean = true,
    /** Reconnect to known contacts recognised nearby, and accept their requests without asking. */
    val autoReconnect: Boolean = true,
    /** Pause discovery and relaying when the battery is low and not charging. */
    val pauseOnLowBattery: Boolean = true,
    /** Busy: contacts see a badge and request notifications are silenced. Invisible: not advertised, and shown offline to contacts. */
    val status: UserStatus = UserStatus.AVAILABLE,
)

interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun setOnboardingComplete(complete: Boolean)
    suspend fun setDiscoverable(enabled: Boolean)
    suspend fun setRelayEnabled(enabled: Boolean)
    suspend fun setRelayPaused(paused: Boolean)
    suspend fun setReadReceipts(enabled: Boolean)
    suspend fun setStayReachable(enabled: Boolean)
    suspend fun setPauseOnLowBattery(enabled: Boolean)
    suspend fun setLookForPhones(enabled: Boolean)
    suspend fun setAutoReconnect(enabled: Boolean)

    /** Also sets [UserSettings.discoverable]: visible unless [UserStatus.INVISIBLE]. */
    suspend fun setStatus(status: UserStatus)
}

class DataStoreSettingsRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    override val settings: Flow<UserSettings> = dataStore.data.map { p ->
        val defaults = UserSettings()
        UserSettings(
            onboardingComplete = p[ONBOARDING_COMPLETE] ?: defaults.onboardingComplete,
            discoverable = p[DISCOVERABLE] ?: defaults.discoverable,
            relayEnabled = p[RELAY_ENABLED] ?: defaults.relayEnabled,
            relayPaused = p[RELAY_PAUSED] ?: defaults.relayPaused,
            readReceipts = p[READ_RECEIPTS] ?: defaults.readReceipts,
            stayReachable = p[STAY_REACHABLE] ?: defaults.stayReachable,
            pauseOnLowBattery = p[PAUSE_ON_LOW_BATTERY] ?: defaults.pauseOnLowBattery,
            lookForPhones = p[LOOK_FOR_PHONES] ?: defaults.lookForPhones,
            autoReconnect = p[AUTO_RECONNECT] ?: defaults.autoReconnect,
            status = p[STATUS]?.let { runCatching { UserStatus.valueOf(it) }.getOrNull() }
                ?: if (p[DISCOVERABLE] == false) UserStatus.INVISIBLE else defaults.status,
        )
    }

    override suspend fun setOnboardingComplete(complete: Boolean) = set(ONBOARDING_COMPLETE, complete)
    override suspend fun setDiscoverable(enabled: Boolean) {
        dataStore.edit {
            it[DISCOVERABLE] = enabled
            val current = it[STATUS]?.let { s -> runCatching { UserStatus.valueOf(s) }.getOrNull() } ?: UserStatus.AVAILABLE
            it[STATUS] = when {
                !enabled -> UserStatus.INVISIBLE.name
                current == UserStatus.INVISIBLE -> UserStatus.AVAILABLE.name
                else -> current.name
            }
        }
    }


    override suspend fun setStatus(status: UserStatus) {
        dataStore.edit {
            it[STATUS] = status.name
            it[DISCOVERABLE] = status != UserStatus.INVISIBLE
        }
    }
    override suspend fun setRelayEnabled(enabled: Boolean) = set(RELAY_ENABLED, enabled)
    override suspend fun setRelayPaused(paused: Boolean) = set(RELAY_PAUSED, paused)
    override suspend fun setReadReceipts(enabled: Boolean) = set(READ_RECEIPTS, enabled)
    override suspend fun setStayReachable(enabled: Boolean) = set(STAY_REACHABLE, enabled)
    override suspend fun setPauseOnLowBattery(enabled: Boolean) = set(PAUSE_ON_LOW_BATTERY, enabled)
    override suspend fun setLookForPhones(enabled: Boolean) = set(LOOK_FOR_PHONES, enabled)
    override suspend fun setAutoReconnect(enabled: Boolean) = set(AUTO_RECONNECT, enabled)

    private suspend fun set(key: Preferences.Key<Boolean>, value: Boolean) {
        dataStore.edit { it[key] = value }
    }

    private companion object {
        val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
        val DISCOVERABLE = booleanPreferencesKey("discoverable")
        val RELAY_ENABLED = booleanPreferencesKey("relay_enabled")
        val RELAY_PAUSED = booleanPreferencesKey("relay_paused")
        val READ_RECEIPTS = booleanPreferencesKey("read_receipts")
        val STAY_REACHABLE = booleanPreferencesKey("stay_reachable")
        val PAUSE_ON_LOW_BATTERY = booleanPreferencesKey("pause_on_low_battery")
        val LOOK_FOR_PHONES = booleanPreferencesKey("look_for_phones")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val STATUS = stringPreferencesKey("status")
    }
}
