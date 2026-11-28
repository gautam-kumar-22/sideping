package app.sideping.feature.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sideping.core.database.entity.DeliveryState
import app.sideping.core.messaging.ChatMessage
import app.sideping.core.messaging.MessageKind
import app.sideping.ui.media.Avatar
import app.sideping.ui.media.MessagePhoto
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onBack: () -> Unit, onVerify: (String) -> Unit, viewModel: ChatViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val name = state.contact?.username ?: "Contact"
    var menuOpen by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var viewing by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(viewModel::sendImage)
    }

    LifecycleResumeEffect(Unit) {
        viewModel.onShown()
        onPauseOrDispose { viewModel.onHidden() }
    }

    // Mark incoming messages read while the chat is on screen, and keep the newest in view.
    LaunchedEffect(state.messages.size) {
        viewModel.markRead()
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        Modifier.clickable { onVerify(viewModel.peer) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                    Avatar(viewModel.peer, name, size = 36.dp)
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(name)
                            if (state.contact?.verified == true) {
                                Icon(Icons.Filled.Verified, "Verified", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text(
                            when {
                                state.blocked -> "Blocked"
                                state.connected -> "Connected nearby"
                                else -> "Not nearby — messages wait, or travel via phones that relay"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, "More") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(if (state.contact?.verified == true) "Safety number" else "Verify safety number") },
                            onClick = { menuOpen = false; onVerify(viewModel.peer) },
                        )
                        DropdownMenuItem(
                            text = { Text(if (state.blocked) "Unblock" else "Block") },
                            onClick = { menuOpen = false; viewModel.setBlocked(!state.blocked) },
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            if (state.contact?.verified == false) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().clickable { onVerify(viewModel.peer) }) {
                    Text(
                        "You haven't verified $name's safety number yet. Tap to compare.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.messages, key = { it.id }) { Bubble(it, onOpenPhoto = { viewing = it }) }
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = !state.blocked,
                ) {
                    Icon(Icons.Filled.Image, "Send a photo")
                }
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = viewModel::onDraftChange,
                    placeholder = { Text(if (state.blocked) "Blocked" else "Message") },
                    enabled = !state.blocked,
                    maxLines = 5,
                    modifier = Modifier.weight(1f).testTag("message_input"),
                )
                IconButton(
                    onClick = viewModel::send,
                    enabled = !state.blocked && state.draft.isNotBlank(),
                    modifier = Modifier.testTag("send_button"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, "Send")
                }
            }
        }
    }

    viewing?.let { id ->
        Dialog(onDismissRequest = { viewing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black).clickable { viewing = null }, contentAlignment = Alignment.Center) {
                MessagePhoto(id, maxDimension = 2048) { image ->
                    if (image != null) Image(image, "Photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun Bubble(message: ChatMessage, onOpenPhoto: (String) -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (message.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .background(
                    if (message.outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(16.dp),
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (message.kind == MessageKind.IMAGE) {
                MessagePhoto(message.id, maxDimension = 600) { image ->
                    if (image != null) {
                        Image(
                            image,
                            contentDescription = "Photo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.heightIn(max = 280.dp).clip(RoundedCornerShape(10.dp)).clickable { onOpenPhoto(message.id) },
                        )
                    } else {
                        Text("Photo unavailable", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else {
                Text(message.body, style = MaterialTheme.typography.bodyLarge)
            }
            Text(
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(message.createdAt)) +
                    (if (message.outgoing) " · " + statusLabel(message.state) else ""),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** Honest delivery labels (spec §8.3): "Delivered" only after the recipient's authenticated receipt. */
fun statusLabel(state: DeliveryState): String = when (state) {
    DeliveryState.QUEUED -> "Waiting to send"
    DeliveryState.RELAYED -> "Passed to a nearby phone"
    DeliveryState.SENT_TO_PEER, DeliveryState.PENDING_UNKNOWN -> "Sent · not confirmed"
    DeliveryState.DELIVERED -> "Delivered"
    DeliveryState.READ -> "Read"
    DeliveryState.EXPIRED, DeliveryState.FAILED -> "Not delivered"
}
