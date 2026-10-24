package com.silverbp.android.chat

import com.silverbp.android.core.db.ChatDao
import com.silverbp.android.core.db.ChatMessageEntity
import com.silverbp.android.core.db.ChatSessionEntity
import com.silverbp.android.core.db.SessionWithLastMessage
import com.silverbp.android.sync.ChatMessageSyncMapper
import com.silverbp.android.sync.ChatSessionSyncMapper
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncValue
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatImageBoundaryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun backupsNeverExportOrRestoreDeviceLocalAttachmentPaths() = runTest {
        val dao = MemoryChatDao()
        val mapper = ChatMessageSyncMapper(dao)
        val privateFile = temporary.newFile("private-key.xml")
        val record = mapper.encode(message("imported", privateFile.absolutePath), Hlc.ZERO)
        assertEquals(SyncValue.Null, record.payload[4])
        mapper.apply(record.copy(payload = record.payload + (4 to SyncValue.Text(privateFile.absolutePath))))
        assertNull(dao.rows.single().imagePath)
        ChatRepository(dao, temporary.newFolder("cache")).deleteSession("session")
        assertTrue(privateFile.exists())
    }

    @Test fun existingUntrustedPathsAreHiddenAndCannotDeletePrivateFiles() = runTest {
        val cache = temporary.newFolder("cache")
        val privateFile = temporary.newFile("database.db")
        val validImage = File(cache, "chat-images/01234567-89ab-cdef-0123-456789abcdef.jpg")
        validImage.parentFile!!.mkdirs()
        validImage.writeText("image")
        val dao = MemoryChatDao()
        dao.insertMessage(message("untrusted", privateFile.absolutePath))
        dao.insertMessage(message("valid", validImage.absolutePath))
        val repository = ChatRepository(dao, cache)
        val visible = repository.messagesFor("session")
        assertNull(visible.first { it.id == "untrusted" }.imagePath)
        assertEquals(validImage.canonicalPath, visible.first { it.id == "valid" }.imagePath)
        repository.deleteSession("session")
        assertTrue(privateFile.exists())
        assertFalse(validImage.exists())
    }

    @Test fun newAttachmentsCannotReferenceFilesOutsideTheChatCache() = runTest {
        val dao = MemoryChatDao()
        val repository = ChatRepository(dao, temporary.newFolder("cache"))
        assertTrue(runCatching { repository.appendUser("session", "hello", temporary.newFile("private.jpg").absolutePath) }.isFailure)
        assertTrue(dao.rows.isEmpty())
    }

    @Test fun messageAndSessionClearingDeleteOnlyUnreferencedImages() = runTest {
        val cache = temporary.newFolder("cache")
        val image = File(cache, "chat-images/01234567-89ab-cdef-0123-456789abcdef.jpg")
        image.parentFile!!.mkdirs()
        image.writeText("image")
        val dao = MemoryChatDao()
        dao.insertMessage(message("first", image.absolutePath))
        dao.insertMessage(message("second", image.absolutePath).copy(sessionId = "other-session"))
        val repository = ChatRepository(dao, cache)
        repository.deleteMessage("first")
        assertTrue(image.exists())
        repository.clear("other-session")
        assertFalse(image.exists())
    }

    @Test fun backupMessageReplacementRemovesOnlyImagesUnreferencedAfterCommit() = runTest {
        val cache = temporary.newFolder("cache")
        val image = image(cache)
        val dao = MemoryChatDao()
        dao.insertMessage(message("restored", image.absolutePath))
        dao.insertMessage(message("retained", image.absolutePath).copy(sessionId = "other"))
        val repository = ChatRepository(dao, cache)
        val mapper = ChatMessageSyncMapper(dao)
        repository.withBackupImageCleanup {
            mapper.apply(mapper.encode(message("restored", image.absolutePath), Hlc.ZERO))
            assertTrue(image.exists())
        }
        assertTrue(image.exists())
        repository.withBackupImageCleanup {
            mapper.apply(mapper.encode(message("retained", null), Hlc.ZERO).copy(deletedAt = 1))
            assertTrue(image.exists())
        }
        assertFalse(image.exists())
    }

    @Test fun backupSessionCascadeAndReplaceClearRemoveImagesAfterCommit() = runTest {
        val cache = temporary.newFolder("cache")
        val image = image(cache)
        val dao = MemoryChatDao()
        val repository = ChatRepository(dao, cache)
        val mapper = ChatSessionSyncMapper(dao)
        val session = ChatSessionEntity("session", "title", 0, 0)
        dao.upsertSession(session)
        dao.insertMessage(message("old", image.absolutePath))
        repository.withBackupImageCleanup {
            mapper.apply(mapper.encode(session, Hlc.ZERO))
            assertTrue(dao.rows.isEmpty())
            assertTrue(image.exists())
        }
        assertFalse(image.exists())
        image.writeText("replacement image")
        dao.insertMessage(message("old", image.absolutePath))
        repository.withBackupImageCleanup {
            // Replace-mode restore deletes all chat rows inside its Room transaction.
            dao.rows.clear()
            assertTrue(image.exists())
        }
        assertFalse(image.exists())
    }

    @Test fun rolledBackBackupRetainsImagesAndPostCommitCancellationStillCleansThem() = runTest {
        val cache = temporary.newFolder("cache")
        val image = image(cache)
        val dao = MemoryChatDao()
        val original = message("old", image.absolutePath)
        dao.insertMessage(original)
        val repository = ChatRepository(dao, cache)
        assertTrue(runCatching {
            repository.withBackupImageCleanup {
                dao.rows.clear()
                // Room restores the rows before withTransaction rethrows.
                dao.rows += original
                throw IllegalStateException("restore rolled back")
            }
        }.isFailure)
        assertTrue(image.exists())
        val cancelled = launch {
            repository.withBackupImageCleanup {
                dao.rows.clear()
                currentCoroutineContext().cancel()
            }
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertFalse(image.exists())
    }

    @Test fun localDeletesCleanImagesWhenCancelledAfterTheDatabaseMutation() = runTest {
        val cache = temporary.newFolder("cache")
        val image = image(cache)
        val dao = MemoryChatDao()
        val repository = ChatRepository(dao, cache)
        dao.afterDelete = {
            currentCoroutineContext().cancel()
            currentCoroutineContext().ensureActive()
        }
        for (operation in 0..2) {
            image.writeText("image")
            dao.insertMessage(message("old", image.absolutePath))
            val cancelled = launch {
                when (operation) {
                    0 -> repository.deleteMessage("old")
                    1 -> repository.deleteSession("session")
                    else -> repository.clear("session")
                }
            }
            cancelled.join()
            assertTrue(cancelled.isCancelled)
            assertFalse(image.exists())
        }
    }

    private fun image(cache: File) = File(cache, "chat-images/01234567-89ab-cdef-0123-456789abcdef.jpg").apply {
        parentFile!!.mkdirs()
        writeText("image")
    }

    private fun message(id: String, path: String?) = ChatMessageEntity(id, "session", "user", "hello", path, 0)

    private class MemoryChatDao : ChatDao {
        val rows = mutableListOf<ChatMessageEntity>()
        private val sessions = mutableMapOf<String, ChatSessionEntity>()
        var afterDelete: suspend () -> Unit = {}
        override suspend fun latestSession(): ChatSessionEntity? = null
        override suspend fun getSession(id: String): ChatSessionEntity? = null
        override fun observeAllSessions() = flowOf(emptyList<SessionWithLastMessage>())
        override suspend fun upsertSession(session: ChatSessionEntity) {
            if (sessions.put(session.id, session) != null) rows.removeAll { it.sessionId == session.id }
        }
        override suspend fun touchSession(id: String, updatedAt: Long) = Unit
        override suspend fun updateTitle(id: String, title: String, updatedAt: Long) = Unit
        override suspend fun deleteSession(id: String) { rows.removeAll { it.sessionId == id }; afterDelete() }
        override suspend fun imagePathsFor(sessionId: String) = rows.filter { it.sessionId == sessionId }.mapNotNull { it.imagePath }
        override suspend fun imagePathForMessage(id: String) = rows.firstOrNull { it.id == id }?.imagePath
        override suspend fun imagePathsInUse() = rows.mapNotNull { it.imagePath }.distinct()
        override fun observeMessages(sessionId: String) = flowOf(rows.filter { it.sessionId == sessionId })
        override suspend fun messagesFor(sessionId: String) = rows.filter { it.sessionId == sessionId }
        override suspend fun insertMessage(msg: ChatMessageEntity) { rows.removeAll { it.id == msg.id }; rows += msg }
        override suspend fun updateText(id: String, text: String) = Unit
        override suspend fun deleteMessage(id: String) { rows.removeAll { it.id == id }; afterDelete() }
        override suspend fun clearSession(sessionId: String) { rows.removeAll { it.sessionId == sessionId }; afterDelete() }
    }
}
