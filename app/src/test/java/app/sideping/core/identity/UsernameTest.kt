package app.sideping.core.identity

import org.junit.Assert.assertEquals
import org.junit.Test

class UsernameTest {
    @Test fun `trims and accepts valid names`() {
        assertEquals(Username.Result.Valid("alice_1"), Username.validate("  alice_1 "))
        assertEquals(Username.Result.Valid("a.b-c"), Username.validate("a.b-c"))
    }

    @Test fun `rejects too short and too long`() {
        assertEquals(Username.Result.TooShort, Username.validate("ab"))
        assertEquals(Username.Result.TooShort, Username.validate("   "))
        assertEquals(Username.Result.TooLong, Username.validate("a".repeat(Username.MAX_LENGTH + 1)))
    }

    @Test fun `rejects spaces, control and look-alike unicode characters`() {
        assertEquals(Username.Result.InvalidCharacters, Username.validate("al ice"))
        assertEquals(Username.Result.InvalidCharacters, Username.validate("bob\u0000"))
        assertEquals(Username.Result.InvalidCharacters, Username.validate("аlice")) // Cyrillic 'а'
        assertEquals(Username.Result.InvalidCharacters, Username.validate("eve‮txt"))
    }
}
