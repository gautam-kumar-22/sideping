package app.sideping.feature.nearby

import android.Manifest
import android.os.Build

/**
 * Runtime permissions Nearby Connections needs. Google Play services' Nearby checks
 * location permission on every Android version, not only up to 12L, so it is always
 * requested. SidePing never reads location itself.
 */
object NearbyPermissions {
    /** Everything to ask for in one prompt. */
    fun requested(sdk: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        if (sdk >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (sdk >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        // Android 12+ requires asking for coarse alongside fine; the user may pick "Approximate".
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    /** Optional: lets requests and messages notify while SidePing is closed (Android 13+). */
    fun notifications(sdk: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdk >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    /**
     * What must actually be granted. From Android 12, approximate (coarse) location is enough;
     * on Android 10–11, Bluetooth scanning needs fine location.
     */
    fun required(sdk: Int = Build.VERSION.SDK_INT): List<String> = requested(sdk).filterNot {
        it == Manifest.permission.ACCESS_FINE_LOCATION &&
            (sdk >= Build.VERSION_CODES.S || sdk < Build.VERSION_CODES.Q)
    }
}
