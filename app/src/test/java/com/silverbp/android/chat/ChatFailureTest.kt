package com.silverbp.android.chat

import com.silverbp.android.R
import kotlinx.coroutines.CancellationException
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
    fun `titles use the first message locally and truncate at a code point boundary`() {
        assertEquals("Hello", ChatTitleGenerator.generate("\n  # Hello?\nsecond line"))
        assertNull(ChatTitleGenerator.generate("  "))
        assertNull(ChatTitleGenerator.generate("？？"))
        val title = "a".repeat(19) + "🙂"
        assertEquals(title, ChatTitleGenerator.generate(title + "extra"))
    }
}
