package app.sideping.feature.map

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.sideping.core.contacts.Contact
import app.sideping.core.location.LocationSharing
import app.sideping.core.location.OutgoingShare
import app.sideping.core.sos.SosLocation
import app.sideping.feature.nearby.ago
import app.sideping.ui.TabHeader
import app.sideping.ui.theme.StatusColors
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

/**
 * Location tab: works from GPS alone, with no map images and no internet. Shows a radar with
 * you in the middle (turning with the phone's compass when it has one), and how far away and in
 * which direction each shared location or SOS is.
 */
@Composable
fun MapScreen(viewModel: MapViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val myFixAt by viewModel.myFixAt.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val heading by rememberHeading()
    var showShare by remember { mutableStateOf(false) }
    var pendingShare by remember { mutableStateOf<Pair<Set<String>, Long>?>(null) }
    var hasPermission by remember { mutableStateOf(viewModel.location.hasPermission()) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPermission = viewModel.location.hasPermission()
        if (hasPermission) {
            viewModel.locateMe()
            pendingShare?.let { (who, duration) -> viewModel.startSharing(who, duration) }
        }
        pendingShare = null
    }
    val askLocation = { permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
    // While this tab is on screen, refresh your own GPS position every 30 seconds.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(hasPermission) {
        if (!hasPermission) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.locateMe()
                delay(MY_FIX_INTERVAL_MS)
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TabHeader(
                "Location",
                subtitle = state.sharing?.let { "Sharing your location with ${it.recipients.size} · until ${time(it.expiresAt)}" }
                    ?: "${state.pins.size} location(s) shared with you · GPS only, no internet",
            ) {
                IconButton(onClick = { if (hasPermission) viewModel.locateMe() else askLocation() }) {
                    Icon(Icons.Filled.MyLocation, "Update my position")
                }
            }
        }
        item {
            Radar(
                pins = state.pins,
                me = state.me,
                heading = heading,
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(1f),
            )
        }
        item {
            MyPosition(
                me = state.me,
                at = myFixAt,
                now = state.now,
                hasPermission = hasPermission,
                heading = heading,
                onAsk = askLocation,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item {
            Box(Modifier.padding(horizontal = 16.dp)) {
                ShareCard(
                    sharing = state.sharing,
                    names = state.contacts.associate { it.fingerprint to it.username },
                    hasContacts = state.contacts.isNotEmpty(),
                    onShare = { showShare = true },
                    onStop = viewModel::stopSharing,
                )
            }
        }
        if (state.waitingFor.isNotEmpty()) {
            item {
                Text(
                    "${state.waitingFor.joinToString()} started sharing; waiting for their first GPS fix.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        if (state.pins.isEmpty()) {
            item {
                Text(
                    "No locations yet. When a contact shares their location with you, or sends an SOS with a location, " +
                        "it shows on the radar and here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        items(state.pins, key = { it.id }) { pin ->
            Box(Modifier.padding(horizontal = 16.dp)) { PinRow(pin, state.me, heading, state.now, context) }
        }
    }

    if (showShare) {
        ShareDialog(
            contacts = state.contacts,
            onDismiss = { showShare = false },
            onShare = { who, duration ->
                showShare = false
                if (hasPermission) {
                    viewModel.startSharing(who, duration)
                } else {
                    pendingShare = who to duration
                    askLocation()
                }
            },
        )
    }
}

/** You in the middle; north (or the way the phone faces) up; rings at a quarter, half and full range. */
@Composable
private fun Radar(pins: List<MapPin>, me: SosLocation?, heading: Double?, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val labelStyle = MaterialTheme.typography.labelSmall
    val placed = me?.let { here ->
        pins.map { pin ->
            val d = MapMath.distanceMeters(here.latitude, here.longitude, pin.location.latitude, pin.location.longitude)
            Triple(pin, d, MapMath.bearingDegrees(here.latitude, here.longitude, pin.location.latitude, pin.location.longitude))
        }
    }.orEmpty()
    val range = MapMath.radarRange(placed.maxOfOrNull { it.second } ?: 50.0)
    Card(modifier, colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer)) {
        Box(Modifier.fillMaxSize().padding(12.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val c = Offset(size.width / 2, size.height / 2)
                val radius = size.minDimension / 2 - 8.dp.toPx()
                listOf(0.25f, 0.5f, 1f).forEach {
                    drawCircle(colors.outlineVariant, radius * it, c, style = Stroke(1.dp.toPx()))
                }
                drawLine(colors.outlineVariant, Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), 1.dp.toPx())
                drawLine(colors.outlineVariant, Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), 1.dp.toPx())
                // North marker on the edge.
                val (nx, ny) = MapMath.radarPoint(range, 0.0, heading, range)
                label(measurer, "N", Offset(c.x + (nx * radius).toFloat(), c.y - (ny * radius).toFloat()), colors.primary, labelStyle)
                label(measurer, MapMath.formatDistance(range), Offset(c.x + radius * 0.72f, c.y + radius * 0.78f), colors.onSurfaceVariant, labelStyle)
                if (me != null) {
                    drawCircle(colors.primary, 7.dp.toPx(), c)
                    drawCircle(colors.surface, 3.dp.toPx(), c)
                }
                placed.forEach { (pin, d, b) ->
                    val (x, y) = MapMath.radarPoint(d, b, heading, range)
                    val p = Offset(c.x + (x * radius).toFloat(), c.y - (y * radius).toFloat())
                    drawCircle(if (pin.sos) colors.error else StatusColors.Online, 6.dp.toPx(), p)
                    label(measurer, pin.title.removePrefix("SOS: "), p + Offset(0f, 14.dp.toPx()), colors.onSurface, labelStyle)
                }
            }
            if (me == null) {
                Text(
                    "Waiting for your GPS position…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(top = 48.dp),
                )
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.label(
    measurer: TextMeasurer,
    text: String,
    at: Offset,
    color: androidx.compose.ui.graphics.Color,
    style: androidx.compose.ui.text.TextStyle,
) {
    val layout = measurer.measure(text, style.copy(color = color))
    val x = (at.x - layout.size.width / 2).coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f))
    val y = (at.y - layout.size.height / 2).coerceIn(0f, (size.height - layout.size.height).coerceAtLeast(0f))
    drawText(layout, topLeft = Offset(x, y))
}

@Composable
private fun MyPosition(
    me: SosLocation?,
    at: Long?,
    now: Long,
    hasPermission: Boolean,
    heading: Double?,
    onAsk: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Your position", style = MaterialTheme.typography.titleMedium)
            when {
                !hasPermission -> {
                    Text(
                        "SidePing needs location access to read GPS. It is used only on this phone, and sent only to contacts you choose to share with.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = onAsk) { Text("Allow location") }
                }
                me == null -> Text(
                    "Looking for a GPS fix. This works best outdoors and can take a minute. Check that Location is on.",
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> {
                    val coordinates = MapMath.formatCoordinates(me.latitude, me.longitude)
                    Text(coordinates, style = MaterialTheme.typography.bodyLarge)
                    val details = buildList {
                        if (me.accuracyMeters > 0) add("±${me.accuracyMeters.toInt()} m")
                        at?.let { add("updated ${ago(it, now.coerceAtLeast(it))}") }
                        heading?.let { add("facing ${MapMath.compass(it)}") }
                    }
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { copy(context, coordinates) }) { Text("Copy coordinates") }
                }
            }
        }
    }
}

@Composable
private fun ShareCard(sharing: OutgoingShare?, names: Map<String, String>, hasContacts: Boolean, onShare: () -> Unit, onStop: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sharing != null) {
                Text("Sharing your live location", style = MaterialTheme.typography.titleMedium)
                Text(
                    "With ${sharing.recipients.joinToString { names[it] ?: "a contact" }} until ${time(sharing.expiresAt)}. " +
                        "Updates every 2 minutes while SidePing is open; contacts see your last update while it's closed.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onStop) { Text("Stop sharing") }
            } else {
                Text("Share my location", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Choose contacts and for how long. Only they can see it (end-to-end encrypted). You can stop any time.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = onShare, enabled = hasContacts) { Text("Share my location") }
                if (!hasContacts) Text("Connect to someone on the Available tab first.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ShareDialog(contacts: List<Contact>, onDismiss: () -> Unit, onShare: (Set<String>, Long) -> Unit) {
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var duration by remember { mutableStateOf(LocationSharing.DURATIONS_MS[1]) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share my location") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("For how long?", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LocationSharing.DURATIONS_MS.forEach { d ->
                        FilterChip(selected = duration == d, onClick = { duration = d }, label = { Text(durationLabel(d)) })
                    }
                }
                Text("With whom?", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.heightIn(max = 280.dp)) {
                    contacts.forEach { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable { selected = if (c.fingerprint in selected) selected - c.fingerprint else selected + c.fingerprint },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = c.fingerprint in selected, onCheckedChange = null)
                            Text(c.username)
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onShare(selected, duration) }, enabled = selected.isNotEmpty()) { Text("Share") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PinRow(pin: MapPin, me: SosLocation?, heading: Double?, now: Long, context: Context) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (pin.sos) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val bearing = me?.let { MapMath.bearingDegrees(it.latitude, it.longitude, pin.location.latitude, pin.location.longitude) }
            if (bearing != null) {
                // Points toward them: relative to the way the phone faces, or to north without a compass.
                Icon(
                    Icons.Filled.Navigation,
                    contentDescription = "Direction",
                    tint = if (pin.sos) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp).rotate((bearing - (heading ?: 0.0)).toFloat()),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(pin.title, style = MaterialTheme.typography.titleMedium)
                if (me != null && bearing != null) {
                    val d = MapMath.distanceMeters(me.latitude, me.longitude, pin.location.latitude, pin.location.longitude)
                    Text("${MapMath.formatDistance(d)} ${MapMath.compass(bearing)} of you", style = MaterialTheme.typography.bodyLarge)
                }
                val coordinates = MapMath.formatCoordinates(pin.location.latitude, pin.location.longitude)
                val details = buildList {
                    add("updated ${ago(pin.at, now)}")
                    if (pin.location.accuracyMeters > 0) add("±${pin.location.accuracyMeters.toInt()} m")
                    pin.until?.let { add("until ${time(it)}") }
                }
                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                Text(coordinates, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    TextButton(onClick = { copy(context, coordinates) }) { Text("Copy") }
                    TextButton(onClick = { openInMapApp(context, pin) }) { Text("Open in map app") }
                }
            }
        }
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Coordinates", text))
}

private fun openInMapApp(context: Context, pin: MapPin) {
    val lat = pin.location.latitude
    val lon = pin.location.longitude
    val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon")
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (_: ActivityNotFoundException) {
        // No map app installed; distance and direction are still shown here.
    }
}

private fun durationLabel(ms: Long) = if (ms < 60 * 60_000L) "${ms / 60_000} min" else "${ms / (60 * 60_000L)} h"

private const val MY_FIX_INTERVAL_MS = 30_000L

private fun time(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))
