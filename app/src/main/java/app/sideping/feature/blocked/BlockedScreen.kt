package app.sideping.feature.blocked

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.sideping.core.contacts.ContactRepository
import app.sideping.core.messaging.MessageStore
import app.sideping.core.messaging.MessagingEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BlockedRow(val fingerprint: String, val name: String)

@HiltViewModel
class BlockedViewModel @Inject constructor(
    store: MessageStore,
    contacts: ContactRepository,
    private val engine: MessagingEngine,
) : ViewModel() {
    val rows: StateFlow<List<BlockedRow>> = combine(store.observeBlocked(), contacts.observeContacts()) { blocked, list ->
        val names = list.associate { it.fingerprint to it.username }
        blocked.map { BlockedRow(it, names[it] ?: "Unknown contact") }.sortedBy { it.name.lowercase() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun unblock(fingerprint: String) = viewModelScope.launch { engine.setBlocked(fingerprint, false) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockedScreen(onBack: () -> Unit, viewModel: BlockedViewModel = hiltViewModel()) {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Blocked contacts") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rows.isEmpty()) {
                item {
                    Text(
                        "Nobody is blocked. Blocked contacts can't connect to you and their messages are dropped.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(rows, key = { it.fingerprint }) { row ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { viewModel.unblock(row.fingerprint) }) { Text("Unblock") }
                    }
                }
            }
        }
    }
}
