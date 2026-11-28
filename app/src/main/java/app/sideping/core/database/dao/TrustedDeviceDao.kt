package app.sideping.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.sideping.core.database.entity.TrustLevel
import app.sideping.core.database.entity.TrustedDeviceEntity
import kotlinx.coroutines.flow.Flow

class ContactRow(
    val fingerprint: String,
    val username: String,
    @ColumnInfo(name = "public_key") val publicKey: ByteArray,
    @ColumnInfo(name = "trust_level") val trustLevel: TrustLevel,
    @ColumnInfo(name = "verified_at") val verifiedAt: Long?,
)

@Dao
interface TrustedDeviceDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(device: TrustedDeviceEntity)

    @Query("UPDATE trusted_devices SET trust_level = :trust, verified_at = :at WHERE fingerprint = :fingerprint")
    suspend fun setTrust(fingerprint: String, trust: TrustLevel, at: Long)

    @Query(CONTACTS)
    fun observeContacts(): Flow<List<ContactRow>>

    @Query(CONTACTS)
    suspend fun contacts(): List<ContactRow>

    private companion object {
        const val CONTACTS = """
            SELECT d.fingerprint, p.username, d.public_key, d.trust_level, d.verified_at
            FROM trusted_devices d JOIN user_profiles p ON p.user_id = d.user_id
            WHERE p.is_self = 0
            ORDER BY p.username COLLATE NOCASE
        """
    }
}
