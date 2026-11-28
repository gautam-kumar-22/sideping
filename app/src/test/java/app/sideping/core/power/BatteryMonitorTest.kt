package app.sideping.core.power

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryMonitorTest {
    @Test fun `low only when at or below threshold and not charging`() {
        assertTrue(BatteryMonitor.isLow(BatteryMonitor.LOW_PERCENT, charging = false))
        assertTrue(BatteryMonitor.isLow(3, charging = false))
        assertFalse(BatteryMonitor.isLow(BatteryMonitor.LOW_PERCENT + 1, charging = false))
        assertFalse(BatteryMonitor.isLow(5, charging = true))
    }
}
