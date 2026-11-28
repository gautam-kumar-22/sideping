package app.sideping.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Used before Android 12, where wallpaper colours aren't available.
private val LightColors = lightColorScheme(primary = Color(0xFF1976D2), secondary = Color(0xFF4E616D))
private val DarkColors = darkColorScheme(
    primary = Color(0xFF42A5F5),
    onPrimary = Color(0xFF00325A),
    primaryContainer = Color(0xFF1E88E5),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFB6C9D7),
    background = Color(0xFF121212),
    surface = Color(0xFF121212),
    surfaceContainer = Color(0xFF1E1E1E),
    surfaceContainerHigh = Color(0xFF242424),
    surfaceContainerLow = Color(0xFF1A1A1A),
)

/** Status colours used across tabs. Fixed, so online/busy/SOS mean the same on every wallpaper. */
object StatusColors {
    val Online = Color(0xFF4CAF50)
    val Busy = Color(0xFFFF9800)
    val Looking = Color(0xFFF44336)
}

@Composable
fun SidePingTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    // Android 12+: take colours from the wallpaper (Material You); older phones get SidePing blue.
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
