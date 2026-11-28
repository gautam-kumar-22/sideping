package app.sideping.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.sideping.core.database.entity.ConversationEntity
import app.sideping.core.database.entity.ConversationMemberEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertConversation(conversation: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMembers(members: List<ConversationMemberEntity>)

    @Transaction
    suspend fun createWithMembers(conversation: ConversationEntity, members: List<ConversationMemberEntity>) {
        insertConversation(conversation)
        insertMembers(members)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversationIfAbsent(conversation: ConversationEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMembersIfAbsent(members: List<ConversationMemberEntity>)

    @Query("SELECT * FROM conversations ORDER BY COALESCE(last_message_at, created_at) DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversation_members WHERE conversation_id = :conversationId AND removed_at IS NULL")
    suspend fun activeMembers(conversationId: String): List<ConversationMemberEntity>

    @Query("DELETE FROM conversations WHERE conversation_id = :conversationId")
    suspend fun delete(conversationId: String)
}
