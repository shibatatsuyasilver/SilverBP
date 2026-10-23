package com.silverbp.android.sync.transport

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class FrameChannelSecurityTest {
    @Test fun `only EOF before the first prefix byte is a clean close`() = runBlocking {
        assertNull(StreamFrameChannel(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream()).receive())
        for (bytes in listOf(byteArrayOf(0), byteArrayOf(0, 0, 0), byteArrayOf(0, 0, 0, 2, 1))) {
            try {
                StreamFrameChannel(ByteArrayInputStream(bytes), ByteArrayOutputStream()).receive()
                fail("Truncated frame accepted")
            } catch (_: EOFException) { }
        }
    }

    @Test fun `cancellation closes a blocked stream and releases the worker`() = runBlocking {
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val input = object : InputStream() {
            override fun read(): Int {
                entered.countDown()
                check(closed.await(5, TimeUnit.SECONDS)) { "Stream cancellation did not close input" }
                throw IOException("closed")
            }
            override fun close() { closed.countDown() }
        }
        withTimeout(4_000) {
            val read = async(Dispatchers.IO) { StreamFrameChannel(input, ByteArrayOutputStream()).receive() }
            assertTrue(withContext(Dispatchers.IO) { entered.await(2, TimeUnit.SECONDS) })
            read.cancelAndJoin()
            assertEquals(0L, closed.count)
        }
    }
}
