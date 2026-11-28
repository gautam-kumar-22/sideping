package app.sideping.core.profile

import app.sideping.core.common.IO_DISPATCHER
import app.sideping.core.database.dao.UserProfileDao
import app.sideping.core.media.BlobStore
import app.sideping.core.media.EncryptedBlobStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Named

/**
 * Profile pictures: this phone's own and those received from contacts. All images here are
 * already sanitised JPEGs; files are encrypted at rest by [BlobStore].
 */
interface ProfilePhotos {
    /** Fingerprint → photo hash, for everyone with a photo (including this phone). */
    val hashes: Flow<Map<String, String>>

    suspend fun load(fingerprint: String): ByteArray?

    /** Sets or clears ([jpeg] = null) the photo for [fingerprint]. Returns false if unchanged. */
    suspend fun store(fingerprint: String, jpeg: ByteArray?, isSelf: Boolean): Boolean
}

class RoomProfilePhotos @Inject constructor(
    private val profiles: UserProfileDao,
    private val blobs: BlobStore,
    @Named(IO_DISPATCHER) private val io: CoroutineDispatcher,
) : ProfilePhotos {

    override val hashes: Flow<Map<String, String>> =
        profiles.observePhotoHashes().map { rows -> rows.associate { it.fingerprint to it.photoHash } }

    override suspend fun load(fingerprint: String): ByteArray? = withContext(io) { blobs.get(key(fingerprint)) }

    override suspend fun store(fingerprint: String, jpeg: ByteArray?, isSelf: Boolean): Boolean = withContext(io) {
        val current = if (isSelf) profiles.getSelf()?.photoHash else profiles.getByFingerprint(fingerprint)?.photoHash
        val hash = jpeg?.let(EncryptedBlobStore::sha256Hex)
        if (hash == current) return@withContext false
        if (jpeg == null) blobs.delete(key(fingerprint)) else blobs.put(key(fingerprint), jpeg)
        if (isSelf) profiles.setSelfPhotoHash(hash) else profiles.setPhotoHash(fingerprint, hash)
        true
    }

    private fun key(fingerprint: String) = "avatar/$fingerprint"
}
