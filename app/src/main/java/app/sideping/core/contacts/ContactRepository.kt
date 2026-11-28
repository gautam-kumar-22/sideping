package app.sideping.core.contacts

import androidx.room.withTransaction
import app.sideping.core.common.Clock
import app.sideping.core.database.SidePingDatabase
import app.sideping.core.database.dao.ContactRow
import app.sideping.core.database.entity.TrustLevel
import app.sideping.core.database.entity.TrustedDeviceEntity
import app.sideping.core.database.entity.UserProfileEntity
import app.sideping.core.protocol.AuthenticatedPeer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

data class Contact(
    val fingerprint: String,
    val username: String,
    val identityKey: ByteArray,
    val trust: TrustLevel,
    val verifiedAt: Long?,
    /** Another, *verified* contact uses the same username with a different key. */
    val nameConflict: Boolean,
) {
    val verified: Boolean get() = trust == TrustLevel.VERIFIED

    override fun equals(other: Any?): Boolean =
        other is Contact && fingerprint == other.fingerprint && username == other.username &&
            trust == other.trust && verifiedAt == other.verifiedAt && nameConflict == other.nameConflict

    override fun hashCode(): Int = fingerprint.hashCode()
}

interface ContactRepository {
    fun observeContacts(): Flow<List<Contact>>
    suspend fun get(fingerprint: String): Contact?

    /** Stores a peer proven by the handshake. New contacts start UNVERIFIED (PROTOCOL.md §5). */
    suspend fun recordAuthenticated(peer: AuthenticatedPeer): Contact

    /** Call only after the user confirmed matching safety numbers. */
    suspend fun markVerified(fingerprint: String)
}

class DefaultContactRepository @Inject constructor(
    private val db: SidePingDatabase,
    private val clock: Clock,
) : ContactRepository {
    private val profiles = db.userProfileDao()
    private val devices = db.trustedDeviceDao()

    override fun observeContacts(): Flow<List<Contact>> = devices.observeContacts().map { rows -> rows.map { it.toContact(rows) } }

    override suspend fun get(fingerprint: String): Contact? {
        val rows = devices.contacts()
        return rows.firstOrNull { it.fingerprint == fingerprint }?.toContact(rows)
    }

    override suspend fun recordAuthenticated(peer: AuthenticatedPeer): Contact {
        db.withTransaction {
            val existing = profiles.getByFingerprint(peer.fingerprint)
            if (existing == null) {
                profiles.insert(
                    UserProfileEntity(
                        userId = peer.fingerprint,
                        username = peer.username,
                        displayName = peer.username,
                        publicKey = peer.identityKey,
                        fingerprint = peer.fingerprint,
                        isSelf = false,
                        createdAt = clock.nowMillis(),
                    ),
                )
                devices.insert(
                    TrustedDeviceEntity(
                        deviceId = peer.fingerprint,
                        userId = peer.fingerprint,
                        publicKey = peer.identityKey,
                        fingerprint = peer.fingerprint,
                        trustLevel = TrustLevel.UNVERIFIED,
                        verifiedAt = null,
                        keyChangedAt = null,
                    ),
                )
            } else if (existing.username != peer.username) {
                profiles.updateUsername(existing.userId, peer.username)
            }
        }
        return checkNotNull(get(peer.fingerprint))
    }

    override suspend fun markVerified(fingerprint: String) {
        devices.setTrust(fingerprint, TrustLevel.VERIFIED, clock.nowMillis())
    }

    private fun ContactRow.toContact(all: List<ContactRow>) = Contact(
        fingerprint = fingerprint,
        username = username,
        identityKey = publicKey,
        trust = trustLevel,
        verifiedAt = verifiedAt,
        nameConflict = all.any {
            it.fingerprint != fingerprint && it.username == username && it.trustLevel == TrustLevel.VERIFIED
        },
    )
}
