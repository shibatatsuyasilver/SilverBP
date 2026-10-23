package com.silverbp.android.backup

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BoundedInputTest {
    @Test fun `accepts exact limit and empty input`() {
        assertArrayEquals(byteArrayOf(1, 2), ByteArrayInputStream(byteArrayOf(1, 2)).readBounded(2))
        assertArrayEquals(byteArrayOf(), ByteArrayInputStream(byteArrayOf()).readBounded(0))
    }

    @Test fun `stops unbounded provider streams at the boundary`() {
        var read = 0
        val infinite = object : InputStream() {
            override fun read(): Int { read++; return 1 }
        }
        assertThrows(IOException::class.java) { infinite.readBounded(1024) }
        assertEquals(1025, read)
    }

    @Test fun `handles a provider that returns zero before data without looping`() {
        val input = object : InputStream() {
            var calls = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
            override fun read(): Int = if (calls++ == 0) 42 else -1
        }
        assertArrayEquals(byteArrayOf(42), input.readBounded(1))
    }
}
