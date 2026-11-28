package app.sideping.testing

import app.sideping.core.presence.PresenceStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class InMemoryPresenceStore : PresenceStore {
    var own: ByteArray? = null
    val secrets = HashMap<String, ByteArray>()
    val seen = MutableStateFlow<Map<String, Long>>(emptyMap())
    var seenWrites = 0

    override suspend fun ownSecret() = own?.copyOf()
    override suspend fun setOwnSecret(secret: ByteArray) { own = secret.copyOf() }
    override suspend fun contactSecrets(): Map<String, ByteArray> = secrets.mapValues { it.value.copyOf() }
    override suspend fun setContactSecret(fingerprint: String, secret: ByteArray) { secrets[fingerprint] = secret.copyOf() }
    override suspend fun clearContactSecret(fingerprint: String) { secrets.remove(fingerprint) }
    override suspend fun markSeen(fingerprint: String, at: Long) {
        seenWrites++
        seen.update { it + (fingerprint to at) }
    }
    override fun observeLastSeen(): Flow<Map<String, Long>> = seen
    val paused = HashSet<String>()
    override suspend fun pausedContacts(): Set<String> = paused.toSet()
    override suspend fun setPaused(fingerprint: String, paused: Boolean) {
        if (paused) this.paused += fingerprint else this.paused -= fingerprint
    }
}
