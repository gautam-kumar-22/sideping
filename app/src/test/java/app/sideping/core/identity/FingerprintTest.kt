package app.sideping.core.identity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FingerprintTest {
    @Test fun `matches SHA-256 test vector`() {
        // SHA-256("abc"), FIPS 180-2 Appendix B.1.
        assertEquals(
            "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD",
            Fingerprint.of("abc".toByteArray()),
        )
    }

    @Test fun `different keys give different fingerprints`() {
        assertNotEquals(Fingerprint.of(byteArrayOf(1)), Fingerprint.of(byteArrayOf(2)))
    }

    @Test fun `grouped renders 16 groups of 4`() {
        val grouped = Fingerprint.grouped(Fingerprint.of(byteArrayOf(0)))
        val groups = grouped.split(" ")
        assertEquals(16, groups.size)
        groups.forEach { assertEquals(4, it.length) }
    }
}
