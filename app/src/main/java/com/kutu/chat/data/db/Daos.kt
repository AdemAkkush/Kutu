package com.kutu.chat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats ORDER BY pinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<ChatEntity>>

    @Query(
        "SELECT DISTINCT c.* FROM chats c LEFT JOIN messages m ON m.chatId = c.id " +
            "WHERE c.title LIKE '%' || :query || '%' OR m.content LIKE '%' || :query || '%' " +
            "ORDER BY c.pinned DESC, c.updatedAt DESC",
    )
    fun search(query: String): Flow<List<ChatEntity>>

    @Query("SELECT * FROM chats WHERE id = :id")
    fun observe(id: Long): Flow<ChatEntity?>

    @Query("SELECT * FROM chats WHERE id = :id")
    suspend fun get(id: Long): ChatEntity?

    @Query("SELECT * FROM chats ORDER BY updatedAt DESC LIMIT 1")
    suspend fun latest(): ChatEntity?

    @Insert
    suspend fun insert(chat: ChatEntity): Long

    @Update
    suspend fun update(chat: ChatEntity)

    @Query("DELETE FROM chats WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE chats SET updatedAt = :time WHERE id = :id")
    suspend fun touch(id: Long, time: Long)

    @Query("UPDATE chats SET title = :title, titleLocked = :locked WHERE id = :id")
    suspend fun setTitle(id: Long, title: String, locked: Boolean)

    @Query("UPDATE chats SET provider = :provider, model = :model WHERE id = :id")
    suspend fun setModel(id: Long, provider: String, model: String)

    @Query("UPDATE chats SET systemPrompt = :prompt WHERE id = :id")
    suspend fun setSystemPrompt(id: Long, prompt: String)

    @Query("UPDATE chats SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("SELECT * FROM chats ORDER BY id")
    suspend fun listAll(): List<ChatEntity>

    @Query("UPDATE chats SET summary = :summary, summarizedUpTo = :upTo WHERE id = :id")
    suspend fun setSummary(id: Long, summary: String, upTo: Long)

    @Query("UPDATE chats SET workspaceUri = :uri, workspaceName = :name WHERE id = :id")
    suspend fun setWorkspace(id: Long, uri: String, name: String)

    @Query("UPDATE chats SET agentAutoApprove = :autoApprove WHERE id = :id")
    suspend fun setAgentAutoApprove(id: Long, autoApprove: Boolean)

    @Query("SELECT COUNT(*) FROM chats")
    suspend fun countAll(): Int

    @Query("SELECT id FROM chats")
    suspend fun allIds(): List<Long>

    @Query("SELECT id FROM chats WHERE pinned = 0")
    suspend fun unpinnedIds(): List<Long>

    @Query("SELECT id FROM chats WHERE pinned = 0 AND updatedAt < :beforeMs")
    suspend fun olderUnpinnedIds(beforeMs: Long): List<Long>

    @Query("SELECT id FROM chats WHERE id NOT IN (SELECT DISTINCT chatId FROM messages)")
    suspend fun emptyChatIds(): List<Long>
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY id")
    fun observe(chatId: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY id")
    suspend fun list(chatId: Long): List<MessageEntity>

    @Query("SELECT COUNT(*) FROM messages WHERE chatId = :chatId")
    suspend fun count(chatId: Long): Int

    @Query("SELECT COUNT(*) FROM messages")
    suspend fun countAll(): Int

    @Insert
    suspend fun insert(message: MessageEntity): Long

    @Update
    suspend fun update(message: MessageEntity)

    /** [fromId] ve sonrasındaki tüm mesajları siler. */
    @Query("DELETE FROM messages WHERE chatId = :chatId AND id >= :fromId")
    suspend fun deleteFrom(chatId: Long, fromId: Long)

    /** [afterId] sonrasındaki tüm mesajları siler ([afterId] korunur). */
    @Query("DELETE FROM messages WHERE chatId = :chatId AND id > :afterId")
    suspend fun deleteAfter(chatId: Long, afterId: Long)

    /** Bir sohbetteki tüm mesajları siler (sohbet kaydı ve ayarları korunur). */
    @Query("DELETE FROM messages WHERE chatId = :chatId")
    suspend fun deleteAllInChat(chatId: Long)

    @Query("SELECT * FROM messages WHERE status = $STATUS_STREAMING")
    suspend fun streaming(): List<MessageEntity>

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: Long): MessageEntity?

    @Query("SELECT attachments FROM messages WHERE attachments != ''")
    suspend fun allAttachmentJson(): List<String>

    @Query("SELECT attachments FROM messages WHERE chatId = :chatId AND attachments != ''")
    suspend fun attachmentJsonOfChat(chatId: Long): List<String>
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories ORDER BY createdAt DESC")
    suspend fun list(): List<MemoryEntity>

    @Insert
    suspend fun insert(memory: MemoryEntity): Long

    @Update
    suspend fun update(memory: MemoryEntity)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM memories")
    suspend fun deleteAll()
}

@Dao
interface PersonaDao {
    @Query("SELECT * FROM personas ORDER BY createdAt")
    fun observeAll(): Flow<List<PersonaEntity>>

    @Query("SELECT * FROM personas ORDER BY createdAt")
    suspend fun list(): List<PersonaEntity>

    @Insert
    suspend fun insert(persona: PersonaEntity): Long

    @Update
    suspend fun update(persona: PersonaEntity)

    @Query("DELETE FROM personas WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface TemplateDao {
    @Query("SELECT * FROM templates ORDER BY createdAt")
    fun observeAll(): Flow<List<TemplateEntity>>

    @Query("SELECT * FROM templates ORDER BY createdAt")
    suspend fun list(): List<TemplateEntity>

    @Insert
    suspend fun insert(template: TemplateEntity): Long

    @Update
    suspend fun update(template: TemplateEntity)

    @Query("DELETE FROM templates WHERE id = :id")
    suspend fun delete(id: Long)
}
