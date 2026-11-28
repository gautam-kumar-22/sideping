package app.sideping.feature.map

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Distance and direction between two GPS points, for the offline radar and list (no map images). */
object MapMath {
    private const val EARTH_RADIUS_M = 6_371_000.0
    private val COMPASS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    /** Great-circle distance in metres (haversine). */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Initial bearing from point 1 to point 2, degrees clockwise from north (0–360). */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    fun compass(bearing: Double): String = COMPASS[(((bearing % 360) + 360) % 360 / 45).roundToInt() % 8]

    fun formatDistance(meters: Double): String = when {
        meters < 1_000 -> "${meters.roundToInt()} m"
        meters < 10_000 -> "%.1f km".format(meters / 1_000)
        else -> "${(meters / 1_000).roundToInt()} km"
    }

    /** Smallest "round" radar radius (50 m, 100 m, 200 m, 500 m, 1 km, …) that fits [meters]. */
    fun radarRange(meters: Double): Double {
        var step = 10.0
        while (true) {
            for (m in listOf(1.0, 2.0, 5.0)) if (step * m >= maxOf(meters, 50.0)) return step * m
            step *= 10
        }
    }

    /**
     * Where a point sits on the radar, as (x, y) in -1..1 with y pointing up (the direction the
     * phone faces, or north when [heading] is null). Points beyond [range] sit on the edge.
     */
    fun radarPoint(distance: Double, bearing: Double, heading: Double?, range: Double): Pair<Double, Double> {
        val r = (distance / range).coerceIn(0.0, 1.0)
        val angle = Math.toRadians(bearing - (heading ?: 0.0))
        return r * sin(angle) to r * cos(angle)
    }

    /** "12.34567, -1.23456": five decimals is about 1 m. */
    fun formatCoordinates(latitude: Double, longitude: Double): String = "%.5f, %.5f".format(java.util.Locale.ROOT, latitude, longitude)
}
