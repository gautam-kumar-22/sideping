package app.sideping.core.presence

import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.PresenceEntity
import app.sideping.core.security.RecordCipher
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface PresenceStore {
    suspend fun ownSecret(): ByteArray?
    suspend fun setOwnSecret(secret: ByteArray)
    suspend fun contactSecrets(): Map<String, ByteArray>
    suspend fun setContactSecret(fingerprint: String, secret: ByteArray)
    suspend fun clearContactSecret(fingerprint: String)
    suspend fun markSeen(fingerprint: String, at: Long)
    fun observeLastSeen(): Flow<Map<String, Long>>
    suspend fun pausedContacts(): Set<String>
    suspend fun setPaused(fingerprint: String, paused: Boolean)
}

/** Secrets are sealed with [RecordCipher] (AAD names the row), never stored in the clear. */
class RoomPresenceStore @Inject constructor(
    db: SidePingDatabase,
    private val cipher: RecordCipher,
) : PresenceStore {
    private val dao = db.presenceDao()

    override suspend fun ownSecret(): ByteArray? = dao.get(SELF)?.sealedSecret?.let { open(SELF, it) }

    override suspend fun setOwnSecret(secret: ByteArray) {
        dao.upsert(PresenceEntity(SELF, isSelf = true, sealedSecret = seal(SELF, secret), lastSeenAt = null))
    }

    override suspend fun contactSecrets(): Map<String, ByteArray> =
        dao.contactSecrets().mapNotNull { row -> row.sealedSecret?.let { s -> open(row.userId, s)?.let { row.userId to it } } }.toMap()

    override suspend fun setContactSecret(fingerprint: String, secret: ByteArray) {
        val existing = dao.get(fingerprint)
        dao.upsert(
            PresenceEntity(
                fingerprint,
                isSelf = false,
                sealedSecret = seal(fingerprint, secret),
                lastSeenAt = existing?.lastSeenAt,
                autoPaused = existing?.autoPaused ?: false,
            ),
        )
    }

    override suspend fun clearContactSecret(fingerprint: String) = dao.clearSecret(fingerprint)

    override suspend fun markSeen(fingerprint: String, at: Long) {
        dao.ensureRow(fingerprint)
        dao.setLastSeen(fingerprint, at)
    }

    override suspend fun pausedContacts(): Set<String> = dao.paused().toSet()

    override suspend fun setPaused(fingerprint: String, paused: Boolean) {
        dao.ensureRow(fingerprint)
        dao.setPaused(fingerprint, paused)
    }

    override fun observeLastSeen(): Flow<Map<String, Long>> =
        dao.observeLastSeen().map { rows -> rows.associate { it.userId to it.lastSeenAt } }

    private fun aad(id: String) = "presence|$id".toByteArray()

    private fun seal(id: String, secret: ByteArray) = cipher.seal(secret, aad(id))

    /** A row that fails to decrypt is treated as missing (it is re-sent on the next connection). */
    private fun open(id: String, blob: ByteArray): ByteArray? = runCatching { cipher.open(blob, aad(id)) }.getOrNull()

    private companion object {
        const val SELF = "self"
    }
}
