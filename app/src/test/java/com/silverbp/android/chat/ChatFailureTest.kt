package com.silverbp.android.chat

import com.silverbp.android.R
import com.silverbp.android.recognition.chat.ChatRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ChatFailureTest {
    @Test
    fun `network parsing and other failures have distinct safe messages`() {
        assertEquals(R.string.chat_err_network, chatFailureMessage(IOException("private content")))
        assertEquals(R.string.chat_err_parse, chatFailureMessage(SerializationException("private content")))
        assertEquals(R.string.chat_err_retry, chatFailureMessage(IllegalStateException("private content")))
    }

    @Test
    fun `cancellation is preserved by error mapping and optional context`() {
        val cancelled = CancellationException("stop")
        assertSame(cancelled, assertThrows(CancellationException::class.java) { chatFailureMessage(cancelled) })
        assertSame(cancelled, assertThrows(CancellationException::class.java) { chatOptional { throw cancelled } })
        assertNull(chatOptional { throw IOException() })
    }

    @Test
    fun `title generation propagates cancellation but tolerates network failure`() = runTest {
        fun recognizer(error: Exception) = object : ChatRecognizer {
            override fun isReady() = true
            override fun supportsImages() = false
            override fun chat(messages: List<ChatMessage>): Flow<String> = flow { throw error }
        }
        val cancelled = CancellationException("stop")
        try {
            ChatTitleGenerator.generate("question", "answer", recognizer(cancelled))
            fail("Cancellation was swallowed")
        } catch (error: CancellationException) { assertSame(cancelled, error) }
        assertNull(ChatTitleGenerator.generate("question", "answer", recognizer(IOException())))
    }
}
