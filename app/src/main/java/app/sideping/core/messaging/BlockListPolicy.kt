package app.sideping.core.messaging

import app.sideping.core.networking.PeerPolicy
import javax.inject.Inject

/** Refuses connections from contacts the user has blocked. */
class BlockListPolicy @Inject constructor(private val store: MessageStore) : PeerPolicy {
    override suspend fun allows(fingerprint: String): Boolean = !store.isBlocked(fingerprint)
}
