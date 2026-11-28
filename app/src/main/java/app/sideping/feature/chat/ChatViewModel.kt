package app.sideping.feature.chat

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.messaging.ChatMessage
import app.sideping.core.messaging.MessageStore
import app.sideping.core.messaging.MessagingEngine
import app.sideping.core.networking.SecureChannel
import app.sideping.service.MessageNotifier
import app.sideping.service.VisibleChat
import app.sideping.ui.media.readPickedImage
import app.sideping.core.status.StatusSync
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChatUiState(
    val contact: Contact? = null,
    val messages: List<ChatMessage> = emptyList(),
    val connected: Boolean = false,
    val blocked: Boolean = false,
    val draft: String = "",
    val error: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    contacts: ContactRepository,
    identity: IdentityRepository,
    store: MessageStore,
    channel: SecureChannel,
    private val engine: MessagingEngine,
    private val visibleChat: VisibleChat,
    private val notifier: MessageNotifier,
    statusSync: StatusSync,
) : ViewModel() {
    val peer: String = checkNotNull(savedState["fingerprint"])
    private val local = MutableStateFlow(LocalUi())

    private data class LocalUi(val draft: String = "", val error: String? = null)

    private val messages = identity.observeLocalIdentity().filterNotNull()
        .flatMapLatest { me -> store.observeConversation(peer, me.fingerprint) }

    val state: StateFlow<ChatUiState> = combine(
        contacts.observeContacts().map { list -> list.firstOrNull { it.fingerprint == peer } },
        messages,
        // A contact who chose Invisible is shown as not nearby, even while connected.
        combine(channel.connectedPeers, statusSync.invisible.onStart { emit(emptySet()) }) { up, hidden -> peer in up && peer !in hidden },
        store.observeBlocked().map { peer in it },
        local,
    ) { contact, msgs, connected, blocked, ui ->
        ChatUiState(contact, msgs, connected, blocked, ui.draft, ui.error)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatUiState())

    fun onDraftChange(text: String) = local.update { it.copy(draft = text.take(MessagingEngine.MAX_TEXT_CHARS), error = null) }

    fun send() {
        val text = local.value.draft
        viewModelScope.launch {
            when (engine.send(peer, text)) {
                is MessagingEngine.SendResult.Accepted -> local.update { it.copy(draft = "", error = null) }
                MessagingEngine.SendResult.Empty -> Unit
                MessagingEngine.SendResult.TooLong -> local.update { it.copy(error = "Message is too long") }
                MessagingEngine.SendResult.Blocked -> local.update { it.copy(error = "Unblock this contact to send messages") }
                MessagingEngine.SendResult.Invalid -> Unit
            }
        }
    }

    fun sendImage(uri: Uri) {
        viewModelScope.launch {
            val bytes = readPickedImage(context, uri)
            val result = bytes?.let { engine.sendImage(peer, it) }
            local.update {
                it.copy(
                    error = when (result) {
                        is MessagingEngine.SendResult.Accepted -> null
                        MessagingEngine.SendResult.Blocked -> "Unblock this contact to send messages"
                        else -> "That image couldn't be used"
                    },
                )
            }
        }
    }

    /** Called while the chat is visible and new messages arrive. */
    fun markRead() = viewModelScope.launch { engine.markRead(peer) }

    /** The chat is on screen: suppress and clear its notifications. */
    fun onShown() {
        visibleChat.peer.value = peer
        notifier.clear(peer)
    }

    fun onHidden() {
        if (visibleChat.peer.value == peer) visibleChat.peer.value = null
    }

    fun setBlocked(blocked: Boolean) = viewModelScope.launch { engine.setBlocked(peer, blocked) }
}
