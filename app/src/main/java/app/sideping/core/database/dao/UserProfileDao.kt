package app.sideping.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.sideping.core.database.entity.UserProfileEntity
import kotlinx.coroutines.flow.Flow

class PhotoHashRow(
    val fingerprint: String,
    @ColumnInfo(name = "photo_hash") val photoHash: String,
)

@Dao
interface UserProfileDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(profile: UserProfileEntity)

    @Query("SELECT * FROM user_profiles WHERE is_self = 1 LIMIT 1")
    suspend fun getSelf(): UserProfileEntity?

    @Query("SELECT * FROM user_profiles WHERE is_self = 1 LIMIT 1")
    fun observeSelf(): Flow<UserProfileEntity?>

    @Query("SELECT * FROM user_profiles WHERE user_id = :userId")
    suspend fun getById(userId: String): UserProfileEntity?

    @Query("UPDATE user_profiles SET registration_id = :registrationId WHERE is_self = 1")
    suspend fun setSelfRegistrationId(registrationId: Int)

    @Query("SELECT * FROM user_profiles WHERE fingerprint = :fingerprint")
    suspend fun getByFingerprint(fingerprint: String): UserProfileEntity?

    @Query("SELECT * FROM user_profiles WHERE is_self = 0 AND username = :username")
    suspend fun contactsNamed(username: String): List<UserProfileEntity>

    @Query("UPDATE user_profiles SET username = :username, display_name = :username WHERE user_id = :userId")
    suspend fun updateUsername(userId: String, username: String)

    @Query("UPDATE user_profiles SET photo_hash = :hash WHERE fingerprint = :fingerprint")
    suspend fun setPhotoHash(fingerprint: String, hash: String?)

    @Query("UPDATE user_profiles SET photo_hash = :hash WHERE is_self = 1")
    suspend fun setSelfPhotoHash(hash: String?)

    @Query("SELECT fingerprint, photo_hash FROM user_profiles WHERE photo_hash IS NOT NULL")
    fun observePhotoHashes(): Flow<List<PhotoHashRow>>

    @Query("UPDATE user_profiles SET display_name = :displayName WHERE user_id = :userId")
    suspend fun updateDisplayName(userId: String, displayName: String)
}
