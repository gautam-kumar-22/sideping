package app.sideping.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** A route ("chat/…" or "group/…") to open once navigation is ready (from a notification). */
@Singleton
class DeepLinks @Inject constructor() {
    val pendingChat = MutableStateFlow<String?>(null)

    /** Set when a connection-request notification asks to show the Available tab. */
    val showAvailable = MutableStateFlow(false)

    /** Set when a location-sharing notification asks to show the Location tab. */
    val showMap = MutableStateFlow(false)
}
