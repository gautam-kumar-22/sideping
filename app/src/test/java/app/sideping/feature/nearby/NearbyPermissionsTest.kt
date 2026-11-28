package app.sideping.feature.nearby

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_ADVERTISE
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.Manifest.permission.NEARBY_WIFI_DEVICES
import org.junit.Assert.assertEquals
import org.junit.Test

class NearbyPermissionsTest {
    @Test fun `location is requested on every version`() {
        for (sdk in listOf(26, 29, 31, 33, 36)) {
            val requested = NearbyPermissions.requested(sdk)
            assert(ACCESS_COARSE_LOCATION in requested && ACCESS_FINE_LOCATION in requested) { "sdk $sdk" }
        }
    }

    @Test fun `android 8 and 9 accept coarse location`() {
        assertEquals(listOf(ACCESS_COARSE_LOCATION), NearbyPermissions.required(26))
    }

    @Test fun `android 10 and 11 need fine location for bluetooth scanning`() {
        assertEquals(listOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION), NearbyPermissions.required(29))
        assertEquals(listOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION), NearbyPermissions.required(30))
    }

    @Test fun `android 12 needs bluetooth permissions and approximate location`() {
        assertEquals(
            listOf(BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT, ACCESS_COARSE_LOCATION),
            NearbyPermissions.required(31),
        )
    }

    @Test fun `android 13 and later also need nearby wifi`() {
        val expected = listOf(BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT, NEARBY_WIFI_DEVICES, ACCESS_COARSE_LOCATION)
        assertEquals(expected, NearbyPermissions.required(33))
        assertEquals(expected, NearbyPermissions.required(36))
    }
}
