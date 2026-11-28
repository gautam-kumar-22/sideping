package app.sideping.core.identity

/**
 * Usernames are display-only and not unique (there is no central registry); identity is
 * the key fingerprint. Rules keep names readable and free of control/spoofing characters.
 */
object Username {
    const val MIN_LENGTH = 3
    const val MAX_LENGTH = 24
    private val allowed = Regex("^[A-Za-z0-9_.\\-]+$")

    sealed interface Result {
        data class Valid(val value: String) : Result
        data object TooShort : Result
        data object TooLong : Result
        data object InvalidCharacters : Result
    }

    fun validate(raw: String): Result {
        val value = raw.trim()
        return when {
            value.length < MIN_LENGTH -> Result.TooShort
            value.length > MAX_LENGTH -> Result.TooLong
            !allowed.matches(value) -> Result.InvalidCharacters
            else -> Result.Valid(value)
        }
    }
}
