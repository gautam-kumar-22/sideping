package app.sideping.feature.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.sideping.core.common.Clock
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.location.LocationProvider
import app.sideping.core.location.LocationSharing
import app.sideping.core.location.OutgoingShare
import app.sideping.core.location.SharedLocation
import app.sideping.core.sos.SosAlertView
import app.sideping.core.sos.SosLocation
import app.sideping.core.sos.SosStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One point on the map: a contact's shared location or an SOS location. */
data class MapPin(
    val id: String,
    val title: String,
    val location: SosLocation,
    val at: Long,
    val sos: Boolean,
    /** For live shares: when the share ends (this phone's clock). */
    val until: Long? = null,
)

data class MapUiState(
    val pins: List<MapPin> = emptyList(),
    /** Contacts sharing a live location that hasn't got a fix yet. */
    val waitingFor: List<String> = emptyList(),
    val me: SosLocation? = null,
    val sharing: OutgoingShare? = null,
    val contacts: List<Contact> = emptyList(),
    val now: Long = 0,
)

object MapPins {
    /** Builds pins from live shares (not expired) and active SOS alerts with a location. Pure, for tests. */
    fun build(shares: List<SharedLocation>, alerts: List<SosAlertView>, names: Map<String, String>, now: Long): Pair<List<MapPin>, List<String>> {
        val live = shares.filter { it.expiresAt > now }
        val pins = live.mapNotNull { s ->
            s.location?.let { MapPin("share:${s.sender}", names[s.sender] ?: "A contact", it, s.receivedAt, sos = false, until = s.expiresAt) }
        } + alerts.filter { !it.outgoing && !it.cancelled && it.location != null }.map { a ->
            MapPin("sos:${a.id}", "SOS: ${names[a.senderId] ?: "a contact"}", a.location!!, a.receivedAt, sos = true)
        }
        val waiting = live.filter { it.location == null }.map { names[it.sender] ?: "A contact" }
        return pins.sortedWith(compareByDescending<MapPin> { it.sos }.thenByDescending { it.at }) to waiting
    }
}

@HiltViewModel
class MapViewModel @Inject constructor(
    private val sharing: LocationSharing,
    sos: SosStore,
    contacts: ContactRepository,
    val location: LocationProvider,
    private val clock: Clock,
) : ViewModel() {
    private val me = MutableStateFlow<SosLocation?>(null)
    private val ticker = flow {
        while (true) {
            emit(clock.nowMillis())
            delay(30_000)
        }
    }

    val state: StateFlow<MapUiState> = combine(
        combine(sharing.incoming, sos.observeAlerts(), contacts.observeContacts(), ticker) { shares, alerts, list, now ->
            val names = list.associate { it.fingerprint to it.username }
            val (pins, waiting) = MapPins.build(shares, alerts, names, now)
            MapUiState(pins = pins, waitingFor = waiting, contacts = list, now = now)
        },
        sharing.outgoing,
        me,
    ) { base, outgoing, mine -> base.copy(sharing = outgoing, me = mine) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MapUiState())

    /** A GPS fix for "you are here" and distances. Shown only on this phone, never sent. */
    fun locateMe() = viewModelScope.launch { location.current()?.let { me.value = it; myFixAt.value = clock.nowMillis() } }

    /** When [MapUiState.me] was taken. */
    val myFixAt = MutableStateFlow<Long?>(null)

    fun startSharing(recipients: Set<String>, durationMs: Long) = viewModelScope.launch {
        sharing.startSharing(recipients, durationMs)
    }

    fun stopSharing() = viewModelScope.launch { sharing.stopSharing() }

}
