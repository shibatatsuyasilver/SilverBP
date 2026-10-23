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
