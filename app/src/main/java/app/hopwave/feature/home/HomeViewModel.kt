package app.hopwave.feature.home

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hopwave.core.contacts.Contact
import app.hopwave.core.contacts.ContactRepository
import app.hopwave.core.groups.Group
import app.hopwave.core.groups.GroupStore
import app.hopwave.core.identity.IdentityRepository
import app.hopwave.core.identity.LocalIdentity
import app.hopwave.core.messaging.ConversationSummary
import app.hopwave.core.messaging.MessageStore
import app.hopwave.core.networking.NetworkState
import app.hopwave.core.networking.PeerConnectionManager
import app.hopwave.core.profile.ProfilePhotos
import app.hopwave.core.profile.ProfileSync
import app.hopwave.core.settings.SettingsRepository
import app.hopwave.core.sos.SosStore
import app.hopwave.navigation.DeepLinks
import app.hopwave.core.settings.UserSettings
import app.hopwave.ui.media.readPickedImage
import app.hopwave.core.status.StatusSync
import app.hopwave.feature.nearby.withoutHidden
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
