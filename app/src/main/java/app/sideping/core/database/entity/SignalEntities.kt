package app.sideping.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

// libsignal protocol state. `record` columns hold RecordCipher ciphertext, never plaintext keys.

/** Remote identity keys seen by libsignal, keyed by protocol address name. Public data. */
@Entity(tableName = "signal_identities")
data class SignalIdentityEntity(
    @PrimaryKey val address: String,
    @ColumnInfo(name = "identity_key", typeAffinity = ColumnInfo.BLOB) val identityKey: ByteArray,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(tableName = "signal_sessions", primaryKeys = ["address", "device_id"])
data class SignalSessionEntity(
    val address: String,
    @ColumnInfo(name = "device_id") val deviceId: Int,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray,
)

@Entity(tableName = "signal_prekeys")
data class SignalPreKeyEntity(
    @PrimaryKey val id: Int,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray,
)

@Entity(tableName = "signal_signed_prekeys")
data class SignalSignedPreKeyEntity(
    @PrimaryKey val id: Int,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(tableName = "signal_kyber_prekeys")
data class SignalKyberPreKeyEntity(
    @PrimaryKey val id: Int,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val record: ByteArray,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** Base keys already used with a last-resort Kyber prekey; lets libsignal reject replays. */
@Entity(
    tableName = "signal_kyber_prekeys_used",
    primaryKeys = ["kyber_prekey_id", "signed_prekey_id", "base_key"],
)
data class SignalKyberPreKeyUsedEntity(
    @ColumnInfo(name = "kyber_prekey_id") val kyberPreKeyId: Int,
    @ColumnInfo(name = "signed_prekey_id") val signedPreKeyId: Int,
    @ColumnInfo(name = "base_key", typeAffinity = ColumnInfo.BLOB) val baseKey: ByteArray,
)
