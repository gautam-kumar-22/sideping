package app.sideping.core.location

import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.entity.LocationShareOutEntity
import app.sideping.core.database.entity.SharedLocationEntity
import app.sideping.core.protocol.proto.LocationShare
import app.sideping.core.security.RecordCipher
import app.sideping.core.sos.SosLocation
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** A contact's live location as last received. [expiresAt] is in this phone's clock. */
data class SharedLocation(
    val sender: String,
    val shareId: String,
    val location: SosLocation?,
    val sentAt: Long,
    val receivedAt: Long,
    val expiresAt: Long,
)

data class OutgoingShare(val id: String, val recipients: Set<String>, val startedAt: Long, val expiresAt: Long)

interface LocationShareStore {
    fun observeIncoming(): Flow<List<SharedLocation>>
    suspend fun incoming(sender: String): SharedLocation?
    suspend fun saveIncoming(sender: String, share: LocationShare, receivedAt: Long, expiresAt: Long)
    suspend fun removeIncoming(sender: String)
    suspend fun purgeExpired(now: Long)
    fun observeOutgoing(): Flow<OutgoingShare?>
    suspend fun outgoing(): OutgoingShare?
    suspend fun setOutgoing(share: OutgoingShare?)
}

/** Received locations are kept only inside the sealed protobuf payload (AES-GCM at rest). */
class RoomLocationShareStore @Inject constructor(
    db: SidePingDatabase,
    private val cipher: RecordCipher,
) : LocationShareStore {
    private val dao = db.locationDao()

    override fun observeIncoming(): Flow<List<SharedLocation>> = dao.observeIncoming().map { rows -> rows.mapNotNull { it.toModel() } }

    override suspend fun incoming(sender: String): SharedLocation? = dao.incoming(sender)?.toModel()

    override suspend fun saveIncoming(sender: String, share: LocationShare, receivedAt: Long, expiresAt: Long) {
        dao.upsertIncoming(
            SharedLocationEntity(sender, share.shareId, cipher.seal(share.toByteArray(), aad(sender)), receivedAt, expiresAt),
        )
    }

    override suspend fun removeIncoming(sender: String) = dao.deleteIncoming(sender)

    override suspend fun purgeExpired(now: Long) = dao.purgeIncoming(now)

    override fun observeOutgoing(): Flow<OutgoingShare?> = dao.observeOutgoing().map { it?.toModel() }

    override suspend fun outgoing(): OutgoingShare? = dao.outgoing()?.toModel()

    override suspend fun setOutgoing(share: OutgoingShare?) {
        dao.clearOutgoing()
        if (share != null) {
            dao.upsertOutgoing(LocationShareOutEntity(share.id, share.recipients.joinToString(","), share.startedAt, share.expiresAt))
        }
    }

    private fun aad(sender: String) = "location|$sender".toByteArray()

    private fun SharedLocationEntity.toModel(): SharedLocation? {
        val share = runCatching { LocationShare.parseFrom(cipher.open(payload, aad(senderId))) }.getOrNull() ?: return null
        return SharedLocation(senderId, shareId, share.toLocation(), share.sentAt, receivedAt, expiresAt)
    }

    private fun LocationShareOutEntity.toModel() =
        OutgoingShare(shareId, recipients.split(',').filter { it.isNotBlank() }.toSet(), startedAt, expiresAt)
}

internal fun LocationShare.toLocation(): SosLocation? = if (hasFix) SosLocation(latitude, longitude, accuracyM) else null
