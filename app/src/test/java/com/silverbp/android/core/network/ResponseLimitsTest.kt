package com.silverbp.android.core.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ResponseLimitsTest {
    @Test fun `SSE budget counts CRLF and UTF8 bytes rather than decoded character lengths`() {
        val source = Buffer().writeUtf8("病歷\r\n\r\n")
        val (line, consumed) = source.readLimitedLine(8)
        assertEquals("病歷", line)
        assertEquals(8L, consumed)
        assertThrows(IOException::class.java) { source.readLimitedLine(1) }
        assertEquals("" to 2L, source.readLimitedLine(2))
    }

    @Test fun `SSE total budget cannot be bypassed with empty CRLF lines`() {
        val source = Buffer().writeUtf8("\r\n\r\n\r\n")
        var remaining = 4L
        repeat(2) { remaining -= source.readLimitedLine(remaining).second }
        assertEquals(0L, remaining)
        assertThrows(IOException::class.java) { source.readLimitedLine(remaining) }
    }

    @Test fun `unterminated final SSE line is opt-in and still bounded in bytes`() {
        val source = Buffer().writeUtf8("病歷")
        assertThrows(IOException::class.java) { source.readLimitedLine(6) }
        assertThrows(IOException::class.java) { source.readLimitedLine(5, allowUnterminated = true) }
        assertEquals("病歷" to 6L, source.readLimitedLine(6, allowUnterminated = true))
    }

    @Test fun `exact limit UTF8 response remains readable`() {
        "病歷".toResponseBody("application/json".toMediaType()).use {
            assertEquals("病歷", it.readLimitedText(6))
        }
    }

    @Test fun `oversized declared length is rejected`() {
        "12345".toResponseBody().use {
            assertThrows(IOException::class.java) { it.readLimitedText(4) }
        }
    }

    @Test fun `unknown length cannot bypass allocation cap`() {
        val body = object : ResponseBody() {
            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source() = Buffer().writeUtf8("12345")
        }
        body.use { assertThrows(IOException::class.java) { it.readLimitedText(4) } }
    }
}
