package app.sideping.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.sideping.core.database.entity.ConversationEntity
import app.sideping.core.database.entity.ConversationMemberEntity
import app.sideping.core.database.entity.GroupRecipientEntity
import app.sideping.core.database.entity.MessageEntity
import kotlinx.coroutines.flow.Flow

class PendingGroupRow(
    @Embedded val message: MessageEntity,
    @ColumnInfo(name = "group_recipient") val recipientId: String,
)

class RecipientCount(
    @ColumnInfo(name = "message_id") val messageId: String,
    val total: Int,
    val delivered: Int,
)

@Dao
interface GroupDao {
    @Query("SELECT * FROM conversations WHERE conversation_id = :id")
    suspend fun conversation(id: String): ConversationEntity?

    // Never REPLACE a conversation row: that would cascade-delete its messages.
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertConversation(conversation: ConversationEntity)

    @Query("UPDATE conversations SET title = :title, membership_version = :version, admin_id = :admin, left_at = :leftAt WHERE conversation_id = :id")
    suspend fun updateGroup(id: String, title: String, version: Long, admin: String, leftAt: Long?)

    @Query("UPDATE conversations SET left_at = :at WHERE conversation_id = :id")
    suspend fun setLeft(id: String, at: Long)

    @Query("SELECT * FROM conversations WHERE type = 'GROUP'")
    fun observeGroups(): Flow<List<ConversationEntity>>

    @Query("SELECT m.* FROM conversation_members m JOIN conversations c ON c.conversation_id = m.conversation_id WHERE c.type = 'GROUP'")
    fun observeGroupMembers(): Flow<List<ConversationMemberEntity>>

    @Query("SELECT * FROM conversation_members WHERE conversation_id = :id")
    suspend fun members(id: String): List<ConversationMemberEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMember(member: ConversationMemberEntity): Long

    @Query("UPDATE conversation_members SET removed_at = :removedAt, display_name = :name WHERE conversation_id = :id AND user_id = :user")
    suspend fun updateMember(id: String, user: String, name: String?, removedAt: Long?)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRecipients(rows: List<GroupRecipientEntity>)

    /** Upgrades a recipient's state; never downgrades DELIVERED/READ. */
    @Query(
        "UPDATE group_message_recipients SET delivery_state = :state WHERE message_id = :messageId AND recipient_id = :recipient " +
            "AND delivery_state NOT IN ('DELIVERED', 'READ') AND (:state != 'RELAYED' OR delivery_state IN ('QUEUED', 'PENDING_UNKNOWN'))",
    )
    suspend fun setRecipientState(messageId: String, recipient: String, state: String)

    @Query("SELECT COUNT(*) FROM group_message_recipients WHERE message_id = :messageId AND recipient_id = :recipient")
    suspend fun isRecipient(messageId: String, recipient: String): Int

    @Query(
        "SELECT m.*, r.recipient_id AS group_recipient FROM group_message_recipients r JOIN messages m ON m.message_id = r.message_id " +
            "WHERE r.recipient_id = :peer AND r.delivery_state IN ('QUEUED', 'SENT_TO_PEER', 'RELAYED', 'PENDING_UNKNOWN') " +
            "ORDER BY m.created_at ASC",
    )
    suspend fun pendingFor(peer: String): List<PendingGroupRow>

    @Query(
        "UPDATE group_message_recipients SET delivery_state = 'EXPIRED' WHERE delivery_state IN ('QUEUED', 'SENT_TO_PEER', 'RELAYED', 'PENDING_UNKNOWN') " +
            "AND message_id IN (SELECT message_id FROM messages WHERE created_at < :cutoff)",
    )
    suspend fun expireUnconfirmed(cutoff: Long)

    @Query(
        "SELECT r.message_id, COUNT(*) AS total, SUM(CASE WHEN r.delivery_state IN ('DELIVERED', 'READ') THEN 1 ELSE 0 END) AS delivered " +
            "FROM group_message_recipients r JOIN messages m ON m.message_id = r.message_id " +
            "WHERE m.conversation_id = :conversationId GROUP BY r.message_id",
    )
    fun observeRecipientCounts(conversationId: String): Flow<List<RecipientCount>>
}
