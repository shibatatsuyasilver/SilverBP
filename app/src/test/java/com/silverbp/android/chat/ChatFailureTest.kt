package com.silverbp.android.chat

import com.silverbp.android.R
import com.silverbp.android.recognition.chat.ChatHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ChatFailureTest {
    @Test
    fun `network parsing and other failures have distinct safe messages`() {
        assertEquals(R.string.capture_err_invalid_key, chatFailureMessage(ChatHttpException(401)))
        assertEquals(R.string.chat_err_quota, chatFailureMessage(ChatHttpException(429)))
        assertEquals(R.string.chat_err_model, chatFailureMessage(ChatHttpException(404)))
        assertEquals(R.string.chat_err_retry, chatFailureMessage(ChatHttpException(500)))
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
    fun `titles use the first message locally and truncate at a code point boundary`() {
        assertEquals("Hello", ChatTitleGenerator.generate("\n  # Hello?\nsecond line"))
        assertNull(ChatTitleGenerator.generate("  "))
        assertNull(ChatTitleGenerator.generate("？？"))
        val title = "a".repeat(19) + "🙂"
        assertEquals(title, ChatTitleGenerator.generate(title + "extra"))
    }
}
