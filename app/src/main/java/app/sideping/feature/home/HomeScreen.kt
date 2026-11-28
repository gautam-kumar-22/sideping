package app.sideping.feature.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sideping.core.groups.Group
import app.sideping.core.identity.Fingerprint
import app.sideping.core.messaging.ConversationSummary
import app.sideping.core.messaging.MessageKind
import app.sideping.core.messaging.MessagingEngine
import app.sideping.core.transport.ConnectionState
import app.sideping.feature.contacts.ContactsScreen
import app.sideping.feature.groups.GroupAvatar
import app.sideping.feature.map.MapScreen
import app.sideping.feature.nearby.NearbyScreen
import app.sideping.feature.settings.SettingsScreen
import app.sideping.ui.TabHeader
import app.sideping.ui.media.Avatar

private enum class HomeTab(val label: String, val icon: ImageVector) {
    AVAILABLE("Available", Icons.Filled.Wifi),
    CONTACTS("Contacts", Icons.Filled.People),
    CHATS("Chats", Icons.AutoMirrored.Filled.Chat),
    GROUP("Group", Icons.Filled.Group),
    MAP("Location", Icons.Filled.LocationOn),
    SETTINGS("Settings", Icons.Filled.Settings),
}

@Composable
fun HomeScreen(
    onVerify: (String) -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenNetwork: () -> Unit,
    onOpenBlocked: () -> Unit,
    onOpenGroup: (String) -> Unit,
    onNewGroup: () -> Unit,
    onOpenSos: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val showAvailable by viewModel.showAvailable.collectAsStateWithLifecycle()
    LaunchedEffect(showAvailable) {
        if (showAvailable) {
            tab = HomeTab.AVAILABLE.ordinal
            viewModel.availableShown()
        }
    }
    val showMap by viewModel.showMap.collectAsStateWithLifecycle()
    LaunchedEffect(showMap) {
        if (showMap) {
            tab = HomeTab.MAP.ordinal
            viewModel.mapShown()
        }
    }
    val requests = state.network.peers.count { it.incoming && it.state == ConnectionState.AWAITING_ACCEPTANCE }
    val unreadChats = state.contacts.sumOf { state.summaries[it.fingerprint]?.unread ?: 0 }
    val unreadGroups = state.groups.sumOf { state.summaries["group:${it.id}"]?.unread ?: 0 }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(viewModel::setPhoto)
    }

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                HomeTab.entries.forEachIndexed { i, t ->
                    val badge = when (t) {
                        HomeTab.AVAILABLE -> requests
                        HomeTab.CHATS -> unreadChats
                        HomeTab.GROUP -> unreadGroups
                        else -> 0
                    }
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = {
                            if (badge > 0) {
                                BadgedBox(badge = { Badge { Text(badge.toString()) } }) { Icon(t.icon, null) }
                            } else {
                                Icon(t.icon, null)
                            }
                        },
                        label = { Text(t.label, fontSize = 11.sp, maxLines = 1) },
                        alwaysShowLabel = true,
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            when (HomeTab.entries[tab]) {
                HomeTab.AVAILABLE -> NearbyScreen(onVerify = onVerify, onOpenChat = onOpenChat)
                HomeTab.CONTACTS -> ContactsScreen(onOpenChat = onOpenChat, onVerify = onVerify)
                HomeTab.CHATS -> Chats(state, onOpenChat, onOpenSos)
                HomeTab.GROUP -> Groups(state, onOpenGroup, onNewGroup)
                HomeTab.MAP -> MapScreen()
                HomeTab.SETTINGS -> SettingsScreen(
                    onOpenBlocked = onOpenBlocked,
                    onOpenNetwork = onOpenNetwork,
                    profile = {
                        Profile(
                            state,
                            onPickPhoto = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            onRemovePhoto = viewModel::removePhoto,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun Chats(state: HomeUiState, onOpenChat: (String) -> Unit, onOpenSos: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TabHeader("Chats") {
            Button(
                onClick = onOpenSos,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.padding(end = 8.dp),
            ) { Text("SOS", fontWeight = FontWeight.Bold) }
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.activeSosFrom.isNotEmpty()) {
                item {
                    Card(
                        Modifier.fillMaxWidth().clickable(onClick = onOpenSos),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Text(
                            "SOS from ${state.activeSosFrom.joinToString()} — tap for details",
                            Modifier.padding(16.dp),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }
            if (state.contacts.isEmpty()) {
                item { Empty(Icons.AutoMirrored.Filled.Chat, "No chats yet", "Connect to someone on the Available tab. Once their identity is checked you can message them.") }
                return@LazyColumn
            }
            val connected = state.network.peers.filter { it.state == ConnectionState.CONNECTED }.mapNotNull { it.fingerprint }.toSet()
            val online = state.network.peers
                .filter { it.state != ConnectionState.DISCONNECTED && it.state != ConnectionState.FAILED }
                .mapNotNull { it.contactFingerprint }
                .toSet()
            items(state.contacts, key = { it.fingerprint }) { contact ->
                ChatCard(
                    onClick = { onOpenChat(contact.fingerprint) },
                    avatar = { Avatar(contact.fingerprint, contact.username, size = 44.dp) },
                    title = contact.username,
                    verified = contact.verified,
                    badge = when (contact.fingerprint) {
                        in connected -> "· connected"
                        in online -> "· online nearby"
                        else -> null
                    },
                    summary = state.summaries[contact.fingerprint],
                )
            }
        }
    }
}

@Composable
private fun Groups(state: HomeUiState, onOpenGroup: (String) -> Unit, onNewGroup: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TabHeader("Groups", subtitle = "Each message goes to every member separately, end-to-end encrypted") {
            IconButton(onClick = onNewGroup, enabled = state.contacts.isNotEmpty()) { Icon(Icons.Filled.GroupAdd, "New group") }
        }
        val groups = state.groups.sortedByDescending { state.summaries["group:${it.id}"]?.lastMessage?.createdAt ?: Long.MIN_VALUE }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (groups.isEmpty()) {
                item {
                    Empty(
                        Icons.Filled.Group,
                        "No groups yet",
                        if (state.contacts.isEmpty()) "Connect to people first, then create a group with them." else "Tap the + button above to create one.",
                    )
                }
                if (state.contacts.isNotEmpty()) item { Button(onClick = onNewGroup) { Text("New group") } }
                return@LazyColumn
            }
            items(groups, key = { it.id }) { group: Group ->
                ChatCard(
                    onClick = { onOpenGroup(group.id) },
                    avatar = { GroupAvatar() },
                    title = group.name,
                    verified = false,
                    badge = if (group.left) "· left" else "· ${group.members.size} members",
                    summary = state.summaries["group:${group.id}"],
                )
            }
        }
    }
}

@Composable
private fun ChatCard(
    onClick: () -> Unit,
    avatar: @Composable () -> Unit,
    title: String,
    verified: Boolean,
    badge: String?,
    summary: ConversationSummary?,
) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            avatar()
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (verified) Icon(Icons.Filled.Verified, "Verified", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    badge?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                }
                Text(
                    summary?.lastMessage?.let {
                        (if (it.outgoing) "You: " else "") + if (it.kind == MessageKind.IMAGE) MessagingEngine.PHOTO_PREVIEW else it.body
                    } ?: "No messages yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val unread = summary?.unread ?: 0
            if (unread > 0) Badge { Text(unread.toString()) }
        }
    }
}

@Composable
private fun Empty(icon: ImageVector, title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(72.dp))
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Profile(state: HomeUiState, onPickPhoto: () -> Unit, onRemovePhoto: () -> Unit) {
    val id = state.identity ?: return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Avatar(id.fingerprint, id.displayName, size = 72.dp, modifier = Modifier.clickable(onClick = onPickPhoto))
                Column {
                    Text(id.displayName, style = MaterialTheme.typography.headlineSmall)
                    Row {
                        TextButton(onClick = onPickPhoto) { Text(if (state.hasPhoto) "Change photo" else "Add photo") }
                        if (state.hasPhoto) TextButton(onClick = onRemovePhoto) { Text("Remove") }
                    }
                }
            }
            Text(
                "Your photo is shared only with phones you connect to after the identity check. " +
                    "It's resized and hidden details like location are removed before sharing.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.photoError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Text("Security fingerprint", style = MaterialTheme.typography.labelLarge)
            Text(Fingerprint.grouped(id.fingerprint), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}
