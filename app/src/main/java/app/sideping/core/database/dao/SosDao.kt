package app.sideping.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.sideping.core.database.entity.SosAlertEntity
import app.sideping.core.database.entity.SosRecipientEntity
import kotlinx.coroutines.flow.Flow

class SosCount(
    @ColumnInfo(name = "alert_id") val alertId: String,
    val total: Int,
    val delivered: Int,
)

@Dao
interface SosDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(alert: SosAlertEntity): Long

    @Query("SELECT * FROM sos_alerts WHERE alert_id = :id")
    suspend fun get(id: String): SosAlertEntity?

    @Query("UPDATE sos_alerts SET payload = :payload, cancelled_at = :at WHERE alert_id = :id AND cancelled_at IS NULL")
    suspend fun cancel(id: String, payload: ByteArray, at: Long)

    @Query("SELECT * FROM sos_alerts ORDER BY received_at DESC")
    fun observeAll(): Flow<List<SosAlertEntity>>

    @Query("SELECT * FROM sos_alerts WHERE outgoing = 1 AND cancelled_at IS NULL LIMIT 1")
    suspend fun activeOutgoing(): SosAlertEntity?

    @Query("SELECT COUNT(*) FROM sos_alerts WHERE sender_id = :sender AND outgoing = 0 AND received_at > :since")
    suspend fun countFromSince(sender: String, since: Long): Int

    @Query("DELETE FROM sos_alerts WHERE outgoing = 0 AND cancelled_at IS NOT NULL")
    suspend fun clearResolvedIncoming()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRecipients(rows: List<SosRecipientEntity>)

    @Query(
        "UPDATE sos_recipients SET delivery_state = :state WHERE alert_id = :id AND recipient_id = :recipient " +
            "AND delivery_state NOT IN ('DELIVERED', 'READ') AND (:state != 'RELAYED' OR delivery_state = 'QUEUED')",
    )
    suspend fun setRecipientState(id: String, recipient: String, state: String)

    @Query("SELECT COUNT(*) FROM sos_recipients WHERE alert_id = :id AND recipient_id = :recipient")
    suspend fun isRecipient(id: String, recipient: String): Int

    /** Outgoing alerts (active or cancelled) not yet confirmed by [peer]. */
    @Query(
        "SELECT a.* FROM sos_alerts a JOIN sos_recipients r ON r.alert_id = a.alert_id " +
            "WHERE r.recipient_id = :peer AND r.delivery_state IN ('QUEUED', 'SENT_TO_PEER', 'RELAYED')",
    )
    suspend fun pendingFor(peer: String): List<SosAlertEntity>

    @Query("SELECT recipient_id FROM sos_recipients WHERE alert_id = :id")
    suspend fun recipients(id: String): List<String>

    @Query(
        "SELECT alert_id, COUNT(*) AS total, SUM(CASE WHEN delivery_state IN ('DELIVERED', 'READ') THEN 1 ELSE 0 END) AS delivered " +
            "FROM sos_recipients GROUP BY alert_id",
    )
    fun observeCounts(): Flow<List<SosCount>>
}
