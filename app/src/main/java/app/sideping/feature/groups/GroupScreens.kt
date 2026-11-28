package app.sideping.feature.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.groups.Group
import app.sideping.core.groups.GroupChatMessage
import app.sideping.core.groups.GroupMessaging
import app.sideping.core.groups.GroupStore
import app.sideping.core.identity.IdentityRepository
import app.sideping.core.messaging.MessagingEngine
import app.sideping.service.MessageNotifier
import app.sideping.service.VisibleChat
import app.sideping.ui.media.Avatar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

/** Group placeholder avatar. */
@Composable
fun GroupAvatar(size: Dp = 44.dp) {
    Box(
        Modifier.size(size).background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.Groups, null, tint = MaterialTheme.colorScheme.onTertiaryContainer) }
}

private fun resultMessage(r: GroupMessaging.Result): String? = when (r) {
    is GroupMessaging.Result.Ok -> null
    GroupMessaging.Result.Empty -> null
    GroupMessaging.Result.TooLong -> "Message is too long"
    GroupMessaging.Result.InvalidName -> "Give the group a name (up to ${GroupMessaging.MAX_NAME_CHARS} characters)"
    GroupMessaging.Result.InvalidMembers -> "Choose at least one contact"
    GroupMessaging.Result.TooManyMembers -> "Groups can have up to ${GroupMessaging.MAX_MEMBERS} members"
    GroupMessaging.Result.NotAdmin -> "Only the group's creator can do that"
    GroupMessaging.Result.NotMember -> "You're not in this group"
}

// New group

