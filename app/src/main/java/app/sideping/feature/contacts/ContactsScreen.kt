package app.sideping.feature.contacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.People
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sideping.feature.nearby.ContactCard
import app.sideping.feature.nearby.NearbyViewModel
import app.sideping.feature.nearby.actions
import app.sideping.ui.TabHeader

/** Everyone you've connected to: online first, then by when they were last seen nearby. */
@Composable
fun ContactsScreen(
    onOpenChat: (String) -> Unit,
    onVerify: (String) -> Unit,
    viewModel: NearbyViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        val online = state.contacts.count { it.online }
        TabHeader("Contacts", subtitle = "${state.contacts.size} contacts · $online online nearby")
        if (state.contacts.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Filled.People, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(72.dp))
                Spacer(Modifier.height(16.dp))
                Text("No contacts yet", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(
                    "People you connect to on the Available tab appear here, and SidePing reconnects to them automatically.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(state.contacts, key = { it.contact.fingerprint }) { presence ->
                val fp = presence.contact.fingerprint
                ContactCard(
                    presence = presence,
                    reconnecting = fp in state.network.reconnecting,
                    manual = fp in state.network.manuallyDisconnected,
                    busy = fp in state.busy,
                    actions = presence.peer.actions(viewModel, onVerify = { onVerify(fp) }, onMessage = { onOpenChat(fp) }),
                    onClick = { onOpenChat(fp) },
                )
            }
        }
    }
}
