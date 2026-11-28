package app.sideping.feature.home

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.groups.Group
import app.sideping.core.groups.GroupStore
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.identity.LocalIdentity
import app.sideping.core.messaging.ConversationSummary
import app.sideping.core.messaging.MessageStore
import app.sideping.core.networking.NetworkState
import app.sideping.core.networking.PeerConnectionManager
import app.sideping.core.profile.ProfilePhotos
import app.sideping.core.profile.ProfileSync
import app.sideping.core.settings.SettingsRepository
import app.sideping.core.sos.SosStore
import app.sideping.navigation.DeepLinks
import app.sideping.core.settings.UserSettings
import app.sideping.ui.media.readPickedImage
import app.sideping.core.status.StatusSync
import app.sideping.feature.nearby.withoutHidden
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val identity: LocalIdentity? = null,
    val settings: UserSettings = UserSettings(),
    val network: NetworkState = NetworkState(),
    val contacts: List<Contact> = emptyList(),
    val summaries: Map<String, ConversationSummary> = emptyMap(),
    val groups: List<Group> = emptyList(),
    /** Names of contacts with an active (not cancelled) SOS. */
    val activeSosFrom: List<String> = emptyList(),
    val hasPhoto: Boolean = false,
    val photoError: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileSync: ProfileSync,
    photos: ProfilePhotos,
    groupStore: GroupStore,
    sosStore: SosStore,
    identity: IdentityRepository,
    settings: SettingsRepository,
    manager: PeerConnectionManager,
    contacts: ContactRepository,
    messages: MessageStore,
    private val deepLinks: DeepLinks,
    statusSync: StatusSync,
) : ViewModel() {
    /** A connection-request notification asked to show the Available tab. */
    val showAvailable: StateFlow<Boolean> = deepLinks.showAvailable

    fun availableShown() {
        deepLinks.showAvailable.value = false
    }

    /** A location-sharing notification asked to show the Location tab. */
    val showMap: StateFlow<Boolean> = deepLinks.showMap

    fun mapShown() {
        deepLinks.showMap.value = false
    }

    private val summaries = identity.observeLocalIdentity().filterNotNull()
        .flatMapLatest { messages.observeSummaries(it.fingerprint) }
        .map { list -> list.associateBy { it.peerFingerprint } }
        .onStart { emit(emptyMap()) }

    private val photoError = MutableStateFlow<String?>(null)

    private val base =
        combine(identity.observeLocalIdentity(), settings.settings, manager.state.combine(statusSync.invisible.onStart { emit(emptySet()) }) { n, hidden -> n.withoutHidden(hidden) }, contacts.observeContacts(), summaries) { id, s, n, c, m ->
            // Most recent conversation first; contacts without messages after.
            val sorted = c.sortedByDescending { m[it.fingerprint]?.lastMessage?.createdAt ?: Long.MIN_VALUE }
            HomeUiState(id, s, n, sorted, m)
        }

    val state: StateFlow<HomeUiState> =
        combine(base, photos.hashes, photoError, groupStore.observeGroups(), sosStore.observeAlerts()) { b, hashes, error, groups, sos ->
            val names = b.contacts.associate { it.fingerprint to it.username }
            b.copy(
                hasPhoto = b.identity?.fingerprint?.let { it in hashes } == true,
                photoError = error,
                groups = groups,
                activeSosFrom = sos.filter { !it.outgoing && !it.cancelled }.map { names[it.senderId] ?: "a contact" }.distinct(),
            )
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun setPhoto(uri: Uri) = viewModelScope.launch {
        val bytes = readPickedImage(context, uri)
        photoError.value = if (bytes != null && profileSync.setOwnPhoto(bytes)) null else "That image couldn't be used"
    }

    fun removePhoto() = viewModelScope.launch {
        profileSync.setOwnPhoto(null)
        photoError.value = null
    }
}
