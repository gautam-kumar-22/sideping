package app.sideping.feature.network

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.networking.NearbyPeer
import app.sideping.core.networking.NetworkState
import app.sideping.core.networking.PauseReason
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.relay.RelayRouter
import app.sideping.core.relay.RelayUsageStats
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.settings.UserSettings
import app.sideping.core.transport.ConnectionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class ExplorerUiState(
    val network: NetworkState = NetworkState(),
    val settings: UserSettings = UserSettings(),
    val usage: RelayUsageStats = RelayUsageStats(0, 0),
    val ownWaiting: Int = 0,
    val neighbourRelays: Map<String, Boolean> = emptyMap(),
    val contacts: Map<String, Contact> = emptyMap(),
)

@HiltViewModel
class NetworkExplorerViewModel @Inject constructor(
    manager: PeerConnectionManager,
    relay: RelayRouter,
    settings: SettingsRepository,
    contacts: ContactRepository,
) : ViewModel() {
    val state: StateFlow<ExplorerUiState> = combine(
        manager.state,
        settings.settings,
        combine(relay.usage, relay.ownWaiting, relay.neighbours) { u, o, n -> Triple(u, o, n) },
        contacts.observeContacts(),
    ) { network, s, (usage, own, neighbours), contactList ->
        ExplorerUiState(network, s, usage, own, neighbours, contactList.associateBy { it.fingerprint })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ExplorerUiState())
}

/**
 * Network Explorer (spec §11): what this phone is doing and which phones are around.
 * Shows only what this phone knows first-hand; relay paths beyond direct neighbours are
 * unknown by design, and no other user's location or identity details are shown.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkExplorerScreen(onBack: () -> Unit, viewModel: NetworkExplorerViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Network") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { ThisPhone(state) }
            item { Text("Phones around you", style = MaterialTheme.typography.titleMedium) }
            val peers = state.network.peers
            if (peers.isEmpty()) {
                item { Text("None right now.", style = MaterialTheme.typography.bodyMedium) }
            }
            items(peers, key = { it.peerId }) { PeerRow(it, state) }
            item {
                Text(
                    "Seeing a phone here doesn't make it trustworthy: only phones you've verified by safety number " +
                        "are known to be who they say. Relayed messages travel hop by hop; SidePing can't see " +
                        "the path beyond phones directly connected to you, and doesn't show where others' messages are going.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun ThisPhone(state: ExplorerUiState) {
    val n = state.network
    val s = state.settings
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("This phone", style = MaterialTheme.typography.titleMedium)
            Line(
                "Looking for phones",
                when {
                    n.paused == PauseReason.LOW_BATTERY -> "Paused (battery low)"
                    n.background -> "On, in short bursts (app closed)"
                    n.scanning -> "On"
                    else -> "Off"
                },
            )
            Line("Visible to others", n.localDeviceCode?.let { "As device $it" } ?: if (s.discoverable) "When looking" else "Off")
            Line("Stay reachable when closed", if (s.stayReachable) "On" else "Off")
            Line(
                "Relay for others",
                when {
                    !s.relayEnabled -> "Off"
                    s.relayPaused -> "Paused by you"
                    n.paused == PauseReason.LOW_BATTERY -> "Paused (battery low)"
                    else -> "On"
                },
            )
            if (s.relayEnabled) Line("Carrying for others", "${state.usage.packets} message(s), ${state.usage.bytes / 1024} KB")
            Line("Your messages waiting for a relay", state.ownWaiting.toString())
            val connected = n.peers.count { it.state == ConnectionState.CONNECTED }
            Line("Connections", "$connected of ${PeerConnectionManager.MAX_CONNECTIONS}")
        }
    }
}

@Composable
private fun PeerRow(peer: NearbyPeer, state: ExplorerUiState) {
    val contact = peer.fingerprint?.let { state.contacts[it] }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(peer.username ?: "Unidentified device ${peer.deviceCode}", style = MaterialTheme.typography.titleSmall)
            Line(
                "Status",
                when (peer.state) {
                    ConnectionState.FOUND -> "Discovered · identity unknown"
                    ConnectionState.AWAITING_ACCEPTANCE -> "Asking to connect"
                    ConnectionState.CONNECTING -> "Connecting"
                    ConnectionState.AUTHENTICATING -> "Checking identity"
                    ConnectionState.CONNECTED -> "Connected · authenticated"
                    ConnectionState.DISCONNECTED -> "Disconnected"
                    ConnectionState.FAILED -> peer.failure ?: "Failed"
                },
            )
            if (peer.state == ConnectionState.CONNECTED) {
                Line("Identity", if (contact?.verified == true) "Verified by you" else "Not verified")
                Line("Relays for others", if (state.neighbourRelays[peer.fingerprint] == true) "Yes" else "No")
                Line("Route", "Direct (1 hop)")
            }
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