@HiltViewModel
class NewGroupViewModel @Inject constructor(
    contacts: ContactRepository,
    private val groups: GroupMessaging,
) : ViewModel() {
    val contacts: StateFlow<List<Contact>> = contacts.observeContacts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val error = MutableStateFlow<String?>(null)
    val created = MutableStateFlow<String?>(null)

    fun create(name: String, members: Set<String>) = viewModelScope.launch {
        when (val r = groups.createGroup(name, members)) {
            is GroupMessaging.Result.Ok -> created.value = r.id
            else -> error.value = resultMessage(r)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewGroupScreen(onBack: () -> Unit, onCreated: (String) -> Unit, viewModel: NewGroupViewModel = hiltViewModel()) {
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val created by viewModel.created.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(created) { created?.let(onCreated) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("New group") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(GroupMessaging.MAX_NAME_CHARS) },
                label = { Text("Group name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Pick people you've connected with. Each message is encrypted separately for every member. " +
                    "Members who haven't met each other get each other's messages once they meet.",
                style = MaterialTheme.typography.bodySmall,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.weight(1f)) {
                if (contacts.isEmpty()) item { Text("No contacts yet — connect to someone on the Available tab first.") }
                items(contacts, key = { it.fingerprint }) { c ->
                    val checked = c.fingerprint in selected
                    Row(
                        Modifier.fillMaxWidth().clickable { selected = if (checked) selected - c.fingerprint else selected + c.fingerprint }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Avatar(c.fingerprint, c.username, size = 36.dp)
                        Text(c.username, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            Text("${selected.size + 1} of ${GroupMessaging.MAX_MEMBERS} members (including you)", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { viewModel.create(name, selected) }, enabled = name.isNotBlank() && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text("Create group")
            }
        }
    }
}

// Group chat

data class GroupChatUiState(
    val group: Group? = null,
    val me: String = "",
    val messages: List<GroupChatMessage> = emptyList(),
    val draft: String = "",
    val error: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class GroupChatViewModel @Inject constructor(
    savedState: SavedStateHandle,
    store: GroupStore,
    identity: IdentityRepository,
    private val groups: GroupMessaging,
    private val groupStore: GroupStore,
    private val visibleChat: VisibleChat,
    private val notifier: MessageNotifier,
) : ViewModel() {
    val groupId: String = checkNotNull(savedState["groupId"])
    private val ui = MutableStateFlow(Pair("", null as String?))
    private val me = identity.observeLocalIdentity().filterNotNull().map { it.fingerprint }

    val state: StateFlow<GroupChatUiState> = combine(
        store.observeGroups().map { list -> list.firstOrNull { it.id == groupId } },
        me,
        me.flatMapLatest { store.observeMessages(groupId, it) },
        ui,
    ) { group, myId, msgs, (draft, error) -> GroupChatUiState(group, myId, msgs, draft, error) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupChatUiState())

    fun onDraftChange(text: String) = ui.update { it.copy(first = text.take(MessagingEngine.MAX_TEXT_CHARS), second = null) }

    fun send() = viewModelScope.launch {
        when (val r = groups.sendText(groupId, ui.value.first)) {
            is GroupMessaging.Result.Ok -> ui.value = "" to null
            else -> ui.update { it.copy(second = resultMessage(r)) }
        }
    }

    fun markRead() = viewModelScope.launch { groupStore.markRead(groupId, state.value.me.ifEmpty { return@launch }) }

    fun onShown() {
        visibleChat.peer.value = key
        notifier.clear(key)
    }

    fun onHidden() {
        if (visibleChat.peer.value == key) visibleChat.peer.value = null
    }

    private val key get() = MessageNotifier.groupKey(groupId)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupChatScreen(onBack: () -> Unit, onInfo: () -> Unit, viewModel: GroupChatViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val group = state.group
    val listState = rememberLazyListState()
    LifecycleResumeEffect(Unit) {
        viewModel.onShown()
        onPauseOrDispose { viewModel.onHidden() }
    }
    LaunchedEffect(state.messages.size, state.me) {
        viewModel.markRead()
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }
    val names = group?.members?.associate { it.fingerprint to it.username }.orEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(Modifier.clickable(onClick = onInfo), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GroupAvatar(36.dp)
                        Column {
                            Text(group?.name ?: "Group")
                            Text("${group?.members?.size ?: 0} members", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = onInfo) { Icon(Icons.Filled.Info, "Group info") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            if (group?.left == true) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Text("You're no longer in this group.", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.messages, key = { it.message.id }) { m ->
                    GroupBubble(m, senderName = names[m.senderId] ?: "Former member")
                }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = viewModel::onDraftChange,
                    placeholder = { Text("Message") },
                    enabled = group?.left == false,
                    maxLines = 5,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { viewModel.send() }, enabled = group?.left == false && state.draft.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Send")
                }
            }
        }
    }
}

@Composable
private fun GroupBubble(m: GroupChatMessage, senderName: String) {
    val msg = m.message
    Box(Modifier.fillMaxWidth(), contentAlignment = if (msg.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
            if (!msg.outgoing) Avatar(m.senderId, senderName, size = 28.dp)
            Column(
                Modifier
                    .widthIn(max = 280.dp)
                    .background(
                        if (msg.outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(16.dp),
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                if (!msg.outgoing) Text(senderName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(msg.body, style = MaterialTheme.typography.bodyLarge)
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(msg.createdAt)) +
                        if (msg.outgoing) " · " + groupStatus(m) else "",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

/** "Delivered" here means confirmed by that member's own receipt (same rule as 1:1). */
fun groupStatus(m: GroupChatMessage): String = when {
    m.recipients == 0 -> "Sent"
    m.delivered == m.recipients -> "Delivered to all"
    m.delivered == 0 -> "Waiting for members"
    else -> "Delivered to ${m.delivered} of ${m.recipients}"
}

// Group info

data class GroupInfoUiState(val group: Group? = null, val me: String = "", val contacts: List<Contact> = emptyList(), val error: String? = null)

@HiltViewModel
class GroupInfoViewModel @Inject constructor(
    savedState: SavedStateHandle,
    store: GroupStore,
    identity: IdentityRepository,
    contacts: ContactRepository,
    private val groups: GroupMessaging,
) : ViewModel() {
    val groupId: String = checkNotNull(savedState["groupId"])
    private val error = MutableStateFlow<String?>(null)

    val state: StateFlow<GroupInfoUiState> = combine(
        store.observeGroups().map { list -> list.firstOrNull { it.id == groupId } },
        identity.observeLocalIdentity().filterNotNull().map { it.fingerprint },
        contacts.observeContacts(),
        error,
    ) { g, me, c, e -> GroupInfoUiState(g, me, c, e) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupInfoUiState())

    private fun run(block: suspend () -> GroupMessaging.Result) = viewModelScope.launch { error.value = resultMessage(block()) }

    fun add(fingerprints: Set<String>) = run { groups.addMembers(groupId, fingerprints) }
    fun remove(fingerprint: String) = run { groups.removeMembers(groupId, listOf(fingerprint)) }
    fun rename(name: String) = run { groups.rename(groupId, name) }
    fun leave() = run { groups.leave(groupId) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupInfoScreen(onBack: () -> Unit, viewModel: GroupInfoViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val group = state.group
    val isAdmin = group != null && group.adminId == state.me && !group.left
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    val contactNames = state.contacts.associate { it.fingerprint to it }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(group?.name ?: "Group") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(
                    "Messages are encrypted separately for each member. You receive messages only from members " +
                        "you've met; anything from or to someone you haven't met waits until you meet them.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            state.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            if (isAdmin) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { adding = true }) { Text("Add members") }
                        OutlinedButton(onClick = { renaming = true }) { Text("Rename") }
                    }
                }
            }
            item { Text("${group?.members?.size ?: 0} members", style = MaterialTheme.typography.titleMedium) }
            items(group?.members.orEmpty(), key = { it.fingerprint }) { member ->
                val me = member.fingerprint == state.me
                val met = me || member.fingerprint in contactNames
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(member.fingerprint, member.username, size = 36.dp)
                    Column(Modifier.weight(1f)) {
                        Text(if (me) "${member.username} (you)" else member.username, style = MaterialTheme.typography.titleSmall)
                        Text(
                            listOfNotNull(
                                "Creator".takeIf { member.fingerprint == group?.adminId },
                                if (!met) "Not met yet" else if (contactNames[member.fingerprint]?.verified == true) "Verified" else null,
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (isAdmin && !me) TextButton(onClick = { viewModel.remove(member.fingerprint) }) { Text("Remove") }
                }
            }
            if (group != null && !isAdmin && !group.left) {
                item { OutlinedButton(onClick = viewModel::leave) { Text("Leave group") } }
            }
        }
    }

    if (adding && group != null) {
        var picked by remember { mutableStateOf(emptySet<String>()) }
        val candidates = state.contacts.filter { !group.isMember(it.fingerprint) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add members") },
            text = {
                LazyColumn {
                    if (candidates.isEmpty()) item { Text("All your contacts are already in this group.") }
                    items(candidates, key = { it.fingerprint }) { c ->
                        val checked = c.fingerprint in picked
                        Row(
                            Modifier.fillMaxWidth().clickable { picked = if (checked) picked - c.fingerprint else picked + c.fingerprint },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Text(c.username)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.add(picked); adding = false }, enabled = picked.isNotEmpty()) { Text("Add") } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
        )
    }
    if (renaming && group != null) {
        var name by remember { mutableStateOf(group.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename group") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(GroupMessaging.MAX_NAME_CHARS) }, singleLine = true) },
            confirmButton = { TextButton(onClick = { viewModel.rename(name); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
}
