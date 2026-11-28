package app.sideping.feature.verify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.contacts.Contact
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.contacts.SafetyNumbers
import app.sideping.core.identity.IdentityKeyStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import javax.inject.Named

data class VerifyUiState(val contact: Contact? = null, val safetyNumber: String? = null)

@HiltViewModel
class VerifyViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val contacts: ContactRepository,
    private val identityKeys: IdentityKeyStore,
    @Named(IO_DISPATCHER) private val io: CoroutineDispatcher,
) : ViewModel() {
    private val fingerprint: String = checkNotNull(savedState["fingerprint"])
    private val safetyNumber = MutableStateFlow<String?>(null)

    val state: StateFlow<VerifyUiState> =
        combine(contacts.observeContacts().map { list -> list.firstOrNull { it.fingerprint == fingerprint } }, safetyNumber) { c, n ->
            VerifyUiState(c, n)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VerifyUiState())

    init {
        viewModelScope.launch {
            val contact = contacts.get(fingerprint) ?: return@launch
            val local = identityKeys.publicKey() ?: return@launch
            // 5200 SHA-512 iterations per side: keep it off the main thread.
            safetyNumber.value = withContext(io) { SafetyNumbers.compute(local, contact.identityKey) }
        }
    }

    fun markVerified() = viewModelScope.launch { contacts.markVerified(fingerprint) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerifyScreen(onBack: () -> Unit, viewModel: VerifyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showMismatch by remember { mutableStateOf(false) }
    val name = state.contact?.username ?: "this contact"

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Verify $name") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Meet $name in person and compare this number with the one on their phone. If every digit " +
                    "matches, nobody nearby is impersonating either of you.",
                style = MaterialTheme.typography.bodyLarge,
            )
            Card(Modifier.fillMaxWidth()) {
                val number = state.safetyNumber
                Text(
                    if (number == null) "Calculating…" else SafetyNumbers.grouped(number).chunked(4).joinToString("\n") { it.joinToString("  ") },
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(20.dp).testTag("safety_number"),
                )
            }
            val contact = state.contact
            if (contact?.verified == true) {
                Text(
                    "Verified" + (contact.verifiedAt?.let { " on " + DateFormat.getDateInstance().format(Date(it)) } ?: ""),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleMedium,
                )
            } else {
                Button(onClick = viewModel::markVerified, enabled = state.safetyNumber != null && contact != null) {
                    Text("Numbers match — mark as verified")
                }
                OutlinedButton(onClick = { showMismatch = true }) { Text("Numbers don't match") }
            }
        }
    }

    if (showMismatch) {
        AlertDialog(
            onDismissRequest = { showMismatch = false },
            confirmButton = { TextButton(onClick = { showMismatch = false; onBack() }) { Text("OK") } },
            title = { Text("Don't trust this connection") },
            text = {
                Text(
                    "If the numbers differ, you may be connected to someone pretending to be $name. " +
                        "Disconnect, move closer to the person you know, and connect again.",
                )
            },
        )
    }
}
