package com.silverbp.android.chat

import com.silverbp.android.core.db.ChatDao
import com.silverbp.android.core.db.ChatMessageEntity
import com.silverbp.android.core.db.ChatSessionEntity
import com.silverbp.android.core.db.SessionWithLastMessage
import kotlinx.coroutines.flow.flowOf

internal class MemoryChatDao : ChatDao {
    val rows = mutableListOf<ChatMessageEntity>()
    private val sessions = mutableMapOf<String, ChatSessionEntity>()
    var afterDelete: suspend () -> Unit = {}
    override suspend fun latestSession(): ChatSessionEntity? = null
    override suspend fun getSession(id: String): ChatSessionEntity? = sessions[id]
    override fun observeAllSessions() = flowOf(emptyList<SessionWithLastMessage>())
    override suspend fun upsertSession(session: ChatSessionEntity) {
        if (sessions.put(session.id, session) != null) rows.removeAll { it.sessionId == session.id }
    }
    override suspend fun touchSession(id: String, updatedAt: Long) = Unit
    override suspend fun updateTitle(id: String, title: String, updatedAt: Long) {
        sessions[id] = sessions.getValue(id).copy(title = title, updatedAt = updatedAt)
    }
    override suspend fun deleteSession(id: String) { rows.removeAll { it.sessionId == id }; afterDelete() }
    override suspend fun imagePathsFor(sessionId: String) = rows.filter { it.sessionId == sessionId }.mapNotNull { it.imagePath }
    override suspend fun imagePathForMessage(id: String) = rows.firstOrNull { it.id == id }?.imagePath
    override suspend fun imagePathsInUse() = rows.mapNotNull { it.imagePath }.distinct()
    override fun observeMessages(sessionId: String) = flowOf(rows.filter { it.sessionId == sessionId })
    override suspend fun messagesFor(sessionId: String) = rows.filter { it.sessionId == sessionId }
    override suspend fun insertMessage(msg: ChatMessageEntity) { rows.removeAll { it.id == msg.id }; rows += msg }
    override suspend fun updateText(id: String, text: String) {
        val index = rows.indexOfFirst { it.id == id }
        rows[index] = rows[index].copy(text = text)
    }
    override suspend fun deleteMessage(id: String) { rows.removeAll { it.id == id }; afterDelete() }
    override suspend fun clearSession(sessionId: String) { rows.removeAll { it.sessionId == sessionId }; afterDelete() }
}
