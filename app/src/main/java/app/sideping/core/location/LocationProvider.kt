package app.sideping.core.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import app.sideping.core.sos.SosLocation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.resume

/** One-shot location for an SOS the user chose to share it with. Never tracks. */
interface LocationProvider {
    fun hasPermission(): Boolean
    /** Current location, or null if unavailable within [timeoutMs] (no permission, location off, no fix). */
    suspend fun current(timeoutMs: Long = 15_000): SosLocation?
}

/** Uses the platform LocationManager (GPS first, works offline; no Google Play services). */
class AndroidLocationProvider @Inject constructor(@ApplicationContext private val context: Context) : LocationProvider {
    private val manager = context.getSystemService(LocationManager::class.java)

    override fun hasPermission(): Boolean =
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    @SuppressLint("MissingPermission") // Checked by hasPermission().
    override suspend fun current(timeoutMs: Long): SosLocation? {
        if (!hasPermission() || manager == null || !LocationManagerCompat.isLocationEnabled(manager)) return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val fresh = withTimeoutOrNull(timeoutMs) {
            for (provider in providers) {
                request(provider)?.let { return@withTimeoutOrNull it }
            }
            null
        }
        // Fall back to a recent last-known fix (at most 10 minutes old).
        val location = fresh ?: providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 10 * 60_000 }
            .minByOrNull { it.accuracy }
        return location?.let { SosLocation(it.latitude, it.longitude, if (it.hasAccuracy()) it.accuracy else 0f) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun request(provider: String): Location? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { signal.cancel() }
        LocationManagerCompat.getCurrentLocation(manager!!, provider, signal, ContextCompat.getMainExecutor(context)) { location ->
            if (cont.isActive) cont.resume(location)
        }
    }
}
