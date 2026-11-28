package app.sideping.feature.map

import app.sideping.core.location.SharedLocation
import app.sideping.core.sos.SosAlertView
import app.sideping.core.sos.SosLocation
import org.junit.Assert.assertEquals
import org.junit.Test

class MapMathTest {
    @Test fun `distance and direction between known points`() {
        // Big Ben to the London Eye: about 450 m, roughly north-east.
        val d = MapMath.distanceMeters(51.5007, -0.1246, 51.5033, -0.1196)
        assertEquals(450.0, d, 30.0)
        assertEquals("NE", MapMath.compass(MapMath.bearingDegrees(51.5007, -0.1246, 51.5033, -0.1196)))
        assertEquals("S", MapMath.compass(180.0))
        assertEquals("N", MapMath.compass(355.0))
    }

    @Test fun `distance formatting`() {
        assertEquals("450 m", MapMath.formatDistance(450.2))
        assertEquals("2.5 km", MapMath.formatDistance(2_500.0))
        assertEquals("120 km", MapMath.formatDistance(120_400.0))
    }

    @Test fun `radar range rounds up to a readable scale`() {
        assertEquals(50.0, MapMath.radarRange(10.0), 0.0)
        assertEquals(500.0, MapMath.radarRange(450.0), 0.0)
        assertEquals(2_000.0, MapMath.radarRange(1_001.0), 0.0)
        assertEquals(50_000.0, MapMath.radarRange(42_000.0), 0.0)
    }

    @Test fun `radar points turn with the phone's heading`() {
        // Someone due east at half range: right of centre when facing north...
        val (x1, y1) = MapMath.radarPoint(250.0, 90.0, heading = null, range = 500.0)
        assertEquals(0.5, x1, 1e-9); assertEquals(0.0, y1, 1e-9)
        // ...straight ahead when the phone faces east.
        val (x2, y2) = MapMath.radarPoint(250.0, 90.0, heading = 90.0, range = 500.0)
        assertEquals(0.0, x2, 1e-9); assertEquals(0.5, y2, 1e-9)
        // Beyond range sits on the edge.
        val (_, y3) = MapMath.radarPoint(5_000.0, 0.0, null, 500.0)
        assertEquals(1.0, y3, 1e-9)
        assertEquals("51.50070, -0.12460", MapMath.formatCoordinates(51.5007, -0.1246))
    }

    @Test fun `pins include live shares and active incoming SOS only`() {
        val here = SosLocation(1.0, 2.0, 5f)
        val shares = listOf(
            SharedLocation("BOB", "s1", here, sentAt = 1, receivedAt = 10, expiresAt = 1_000),
            SharedLocation("OLD", "s2", here, sentAt = 1, receivedAt = 5, expiresAt = 50),
            SharedLocation("NOFIX", "s3", null, sentAt = 1, receivedAt = 5, expiresAt = 1_000),
        )
        val alerts = listOf(
            SosAlertView("a1", "CAROL", false, "", here, 1, 20, cancelled = false),
            SosAlertView("a2", "CAROL", false, "", here, 1, 21, cancelled = true),
            SosAlertView("a3", "ME", true, "", here, 1, 22, cancelled = false),
        )
        val names = mapOf("BOB" to "bob", "CAROL" to "carol", "NOFIX" to "dan")
        val (pins, waiting) = MapPins.build(shares, alerts, names, now = 100)
        assertEquals(listOf("SOS: carol", "bob"), pins.map { it.title })
        assertEquals(listOf("dan"), waiting)
    }
}
