package app.sideping.core.presence

import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the connection manager needs to advertise and recognise presence tags. */
interface PresenceDirectory {
    /** Increments whenever this phone's own secret changes (re-advertise). */
    val ownSecretChanges: Flow<Int>

    /** The tag to advertise during [epoch], or null if presence is unavailable. */
    suspend fun ownTag(epoch: Long): ByteArray?

    /** The contact whose current tag this is, or null. A hint only: the handshake decides. */
    suspend fun identify(tag: ByteArray, nowMillis: Long): String?

    suspend fun markSeen(fingerprint: String, at: Long)

    /** Contacts disconnected by hand (by either side): no automatic reconnection. Persistent. */
    suspend fun pausedContacts(): Set<String> = emptySet()

    suspend fun setPaused(fingerprint: String, paused: Boolean) = Unit

    companion object {
        /** No presence: plain random device codes only. */
        val NONE: PresenceDirectory = object : PresenceDirectory {
            override val ownSecretChanges: Flow<Int> = emptyFlow()
            override suspend fun ownTag(epoch: Long): ByteArray? = null
            override suspend fun identify(tag: ByteArray, nowMillis: Long): String? = null
            override suspend fun markSeen(fingerprint: String, at: Long) = Unit
        }
    }
}

/** Caches secrets and the current epoch's tag table so each sighting costs one map lookup. */
@Singleton
class PresenceRegistry @Inject constructor(
    private val store: PresenceStore,
) : PresenceDirectory {
    private val random = SecureRandom()
    private val mutex = Mutex()
    private var own: ByteArray? = null
    private var contacts: Map<String, ByteArray>? = null
    private var table: Pair<LongRange, Map<String, String>>? = null
    private val lastWritten = HashMap<String, Long>()
    private val _ownSecretChanges = MutableStateFlow(0)

    override val ownSecretChanges: StateFlow<Int> = _ownSecretChanges.asStateFlow()

    val lastSeen: Flow<Map<String, Long>> get() = store.observeLastSeen()

    suspend fun ownSecret(): ByteArray = mutex.withLock { ownLocked() }

    /** New secret, e.g. after blocking someone who had the old one. */
    suspend fun rotateOwnSecret() {
        mutex.withLock {
            val fresh = newSecret()
            store.setOwnSecret(fresh)
            own = fresh
        }
        _ownSecretChanges.update { it + 1 }
    }

    /** Returns false (and stores nothing) for a malformed secret. */
    suspend fun setContactSecret(fingerprint: String, secret: ByteArray): Boolean {
        if (secret.size != PresenceTags.SECRET_BYTES) return false
        mutex.withLock {
            if (contactsLocked()[fingerprint]?.contentEquals(secret) == true) return true
            store.setContactSecret(fingerprint, secret)
            contacts = null
            table = null
        }
        return true
    }

    suspend fun forget(fingerprint: String) = mutex.withLock {
        store.clearContactSecret(fingerprint)
        contacts = null
        table = null
    }

    override suspend fun ownTag(epoch: Long): ByteArray = PresenceTags.tag(ownSecret(), epoch)

    override suspend fun identify(tag: ByteArray, nowMillis: Long): String? = mutex.withLock {
        val epochs = PresenceTags.acceptedEpochs(nowMillis)
        val current = table?.takeIf { it.first == epochs }?.second ?: buildMap {
            for ((fingerprint, secret) in contactsLocked()) {
                for (epoch in epochs) put(PresenceTags.tag(secret, epoch).toHex(), fingerprint)
            }
        }.also { table = epochs to it }
        current[tag.toHex()]
    }

    /** Persists at most once a minute per contact. */
    override suspend fun markSeen(fingerprint: String, at: Long) {
        val write = mutex.withLock {
            val last = lastWritten[fingerprint]
            (last == null || at - last >= SEEN_WRITE_INTERVAL_MS || at < last).also { if (it) lastWritten[fingerprint] = at }
        }
        if (write) store.markSeen(fingerprint, at)
    }

    override suspend fun pausedContacts(): Set<String> = store.pausedContacts()

    override suspend fun setPaused(fingerprint: String, paused: Boolean) = store.setPaused(fingerprint, paused)

    private suspend fun ownLocked(): ByteArray =
        own ?: (store.ownSecret()?.takeIf { it.size == PresenceTags.SECRET_BYTES } ?: newSecret().also { store.setOwnSecret(it) })
            .also { own = it }

    private suspend fun contactsLocked(): Map<String, ByteArray> = contacts ?: store.contactSecrets().also { contacts = it }

    private fun newSecret() = ByteArray(PresenceTags.SECRET_BYTES).also(random::nextBytes)

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private companion object {
        const val SEEN_WRITE_INTERVAL_MS = 60_000L
    }
}
