package app.sideping.core.identity

import app.sideping.core.common.Clock
import app.sideping.core.database.dao.UserProfileDao
import app.sideping.core.database.entity.UserProfileEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

data class LocalIdentity(
    val userId: String,
    val username: String,
    val displayName: String,
    val fingerprint: String,
)

interface IdentityRepository {
    fun observeLocalIdentity(): Flow<LocalIdentity?>

    /**
     * Creates the local identity. Idempotent: if one already exists it is returned unchanged,
     * and a key left over from an interrupted attempt is reused.
     */
    suspend fun createLocalIdentity(username: String): LocalIdentity
}

class DefaultIdentityRepository @Inject constructor(
    private val keyStore: IdentityKeyStore,
    private val profiles: UserProfileDao,
    private val clock: Clock,
) : IdentityRepository {

    override fun observeLocalIdentity(): Flow<LocalIdentity?> =
        profiles.observeSelf().map { it?.toIdentity() }

    override suspend fun createLocalIdentity(username: String): LocalIdentity {
        val valid = Username.validate(username)
        require(valid is Username.Result.Valid) { "Invalid username: $valid" }

        profiles.getSelf()?.let { return it.toIdentity() }

        val publicKey = keyStore.getOrCreate()
        val profile = UserProfileEntity(
            userId = UUID.randomUUID().toString(),
            username = valid.value,
            displayName = valid.value,
            publicKey = publicKey,
            fingerprint = Fingerprint.of(publicKey),
            isSelf = true,
            createdAt = clock.nowMillis(),
        )
        profiles.insert(profile)
        return profile.toIdentity()
    }

    private fun UserProfileEntity.toIdentity() = LocalIdentity(userId, username, displayName, fingerprint)
}
