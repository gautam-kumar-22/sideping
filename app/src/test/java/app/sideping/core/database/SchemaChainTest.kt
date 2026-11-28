package app.sideping.core.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * JVM-side guard for docs/DATABASE.md §3. Full MigrationTestHelper validation lives in
 * androidTest/MigrationTest because it needs schema assets on a device.
 */
class SchemaChainTest {
    @Test fun `migrations form a contiguous chain to the current version`() {
        var version = 1
        Migrations.ALL.forEach {
            assertEquals("Migration out of order", version, it.startVersion)
            assertEquals(version + 1, it.endVersion)
            version = it.endVersion
        }
        assertEquals(SidePingDatabase.VERSION, version)
    }

    @Test fun `every schema version is exported`() {
        // Unit tests run with the module directory as working directory.
        val dir = File("schemas/${SidePingDatabase::class.java.name}")
        (1..SidePingDatabase.VERSION).forEach { v ->
            assertTrue("Missing exported schema $v.json — commit app/schemas", File(dir, "$v.json").isFile)
        }
    }
}
