package app.sideping.feature.sos

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.location.LocationProvider
import app.sideping.core.sos.SosAlertView
import app.sideping.core.sos.SosMessaging
import app.sideping.core.sos.SosStore
import app.sideping.service.MessageNotifier
import app.sideping.ui.media.Avatar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class SosUiState(
    val alerts: List<SosAlertView> = emptyList(),
    val contacts: List<Contact> = emptyList(),
    val sending: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class SosViewModel @Inject constructor(
    store: SosStore,
    contacts: ContactRepository,
    private val sos: SosMessaging,
    private val sosStore: SosStore,
    val location: LocationProvider,
    private val notifier: MessageNotifier,
) : ViewModel() {
    private val status = MutableStateFlow(false to (null as String?))

    val state: StateFlow<SosUiState> = combine(store.observeAlerts(), contacts.observeContacts(), status) { a, c, (sending, msg) ->
        SosUiState(a, c, sending, msg)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SosUiState())

    fun send(note: String, recipients: Set<String>, includeLocation: Boolean) = viewModelScope.launch {
        status.value = true to (if (includeLocation) "Getting your location…" else null)
        val loc = if (includeLocation) location.current() else null
        val result = sos.send(note, loc, recipients)
        status.value = false to when (result) {
            is SosMessaging.Result.Sent ->
                if (includeLocation && loc == null) "SOS sent without location (no location fix available)." else "SOS sent."
            SosMessaging.Result.NoRecipients -> "Choose at least one contact."
            SosMessaging.Result.NoteTooLong -> "Note is too long."
            SosMessaging.Result.AlreadyActive -> "You already have an active SOS."
            SosMessaging.Result.NothingToCancel -> null
        }
    }

    fun cancel() = viewModelScope.launch {
        sos.cancel()
        status.value = false to "Your contacts will be told you're safe."
    }

    fun clearResolved() = viewModelScope.launch { sosStore.clearResolvedIncoming() }

    fun onShown() = notifier.clearSos()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SosScreen(onBack: () -> Unit, viewModel: SosViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf(false) }
    val active = state.alerts.firstOrNull { it.outgoing && !it.cancelled }
    val incoming = state.alerts.filter { !it.outgoing }
    val names = state.contacts.associate { it.fingerprint to it.username }
    LifecycleResumeEffect(Unit) {
        viewModel.onShown()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SOS") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(
                        "SOS reaches only your SidePing contacts, and only when a route exists — directly or through " +
                            "phones that relay. It does not contact emergency services. If you can, call your local " +
                            "emergency number.",
                        Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            state.message?.let { item { Text(it, style = MaterialTheme.typography.bodyMedium) } }
            item {
                if (active != null) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Your SOS is active", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                            Text("Delivered to ${active.delivered} of ${active.recipients} contacts", style = MaterialTheme.typography.bodyMedium)
                            if (active.location != null) Text("Location shared: ${formatLocation(active)}", style = MaterialTheme.typography.bodySmall)
                            Button(onClick = viewModel::cancel) { Text("I'm safe — cancel SOS") }
                        }
                    }
                } else {
                    Button(
                        onClick = { confirming = true },
                        enabled = !state.sending && state.contacts.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                    ) {
                        if (state.sending) CircularProgressIndicator(Modifier.size(24.dp), color = MaterialTheme.colorScheme.onError)
                        else Text("Send SOS…", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                    }
                    if (state.contacts.isEmpty()) {
                        Text("You have no contacts yet. Connect to people on the Available tab so an SOS can reach them.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (incoming.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Alerts from your contacts", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (incoming.any { it.cancelled }) TextButton(onClick = viewModel::clearResolved) { Text("Clear resolved") }
                    }
                }
                items(incoming, key = { it.id }) { alert -> IncomingAlert(alert, names[alert.senderId] ?: "A contact") }
            }
        }
    }

    if (confirming) {
        ConfirmSos(
            contacts = state.contacts,
            locationAllowed = viewModel.location.hasPermission(),
            onDismiss = { confirming = false },
            onSend = { note, recipients, withLocation ->
                confirming = false
                viewModel.send(note, recipients, withLocation)
            },
        )
    }
}

@Composable
private fun ConfirmSos(
    contacts: List<Contact>,
    locationAllowed: Boolean,
    onDismiss: () -> Unit,
    onSend: (String, Set<String>, Boolean) -> Unit,
) {
    var note by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(contacts.map { it.fingerprint }.toSet()) }
    var choosing by remember { mutableStateOf(false) }
    var withLocation by remember { mutableStateOf(false) }
    var permissionGranted by remember { mutableStateOf(locationAllowed) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        permissionGranted = result.values.any { it }
        withLocation = permissionGranted
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Send SOS?") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Text(
                        "Goes to ${selected.size} of ${contacts.size} contacts. Not to emergency services.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                item { TextButton(onClick = { choosing = !choosing }) { Text(if (choosing) "Done choosing" else "Choose contacts") } }
                if (choosing) {
                    items(contacts, key = { it.fingerprint }) { c ->
                        val checked = c.fingerprint in selected
                        Row(
                            Modifier.fillMaxWidth().clickable { selected = if (checked) selected - c.fingerprint else selected + c.fingerprint },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Text(c.username)
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it.take(SosMessaging.MAX_NOTE_CHARS) },
                        label = { Text("Note (optional)") },
                        placeholder = { Text("e.g. Injured near the north gate") },
                        maxLines = 3,
                    )
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Include my location", style = MaterialTheme.typography.titleSmall)
                            Text("Shared once with these contacts only. Uses GPS; may take a few seconds.", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = withLocation,
                            onCheckedChange = { on ->
                                if (on && !permissionGranted) {
                                    permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                                } else {
                                    withLocation = on
                                }
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSend(note, selected, withLocation) },
                enabled = selected.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("Send SOS") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun IncomingAlert(alert: SosAlertView, name: String) {
    val context = LocalContext.current
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (alert.cancelled) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Avatar(alert.senderId, name, size = 36.dp)
                Column {
                    Text(if (alert.cancelled) "$name is safe" else "$name needs help", style = MaterialTheme.typography.titleMedium)
                    Text("Sent " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(alert.sentAt)), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (alert.note.isNotBlank()) Text("“${alert.note}”", style = MaterialTheme.typography.bodyLarge)
            if (alert.location != null) {
                Text("Location: ${formatLocation(alert)}", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = {
                    val loc = alert.location
                    val uri = Uri.parse("geo:${loc.latitude},${loc.longitude}?q=${loc.latitude},${loc.longitude}(${Uri.encode(name)})")
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: ActivityNotFoundException) {
                        // No map app installed; coordinates are shown above.
                    }
                }) { Text("Open in map app") }
            } else {
                Text("No location shared", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun formatLocation(a: SosAlertView): String {
    val l = a.location ?: return ""
    return String.format(Locale.US, "%.5f, %.5f (±%.0f m)", l.latitude, l.longitude, l.accuracyMeters)
}
