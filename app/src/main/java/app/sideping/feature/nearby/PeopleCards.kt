package app.sideping.feature.nearby

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sideping.core.transport.ConnectionState
import app.sideping.ui.media.Avatar
import app.sideping.ui.theme.StatusColors

/** Actions on a person or device; each card shows only the ones that apply. */
class PeerActions(
    val onConnect: () -> Unit = {},
    val onAccept: () -> Unit = {},
    val onReject: () -> Unit = {},
    val onDisconnect: () -> Unit = {},
    val onVerify: () -> Unit = {},
    val onMessage: () -> Unit = {},
)

@Composable
internal fun OnlineDot(online: Boolean, busy: Boolean = false, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(
                when {
                    online && busy -> StatusColors.Busy
                    online -> StatusColors.Online
                    else -> MaterialTheme.colorScheme.outlineVariant
                },
            ),
    )
}

@Composable
internal fun BusyChip() {
    Text(
        "Busy",
        color = Color.Black,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(StatusColors.Busy)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun PersonCard(content: @Composable () -> Unit, onClick: (() -> Unit)? = null) {
    Card(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
internal fun ContactCard(
    presence: ContactPresence,
    reconnecting: Boolean,
    manual: Boolean,
    busy: Boolean,
    actions: PeerActions,
    onClick: (() -> Unit)? = null,
) {
    val contact = presence.contact
    val peer = presence.peer
    PersonCard(onClick = onClick, content = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box {
                Avatar(contact.fingerprint, contact.username, size = 44.dp)
                OnlineDot(presence.online, busy, Modifier.align(Alignment.BottomEnd))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(contact.username, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (contact.verified) {
                        Icon(Icons.Filled.Verified, "Verified", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                    if (busy && presence.online) BusyChip()
                }
                Text(
                    contactStatus(presence, reconnecting, manual),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (contact.nameConflict) NameWarning()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when (peer?.state) {
                ConnectionState.CONNECTED -> {
                    Button(onClick = actions.onMessage) { Text("Message") }
                    OutlinedButton(onClick = actions.onVerify) { Text(if (contact.verified) "Safety number" else "Verify") }
                    TextButton(onClick = actions.onDisconnect) { Text("Disconnect") }
                }
                ConnectionState.AWAITING_ACCEPTANCE -> {
                    Button(onClick = actions.onAccept) { Text("Accept") }
                    TextButton(onClick = actions.onReject) { Text("Decline") }
                }
                ConnectionState.CONNECTING, ConnectionState.AUTHENTICATING -> CircularProgressIndicator(Modifier.size(24.dp))
                ConnectionState.FOUND, ConnectionState.DISCONNECTED, ConnectionState.FAILED -> {
                    Button(onClick = actions.onConnect) { Text(if (peer.state == ConnectionState.FOUND) "Connect" else "Try again") }
                    TextButton(onClick = actions.onMessage) { Text("Message") }
                }
                null -> TextButton(onClick = actions.onMessage) { Text("Message") }
            }
        }
    })
}

@Composable
internal fun PeerCard(row: NearbyRow, actions: PeerActions) {
    val peer = row.peer
    val contact = row.contact
    PersonCard(content = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box {
                // Photos exist only for authenticated peers; others get a letter placeholder.
                Avatar(peer.fingerprint, peer.username ?: peer.deviceCode, size = 44.dp)
                OnlineDot(peer.state != ConnectionState.DISCONNECTED && peer.state != ConnectionState.FAILED, modifier = Modifier.align(Alignment.BottomEnd))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(peer.username ?: "Device ${peer.deviceCode}", style = MaterialTheme.typography.titleMedium)
                    if (contact?.verified == true) {
                        Icon(Icons.Filled.Verified, "Verified", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                }
                Text(statusText(row), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (contact?.nameConflict == true) NameWarning()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when (peer.state) {
                ConnectionState.FOUND, ConnectionState.DISCONNECTED, ConnectionState.FAILED ->
                    Button(onClick = actions.onConnect) { Text(if (peer.state == ConnectionState.FOUND) "Connect" else "Try again") }
                ConnectionState.AWAITING_ACCEPTANCE -> {
                    Button(onClick = actions.onAccept) { Text("Accept") }
                    TextButton(onClick = actions.onReject) { Text("Decline") }
                }
                ConnectionState.CONNECTING, ConnectionState.AUTHENTICATING -> CircularProgressIndicator(Modifier.size(24.dp))
                ConnectionState.CONNECTED -> {
                    Button(onClick = actions.onMessage) { Text("Message") }
                    OutlinedButton(onClick = actions.onVerify) { Text(if (contact?.verified == true) "Safety number" else "Verify") }
                    TextButton(onClick = actions.onDisconnect) { Text("Disconnect") }
                }
            }
        }
    })
}

@Composable
private fun NameWarning() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error)
        Text(
            "You've verified a different person with this name. This may not be who you think.",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

internal fun statusText(row: NearbyRow): String = when (row.peer.state) {
    ConnectionState.FOUND -> "Online now · not connected"
    ConnectionState.AWAITING_ACCEPTANCE -> "Wants to connect with you"
    ConnectionState.CONNECTING -> "Connecting…"
    ConnectionState.AUTHENTICATING -> "Checking identity…"
    ConnectionState.CONNECTED ->
        if (row.contact?.verified == true) "Connected · identity verified" else "Connected · identity not verified yet"
    ConnectionState.DISCONNECTED -> "Disconnected"
    ConnectionState.FAILED -> row.peer.failure ?: "Connection failed"
}

internal fun contactStatus(presence: ContactPresence, reconnecting: Boolean, manual: Boolean): String {
    val peer = presence.peer
    val seen = presence.lastSeen?.let { "last seen ${ago(it)}" }
    return when (peer?.state) {
        ConnectionState.CONNECTED ->
            if (presence.contact.verified) "Online · connected · identity verified" else "Online · connected · not verified yet"
        ConnectionState.AWAITING_ACCEPTANCE -> "Online · wants to connect with you"
        ConnectionState.CONNECTING -> "Online · connecting…"
        ConnectionState.AUTHENTICATING -> "Online · checking identity…"
        ConnectionState.FOUND -> when {
            manual -> "Online nearby · disconnected · tap Connect to ask them"
            reconnecting -> "Online nearby · connecting shortly…"
            else -> "Online nearby · not connected"
        }
        ConnectionState.DISCONNECTED, ConnectionState.FAILED -> when {
            reconnecting -> "Connection lost · reconnecting…"
            manual -> "Disconnected · tap Connect to ask them" + (seen?.let { " · $it" } ?: "")
            peer.state == ConnectionState.FAILED -> peer.failure ?: "Connection failed"
            else -> "Disconnected" + (seen?.let { " · $it" } ?: "")
        }
        null -> when {
            manual && seen != null -> "Not nearby · disconnected · $seen"
            seen != null -> "Not nearby · $seen"
            else -> "Not seen nearby yet"
        }
    }
}

internal fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val d = (now - at).coerceAtLeast(0)
    return when {
        d < 60_000 -> "just now"
        d < 3_600_000 -> "${d / 60_000} min ago"
        d < 86_400_000 -> "${d / 3_600_000} h ago"
        else -> "${d / 86_400_000} d ago"
    }
}
