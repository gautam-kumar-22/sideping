package app.sideping.feature.nearby

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.messaging.MessageStore
import app.sideping.core.networking.NearbyPeer
import app.sideping.core.networking.NetworkState
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.presence.PresenceRegistry
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.settings.UserSettings
import app.sideping.core.settings.UserStatus
import app.sideping.core.status.ContactStatus
import app.sideping.core.status.StatusSync
import app.sideping.core.transport.ConnectionState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class NearbyRow(val peer: NearbyPeer, val contact: Contact?)

/** A contact and what this phone can tell about them right now. */
data class ContactPresence(val contact: Contact, val peer: NearbyPeer?, val lastSeen: Long?) {
    /** Detected nearby right now (connected, connecting, or seen advertising). */
    val online: Boolean get() = peer != null && peer.state != ConnectionState.DISCONNECTED && peer.state != ConnectionState.FAILED
}

data class NearbyUiState(
    val network: NetworkState = NetworkState(),
    val contacts: List<ContactPresence> = emptyList(),
    /** SidePing phones nearby that aren't (recognised as) your contacts. */
    val others: List<NearbyRow> = emptyList(),
    val discoverable: Boolean = true,
    val stayReachable: Boolean = true,
    val autoReconnect: Boolean = true,
    val status: UserStatus = UserStatus.AVAILABLE,
    /** Connected contacts who set themselves Busy. */
    val busy: Set<String> = emptySet(),
) {
    /** Everything detected nearby right now: online contacts first, then other phones. */
    val nearbyContacts: List<ContactPresence> get() = contacts.filter { it.online }
}

/** Hides contacts who chose Invisible, so they look offline even while connected. */
fun NetworkState.withoutHidden(hidden: Set<String>): NetworkState =
    if (hidden.isEmpty()) this else copy(peers = peers.filterNot { it.contactFingerprint in hidden || it.fingerprint in hidden })

object AvailableList {
    private val PRIORITY = listOf(
        ConnectionState.CONNECTED,
        ConnectionState.AWAITING_ACCEPTANCE,
        ConnectionState.AUTHENTICATING,
        ConnectionState.CONNECTING,
        ConnectionState.FOUND,
        ConnectionState.FAILED,
        ConnectionState.DISCONNECTED,
    )

    /** Splits sightings into contacts (best endpoint each) and other phones. Pure, for tests. */
    fun build(
        network: NetworkState,
        contacts: List<Contact>,
        blocked: Set<String>,
        lastSeen: Map<String, Long>,
        settings: UserSettings,
    ): NearbyUiState {
        val visible = contacts.filter { it.fingerprint !in blocked }
        val byFingerprint = contacts.associateBy { it.fingerprint }
        val visibleIds = visible.map { it.fingerprint }.toSet()
        val bestPeer = network.peers
            .filter { it.contactFingerprint in visibleIds }
            .groupBy { it.contactFingerprint!! }
            .mapValues { (_, list) -> list.minBy { PRIORITY.indexOf(it.state) } }
        val presences = visible.map { ContactPresence(it, bestPeer[it.fingerprint], lastSeen[it.fingerprint]) }
            .sortedWith(
                compareBy<ContactPresence> { c -> c.peer?.takeIf { c.online }?.let { PRIORITY.indexOf(it.state) } ?: PRIORITY.size }
                    .thenByDescending { it.lastSeen ?: Long.MIN_VALUE }
                    .thenBy { it.contact.username.lowercase() },
            )
        val others = network.peers
            .filter { it.contactFingerprint !in visibleIds }
            .sortedBy { PRIORITY.indexOf(it.state) }
            .map { NearbyRow(it, it.fingerprint?.let(byFingerprint::get)) }
        return NearbyUiState(
            network, presences, others, settings.discoverable, settings.stayReachable, settings.autoReconnect, settings.status,
        )
    }
}

@HiltViewModel
class NearbyViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val manager: PeerConnectionManager,
    private val settings: SettingsRepository,
    contacts: ContactRepository,
    messages: MessageStore,
    presence: PresenceRegistry,
    statusSync: StatusSync,
) : ViewModel() {

    val playServicesAvailable: Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    val state: StateFlow<NearbyUiState> =
        combine(
            manager.state.combine(statusSync.invisible.onStart { emit(emptySet()) }) { n, hidden -> n.withoutHidden(hidden) },
            contacts.observeContacts(),
            messages.observeBlocked().onStart { emit(emptySet()) },
            presence.lastSeen.onStart { emit(emptyMap()) },
            settings.settings,
        ) { network, contactList, blocked, lastSeen, s -> AvailableList.build(network, contactList, blocked, lastSeen, s) }
            .combine(statusSync.statuses) { ui, statuses ->
                ui.copy(busy = statuses.filterValues { it == ContactStatus.BUSY }.keys)
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NearbyUiState())

    fun startScanning() = viewModelScope.launch {
        settings.setLookForPhones(true)
        manager.startScanning()
    }

    fun stopScanning() = viewModelScope.launch {
        settings.setLookForPhones(false)
        manager.stopScanning()
    }

    fun refresh() = viewModelScope.launch {
        settings.setLookForPhones(true)
        manager.refresh()
    }

    fun setStatus(status: UserStatus) = viewModelScope.launch { settings.setStatus(status) }

    fun connect(peerId: String) = manager.connect(peerId)
    fun accept(peerId: String) = manager.accept(peerId)
    fun reject(peerId: String) = manager.reject(peerId)
    fun disconnect(peerId: String) = manager.disconnect(peerId)
    fun setDiscoverable(enabled: Boolean) = viewModelScope.launch { settings.setDiscoverable(enabled) }
    fun setAutoReconnect(enabled: Boolean) = viewModelScope.launch { settings.setAutoReconnect(enabled) }
    fun setStayReachable(enabled: Boolean) = viewModelScope.launch {
        settings.setStayReachable(enabled)
        if (enabled) startScanning()
    }
}
