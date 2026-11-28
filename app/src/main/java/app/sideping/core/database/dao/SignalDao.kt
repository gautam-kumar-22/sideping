package app.sideping.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.sideping.core.database.entity.SignalIdentityEntity
import app.sideping.core.database.entity.SignalKyberPreKeyEntity
import app.sideping.core.database.entity.SignalKyberPreKeyUsedEntity
import app.sideping.core.database.entity.SignalPreKeyEntity
import app.sideping.core.database.entity.SignalSessionEntity
import app.sideping.core.database.entity.SignalSignedPreKeyEntity

/**
 * Blocking DAO: libsignal's store interfaces are synchronous. Callers must run on a
 * background dispatcher.
 */
@Dao
interface SignalDao {
    @Query("SELECT * FROM signal_identities WHERE address = :address")
    fun identity(address: String): SignalIdentityEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertIdentity(entity: SignalIdentityEntity)

    @Query("SELECT * FROM signal_sessions WHERE address = :address AND device_id = :deviceId")
    fun session(address: String, deviceId: Int): SignalSessionEntity?

    @Query("SELECT device_id FROM signal_sessions WHERE address = :address AND device_id != 1")
    fun subDeviceIds(address: String): List<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSession(entity: SignalSessionEntity)

    @Query("DELETE FROM signal_sessions WHERE address = :address AND device_id = :deviceId")
    fun deleteSession(address: String, deviceId: Int)

    @Query("DELETE FROM signal_sessions WHERE address = :address")
    fun deleteSessions(address: String)

    @Query("SELECT * FROM signal_prekeys WHERE id = :id")
    fun preKey(id: Int): SignalPreKeyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPreKey(entity: SignalPreKeyEntity)

    @Query("DELETE FROM signal_prekeys WHERE id = :id")
    fun deletePreKey(id: Int)

    @Query("SELECT * FROM signal_signed_prekeys WHERE id = :id")
    fun signedPreKey(id: Int): SignalSignedPreKeyEntity?

    @Query("SELECT * FROM signal_signed_prekeys ORDER BY id")
    fun signedPreKeys(): List<SignalSignedPreKeyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSignedPreKey(entity: SignalSignedPreKeyEntity)

    @Query("DELETE FROM signal_signed_prekeys WHERE id = :id")
    fun deleteSignedPreKey(id: Int)

    @Query("SELECT * FROM signal_kyber_prekeys WHERE id = :id")
    fun kyberPreKey(id: Int): SignalKyberPreKeyEntity?

    @Query("SELECT * FROM signal_kyber_prekeys ORDER BY id")
    fun kyberPreKeys(): List<SignalKyberPreKeyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertKyberPreKey(entity: SignalKyberPreKeyEntity)

    /** Returns -1 if this (kyber, signed, base key) combination was already recorded. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertKyberPreKeyUse(entity: SignalKyberPreKeyUsedEntity): Long
}
