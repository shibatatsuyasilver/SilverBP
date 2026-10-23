package com.silverbp.android.sync.transport

import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.protocol.ProtocolCodec
import com.silverbp.android.sync.protocol.ProtocolMessage
import org.junit.Assert.*
import org.junit.Test

class CborSecurityTest {
    @Test fun `lengths must fit available bytes before allocation`() {
        for (bytes in listOf(
            byteArrayOf(0x5b, 0x7f, -1, -1, -1, -1, -1, -1, -1),
            byteArrayOf(0x5a, 0x7f, -1, -1, -1),
            byteArrayOf(0x44, 1, 2),
            byteArrayOf(0x5b, -1, -1, -1, -1, -1, -1, -1, -1),
        )) assertThrows(IllegalArgumentException::class.java) { CborReader(bytes).readBytes() }
        assertThrows(IllegalArgumentException::class.java) { CborReader(byteArrayOf(0x9a.toByte(), 0x7f, -1, -1, -1)).readArrayHeader() }
        assertThrows(IllegalArgumentException::class.java) { CborReader(byteArrayOf(0x19, 1)).readUInt() }
    }

    @Test fun `deep unknown fields cannot overflow the stack`() {
        val nested = ByteArray(100) { 0x81.toByte() } + byteArrayOf(0)
        assertThrows(IllegalArgumentException::class.java) { CborReader(nested).skipValue() }
        val shallow = CborReader(byteArrayOf(0x82.toByte(), 0x81.toByte(), 0, 1))
        shallow.skipValue()
        assertEquals(0, shallow.remaining)
    }

    @Test fun `invalid utf8 and non finite numbers are rejected`() {
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            CborReader(byteArrayOf(0x62, 0xc0.toByte(), 0xaf.toByte())).readText()
        }
        val w = CborWriter().apply { writeDouble(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { CborReader(w.toByteArray()).readDouble() }
    }

    @Test fun `protocol rejects duplicate overflowing tags and trailing data`() {
        val duplicate = CborWriter().apply {
            writeMapHeader(2); writeUInt(1); writeUInt(9); writeUInt(1); writeUInt(9)
        }.toByteArray()
        val overflow = CborWriter().apply {
            writeMapHeader(1); writeUInt(1); writeUInt(0x100000009L)
        }.toByteArray()
        val trailing = ProtocolCodec.encode(ProtocolMessage.Bye) + byteArrayOf(0)
        for (bytes in listOf(duplicate, overflow, trailing)) {
            assertTrue(ProtocolCodec.decode(bytes) is ProtocolMessage.ProtocolError)
        }
    }

    @Test fun `hlc requires canonical hexadecimal`() {
        for (s in listOf("z".repeat(32), "A".repeat(32), "-" + "0".repeat(31))) {
            assertThrows(IllegalArgumentException::class.java) { Hlc(s) }
        }
    }
}
