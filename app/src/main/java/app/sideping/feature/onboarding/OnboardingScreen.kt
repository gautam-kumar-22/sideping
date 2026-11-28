package app.sideping.feature.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.sideping.core.identity.Username

@Composable
fun OnboardingScreen(onFinished: () -> Unit, viewModel: OnboardingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.finished) { if (state.finished) onFinished() }
    OnboardingContent(
        state = state,
        onUsernameChanged = viewModel::onUsernameChanged,
        onRelayOptInChanged = viewModel::onRelayOptInChanged,
        onGetStarted = viewModel::getStarted,
    )
}

/** Everything a new user needs on one page, ending in Get started. */
@Composable
fun OnboardingContent(
    state: OnboardingUiState,
    onUsernameChanged: (String) -> Unit,
    onRelayOptInChanged: (Boolean) -> Unit,
    onGetStarted: () -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.AutoMirrored.Filled.Chat, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Text("SidePing", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "Message people nearby. No internet, no account, no server.",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Point(
                        Icons.Filled.Bluetooth,
                        "Phone to phone",
                        "Messages travel directly between SidePing phones in range. Range depends on the phones and " +
                            "surroundings, so SidePing always shows honestly whether a message is waiting, sent or delivered.",
                    )
                    Point(
                        Icons.Filled.Lock,
                        "Private by design",
                        "End-to-end encrypted, stored only on your phone and theirs, and kept out of backups. Your private " +
                            "key stays in this phone's secure hardware. Others nearby see only a random device code.",
                    )
                    Point(
                        Icons.Filled.PhoneAndroid,
                        "Permissions only when needed",
                        "Nearby devices, location and notifications are asked for on the Available tab, with the reason. " +
                            "Once allowed, SidePing stays reachable in the background with a notification you can stop.",
                    )
                    Point(
                        Icons.Filled.Verified,
                        "Check who you're talking to",
                        "Compare safety numbers when you meet. Your security fingerprint is in Settings.",
                    )
                }
            }

            OutlinedTextField(
                value = state.username,
                onValueChange = onUsernameChanged,
                label = { Text("Choose a username") },
                singleLine = true,
                enabled = !state.creatingIdentity,
                isError = state.usernameError != null,
                supportingText = {
                    Text(
                        when (state.usernameError) {
                            Username.Result.TooShort -> "At least ${Username.MIN_LENGTH} characters"
                            Username.Result.TooLong -> "At most ${Username.MAX_LENGTH} characters"
                            Username.Result.InvalidCharacters -> "Use letters, numbers, '.', '_' or '-'"
                            else -> "Shown to people after you connect. Names aren't unique; your identity is a key on this phone."
                        },
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onGetStarted() }),
                modifier = Modifier.fillMaxWidth().testTag("username_field"),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Help relay messages (optional)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Carry other people's encrypted messages toward them. You can't read them. Uses some battery; change it any time in Settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = state.relayOptIn, onCheckedChange = onRelayOptInChanged, modifier = Modifier.testTag("relay_switch"))
            }

            if (state.identityError) {
                Text("Couldn't create a secure identity on this device. Please try again.", color = MaterialTheme.colorScheme.error)
            }
            Button(
                onClick = onGetStarted,
                enabled = !state.creatingIdentity,
                modifier = Modifier.fillMaxWidth().height(52.dp).testTag("onboarding_next"),
            ) {
                if (state.creatingIdentity) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.size(12.dp))
                    Text("Creating your secure identity…")
                } else {
                    Text("Get started")
                }
            }
        }
    }
}

@Composable
private fun Point(icon: ImageVector, title: String, body: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp).size(22.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
