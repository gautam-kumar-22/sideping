package app.sideping.service

import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Which chat (peer fingerprint) is on screen, so we don't notify for it. */
@Singleton
class VisibleChat @Inject constructor() {
    val peer = MutableStateFlow<String?>(null)
}
