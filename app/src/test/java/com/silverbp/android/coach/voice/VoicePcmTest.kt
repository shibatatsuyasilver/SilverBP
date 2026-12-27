package com.silverbp.android.coach.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePcmTest {
    @Test
    fun preservesSignedSamplesInLittleEndianOrder() {
        val pcm = VoicePcm.encode(shortArrayOf(0, Short.MIN_VALUE, Short.MAX_VALUE, -1, 0x1234), 24_000)
        assertArrayEquals(byteArrayOf(0, 0, 0, -128, -1, 127, -1, -1, 0x34, 0x12), pcm)
    }

    @Test
    fun everyHardwareRateProducesExactlyEightyMillisecondsWithoutGainChanges() {
        for (rate in listOf(16_000, 24_000, 44_100, 48_000)) {
            val pcm = VoicePcm.encode(ShortArray(rate * 80 / 1000) { -2472 }, rate)
            val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            assertEquals(1920, samples.remaining())
            while (samples.hasRemaining()) assertEquals(-2472, samples.get().toInt())
        }
    }

    @Test
    fun resamplingAveragesPairsAt48kAndInterpolatesAt16k() {
        val down = VoicePcm.encode(shortArrayOf(100, -40, 80, -100), 48_000)
        assertArrayEquals(byteArrayOf(30, 0, -10, -1), down)
        val up = VoicePcm.encode(shortArrayOf(0, 30, 60, 90), 16_000)
        assertArrayEquals(byteArrayOf(0, 0, 20, 0, 40, 0, 60, 0, 80, 0, 90, 0), up)
    }

    @Test
    fun partialWritesWrapAndRetainOrderWithoutOverwritingUnplayedSpeech() {
        val queue = PcmPlaybackBuffer(8)
        assertTrue(queue.append(byteArrayOf(1, 2, 3, 4, 5, 6)))
        assertFalse(queue.append(byteArrayOf(7))) // partial frame
        assertFalse(queue.append(byteArrayOf(7, 8, 9, 10))) // capacity
        assertEquals(0, queue.writeTo { _, _, _ -> 0 })
        val played = mutableListOf<Byte>()
        fun write() = queue.writeTo { bytes, offset, count ->
            val accepted = minOf(count, 4)
            played += bytes.slice(offset until offset + accepted)
            accepted
        }
        assertEquals(4, write())
        assertTrue(queue.append(byteArrayOf(7, 8, 9, 10, 11, 12)))
        while (queue.hasPending) write()
        assertEquals((1..12).map { it.toByte() }, played)
        assertTrue(queue.isPlaying(5)) // hardware still has one frame
        assertFalse(queue.isPlaying(6))
    }

    @Test
    fun bargeInClearsQueuedFramesAndResetsHardwareAccounting() {
        val queue = PcmPlaybackBuffer(8)
        queue.append(byteArrayOf(1, 2, 3, 4, 5, 6))
        queue.writeTo { _, _, _ -> 4 }
        assertTrue(queue.isPlaying(2))
        queue.clear()
        assertFalse(queue.isPlaying(0))
        assertTrue(queue.append(byteArrayOf(7, 8)))
        queue.writeTo { bytes, offset, count ->
            assertArrayEquals(byteArrayOf(7, 8), bytes.copyOfRange(offset, offset + count))
            count
        }
        assertFalse(queue.isPlaying(1))
    }
}
