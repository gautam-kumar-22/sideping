package app.sideping.feature.nearby

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sideping.core.networking.PauseReason
import app.sideping.core.settings.UserStatus
import app.sideping.ui.theme.StatusColors
import kotlinx.coroutines.delay

/** The Available tab: phones detected nearby right now, your status, and refresh. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NearbyScreen(
    onVerify: (fingerprint: String) -> Unit,
    onOpenChat: (fingerprint: String) -> Unit,
    viewModel: NearbyViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Notifications are asked for in the same prompt (optional): they let connection requests
    // and messages reach you while SidePing is closed.
    val requested = remember { NearbyPermissions.requested() + NearbyPermissions.notifications() }
    val required = remember { NearbyPermissions.required() }
    var granted by remember { mutableStateOf(allGranted(context, required)) }
    LifecycleResumeEffect(Unit) {
        granted = allGranted(context, required)
        onPauseOrDispose { }
    }
    var permanentlyDenied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = allGranted(context, required)
        if (granted) {
            viewModel.startScanning()
        } else {
            val activity = context.findActivity()
            val denied = required.filter { result[it] == false }
            permanentlyDenied = activity != null && denied.isNotEmpty() && denied.none {
                activity.shouldShowRequestPermissionRationale(it)
            }
        }
    }
    var refreshing by remember { mutableStateOf(false) }
    LaunchedEffect(refreshing) {
        if (refreshing) {
            delay(1_500)
            refreshing = false
        }
    }
    val refresh: () -> Unit = {
        if (granted) {
            refreshing = true
            viewModel.refresh()
        } else {
            launcher.launch(requested.toTypedArray())
        }
    }

    Column(Modifier.fillMaxSize()) {
        AvailableHeader(state, onRefresh = refresh, onStatus = viewModel::setStatus)
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = refresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!viewModel.playServicesAvailable) {
                    item {
                        InfoCard(
                            "Nearby isn't supported on this phone yet",
                            "This version of SidePing finds other phones using Google Play services, which this " +
                                "device doesn't have. Support for phones without it is planned.",
                        )
                    }
                    return@LazyColumn
                }
                if (!granted) {
                    item {
                        PermissionCard(
                            permanentlyDenied = permanentlyDenied,
                            onAllow = { launcher.launch(requested.toTypedArray()) },
                            onOpenSettings = {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                                )
                            },
                        )
                    }
                }
                state.network.error?.let { error ->
                    item {
                        if (error.startsWith("MISSING_PERMISSION")) {
                            InfoCard(
                                "A permission is missing",
                                "Android blocked nearby access because SidePing doesn't have every permission it needs. " +
                                    "Allow it above, or open system settings.",
                            )
                        } else {
                            InfoCard("Couldn't use nearby radios", "Check that Bluetooth, Wi-Fi and Location are on, then swipe down to try again. ($error)")
                        }
                    }
                }

                val contacts = state.nearbyContacts
                val others = state.others
                if (contacts.isEmpty() && others.isEmpty()) {
                    if (granted) item { EmptyState(Modifier.fillParentMaxSize()) }
                    return@LazyColumn
                }
                items(contacts, key = { "c:" + it.contact.fingerprint }) { presence ->
                    val fp = presence.contact.fingerprint
                    ContactCard(
                        presence = presence,
                        reconnecting = fp in state.network.reconnecting,
                        manual = fp in state.network.manuallyDisconnected,
                        busy = fp in state.busy,
                        actions = presence.peer.actions(viewModel, onVerify = { onVerify(fp) }, onMessage = { onOpenChat(fp) }),
                    )
                }
                items(others, key = { it.peer.peerId }) { row ->
                    PeerCard(
                        row,
                        row.peer.actions(
                            viewModel,
                            onVerify = { row.peer.fingerprint?.let(onVerify) },
                            onMessage = { row.peer.fingerprint?.let(onOpenChat) },
                        ),
                    )
                }
                item {
                    Text(
                        "\"Online\" means this phone can detect them nearby right now. A phone showing up here isn't " +
                            "trusted just because it's nearby: compare safety numbers to verify.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

internal fun app.sideping.core.networking.NearbyPeer?.actions(
    viewModel: NearbyViewModel,
    onVerify: () -> Unit,
    onMessage: () -> Unit,
): PeerActions {
    val id = this?.peerId
    return PeerActions(
        onConnect = { id?.let(viewModel::connect) },
        onAccept = { id?.let(viewModel::accept) },
        onReject = { id?.let(viewModel::reject) },
        onDisconnect = { id?.let(viewModel::disconnect) },
        onVerify = onVerify,
        onMessage = onMessage,
    )
}

@Composable
private fun AvailableHeader(state: NearbyUiState, onRefresh: () -> Unit, onStatus: (UserStatus) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Available Devices",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Refresh") }
                StatusMenu(state.status, onStatus)
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val network = state.network
                val (color, text, pulse) = when {
                    network.paused == PauseReason.LOW_BATTERY -> Triple(StatusColors.Busy, "Paused: battery low", false)
                    network.scanning -> Triple(StatusColors.Looking, "Looking for devices…", true)
                    else -> Triple(MaterialTheme.colorScheme.outline, "Not looking for devices · swipe down to start", false)
                }
                PulsingDot(color, pulse)
                Text(
                    text + if (state.status == UserStatus.INVISIBLE) " · you're invisible" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PulsingDot(color: Color, pulse: Boolean) {
    val alpha = if (pulse) {
        val transition = rememberInfiniteTransition(label = "looking")
        transition.animateFloat(1f, 0.3f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha").value
    } else {
        1f
    }
    Box(Modifier.size(10.dp).alpha(alpha).clip(CircleShape).background(color))
}

private data class StatusOption(val status: UserStatus, val label: String, val detail: String, val icon: ImageVector, val color: Color)

@Composable
private fun StatusMenu(current: UserStatus, onStatus: (UserStatus) -> Unit) {
    val options = listOf(
        StatusOption(UserStatus.AVAILABLE, "Available", "Visible nearby; contacts see you're available", Icons.Filled.CheckCircle, StatusColors.Online),
        StatusOption(UserStatus.BUSY, "Busy", "Contacts see Busy; request notifications are silenced", Icons.Filled.DoNotDisturbOn, StatusColors.Busy),
        StatusOption(UserStatus.INVISIBLE, "Invisible", "You look offline to everyone; you can still connect out", Icons.Filled.VisibilityOff, MaterialTheme.colorScheme.outline),
    )
    val selected = options.first { it.status == current }
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Icon(selected.icon, null, tint = selected.color, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(6.dp))
            Text(selected.label, color = selected.color, style = MaterialTheme.typography.titleMedium)
            Icon(Icons.Filled.ArrowDropDown, "Change status", tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    leadingIcon = { Icon(option.icon, null, tint = option.color) },
                    text = {
                        Column {
                            Text(option.label, style = MaterialTheme.typography.titleSmall)
                            Text(option.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    onClick = {
                        open = false
                        onStatus(option.status)
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier) {
    Column(
        modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.Wifi, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(72.dp))
        Spacer(Modifier.height(16.dp))
        Text("No Available Devices", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Make sure Bluetooth is enabled and other SidePing users are nearby",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Text("Swipe down to refresh", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun PermissionCard(permanentlyDenied: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Find people nearby", style = MaterialTheme.typography.titleMedium)
            Text(
                "SidePing uses Bluetooth and Wi-Fi to find other SidePing phones close to you, without internet. " +
                    "Android will ask for Nearby devices and Location access (Google's Nearby service needs location " +
                    "permission to scan; \"Approximate\" is enough), and for notifications so requests reach you while " +
                    "SidePing is closed.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (permanentlyDenied) {
                Text("Permission was denied. You can allow it in system settings.", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = onOpenSettings) { Text("Open settings") }
            } else {
                Button(onClick = onAllow) { Text("Allow and look for phones") }
            }
        }
    }
}

@Composable
internal fun InfoCard(title: String, body: String) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

internal fun allGranted(context: Context, permissions: List<String>) =
    permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

internal fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
