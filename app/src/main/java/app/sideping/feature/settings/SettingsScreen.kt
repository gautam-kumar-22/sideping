package app.sideping.feature.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import app.sideping.BuildConfig
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.relay.RelayRouter
import app.sideping.ui.TabHeader
import app.sideping.core.relay.RelayUsageStats
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.settings.UserSettings
import app.sideping.service.Notifications
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    relay: RelayRouter,
    private val manager: PeerConnectionManager,
) : ViewModel() {
    val settings: StateFlow<UserSettings> =
        repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserSettings())

    val relayUsage: StateFlow<RelayUsageStats> =
        relay.usage.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RelayUsageStats(0, 0))

    fun setDiscoverable(v: Boolean) = viewModelScope.launch { repo.setDiscoverable(v) }
    fun setRelayEnabled(v: Boolean) = viewModelScope.launch { repo.setRelayEnabled(v) }
    fun setRelayPaused(v: Boolean) = viewModelScope.launch { repo.setRelayPaused(v) }
    fun setReadReceipts(v: Boolean) = viewModelScope.launch { repo.setReadReceipts(v) }
    fun setPauseOnLowBattery(v: Boolean) = viewModelScope.launch { repo.setPauseOnLowBattery(v) }
    fun setAutoReconnect(v: Boolean) = viewModelScope.launch { repo.setAutoReconnect(v) }
    fun setStayReachable(v: Boolean) = viewModelScope.launch {
        repo.setStayReachable(v)
        if (v) setLookForPhones(true)
    }
    fun setLookForPhones(v: Boolean) = viewModelScope.launch {
        repo.setLookForPhones(v)
        if (v) manager.startScanning() else manager.stopScanning()
    }
}

/** The Settings tab. [profile] is the profile card shown at the top. */
@Composable
fun SettingsScreen(
    onOpenBlocked: () -> Unit,
    onOpenNetwork: () -> Unit,
    profile: @Composable () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val s by viewModel.settings.collectAsStateWithLifecycle()
    val usage by viewModel.relayUsage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var notificationsAllowed by remember { mutableStateOf(Notifications.canPost(context)) }
    LifecycleResumeEffect(Unit) {
        notificationsAllowed = Notifications.canPost(context)
        onPauseOrDispose { }
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = Notifications.canPost(context)
    }
    // The notification only makes the background service visible; it starts either way.
    val reachableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = Notifications.canPost(context)
        viewModel.setStayReachable(true)
    }

    Column(Modifier.fillMaxSize()) {
        TabHeader("Settings")
        Column(
            Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            profile()

            Section("Connection")
            ToggleRow(
                title = "Look for nearby phones",
                body = "Find SidePing phones and connect whenever the app runs. Turn off to stop using the radios.",
                checked = s.lookForPhones,
                onChange = { viewModel.setLookForPhones(it) },
            )
            ToggleRow(
                title = "Visible to nearby devices",
                body = "Lets other SidePing phones find you while you're looking for phones. They see a random " +
                    "device code, not your name. Same as choosing Invisible in your status.",
                checked = s.discoverable,
                onChange = { viewModel.setDiscoverable(it) },
            )
            ToggleRow(
                title = "Stay reachable when closed",
                body = "Keeps looking for phones while SidePing is closed, so connection requests and messages still " +
                    "reach you. Shows a notification you can stop from. Uses more battery.",
                checked = s.stayReachable,
                onChange = { on ->
                    if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Notifications.canPost(context)) {
                        reachableLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.setStayReachable(on)
                    }
                },
            )
            ToggleRow(
                title = "Reconnect to contacts automatically",
                body = "When a contact's phone is nearby, connect without asking, and retry if the connection drops. " +
                    "Contacts recognise your phone from a code that changes every 15 minutes; others can't. " +
                    "Identity is checked on every connection.",
                checked = s.autoReconnect,
                onChange = { viewModel.setAutoReconnect(it) },
            )

            Section("Relay")
            ToggleRow(
                title = "Relay messages for others",
                body = "Carry other people's encrypted messages between SidePing phones. You can't read them. " +
                    "Uses some battery and storage; each message is deleted after at most 3 days. Turning this off " +
                    "deletes everything you're carrying for others." +
                    if (s.relayEnabled) "\n\nCarrying ${usage.packets} message(s), ${usage.bytes / 1024} KB." else "",
                checked = s.relayEnabled,
                onChange = { viewModel.setRelayEnabled(it) },
            )
            if (s.relayEnabled) {
                ToggleRow(
                    title = "Pause relaying",
                    body = "Stop taking or passing on others' messages for now, without deleting what you carry.",
                    checked = s.relayPaused,
                    onChange = { viewModel.setRelayPaused(it) },
                )
            }

            Section("Battery")
            ToggleRow(
                title = "Pause when battery is low",
                body = "Below 15% and not charging, stop looking for phones and relaying. Existing connections stay.",
                checked = s.pauseOnLowBattery,
                onChange = { viewModel.setPauseOnLowBattery(it) },
            )

            Section("Messages")
            ToggleRow(
                title = "Read receipts",
                body = "Let people know when you've read their messages.",
                checked = s.readReceipts,
                onChange = { viewModel.setReadReceipts(it) },
            )
            if (!notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Notifications are off", style = MaterialTheme.typography.titleMedium)
                    Text("Allow notifications to hear about new messages when SidePing isn't open.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text("Allow notifications")
                    }
                }
            }

            Section("Privacy and tools")
            LinkRow("Network explorer", "See connected phones, relays and what this phone is carrying", onOpenNetwork)
            LinkRow("Blocked contacts", "People who can't connect to you or message you", onOpenBlocked)

            // Links open in the phone's browser; SidePing itself has no internet access.
            val uriHandler = LocalUriHandler.current
            Section("About")
            LinkRow("Privacy policy", "What SidePing stores and shares (nothing goes to a server)") {
                runCatching { uriHandler.openUri(PRIVACY_POLICY_URL) }
            }
            LinkRow("Source code", "Free software under the GNU AGPL v3.0") {
                runCatching { uriHandler.openUri(SOURCE_CODE_URL) }
            }
            Text(
                "SidePing ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private const val PRIVACY_POLICY_URL = "https://gautam-kumar-22.github.io/sideping/privacy"
private const val SOURCE_CODE_URL = "https://github.com/gautam-kumar-22/sideping"

@Composable
private fun LinkRow(title: String, body: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Section(title: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider()
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ToggleRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
