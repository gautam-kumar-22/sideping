package app.sideping.core.common

import javax.inject.Inject

/** Wall-clock abstraction so time-dependent logic (expiry, receipts) is testable. */
fun interface Clock {
    fun nowMillis(): Long
}

class SystemClock @Inject constructor() : Clock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}
