package app.sideping

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.sideping.navigation.DeepLinks
import app.sideping.navigation.SidePingNavHost
import app.sideping.ui.theme.SidePingTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var deepLinks: DeepLinks

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        setContent {
            SidePingTheme {
                SidePingNavHost()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        // Only a 64-hex-character fingerprint is accepted; anything else is ignored.
        intent?.getStringExtra(EXTRA_OPEN_CHAT)?.takeIf { it.matches(FINGERPRINT) }?.let { deepLinks.pendingChat.value = "chat/$it" }
        intent?.getStringExtra(EXTRA_OPEN_GROUP)?.takeIf { it.matches(UUID) }?.let { deepLinks.pendingChat.value = "group/$it" }
        if (intent?.getBooleanExtra(EXTRA_OPEN_SOS, false) == true) deepLinks.pendingChat.value = "sos"
        if (intent?.getBooleanExtra(EXTRA_OPEN_AVAILABLE, false) == true) deepLinks.showAvailable.value = true
        if (intent?.getBooleanExtra(EXTRA_OPEN_MAP, false) == true) deepLinks.showMap.value = true
    }

    companion object {
        const val EXTRA_OPEN_CHAT = "app.sideping.extra.OPEN_CHAT"
        const val EXTRA_OPEN_GROUP = "app.sideping.extra.OPEN_GROUP"
        const val EXTRA_OPEN_SOS = "app.sideping.extra.OPEN_SOS"
        const val EXTRA_OPEN_AVAILABLE = "app.sideping.extra.OPEN_AVAILABLE"
        const val EXTRA_OPEN_MAP = "app.sideping.extra.OPEN_MAP"
        private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        private val FINGERPRINT = Regex("^[0-9A-F]{64}$")
    }
}
