package com.silverbp.android.coach.voice

/** The microphone provides complete 20 ms blocks at a supported hardware rate. */
internal object VoicePcm {
    const val RATE = 24_000
    const val BYTES_PER_FRAME = 2

    fun encode(input: ShortArray, rate: Int): ByteArray {
        // Whole blocks map to an integer number of samples, including 44.1 kHz.
        val frames = input.size * RATE / rate
        val pcm = ByteArray(frames * BYTES_PER_FRAME)
        for (frame in 0 until frames) {
            val sample = when {
                rate == RATE -> input[frame].toInt()
                rate > RATE -> {
                    // Average over each output interval. Integer positions keep fractional
                    // overlaps exact and suppress high-frequency aliases when decimating.
                    var pos = frame * rate
                    val end = pos + rate
                    var sum = 0L
                    while (pos < end) {
                        val index = pos / RATE
                        val next = minOf((index + 1) * RATE, end)
                        sum += input[index].toLong() * (next - pos)
                        pos = next
                    }
                    (sum / rate).toInt()
                }
                else -> {
                    val pos = frame * rate
                    val index = pos / RATE
                    val a = input[index].toInt()
                    val b = input[minOf(index + 1, input.lastIndex)].toInt()
                    a + (b - a) * (pos % RATE) / RATE
                }
            }
            pcm[2 * frame] = sample.toByte()
            pcm[2 * frame + 1] = (sample shr 8).toByte()
        }
        return pcm
    }
}

/**
 * One bounded FIFO per call. Generating a complete answer may take much less time
 * than speaking it. Never silently skip words when the playback budget is exhausted.
 * The engine serializes append, write, playback-head checks and flush together.
 */
internal class PcmPlaybackBuffer(capacity: Int = 30 * VoicePcm.RATE * VoicePcm.BYTES_PER_FRAME) {
    private val bytes = ByteArray(capacity)
    private var head = 0
    private var size = 0
    private var framesWritten = 0L

    val hasPending get() = size > 0

    fun isPlaying(playbackHead: Int) = hasPending || (playbackHead.toLong() and 0xffffffffL) < framesWritten

    fun append(pcm: ByteArray): Boolean {
        if (pcm.size % VoicePcm.BYTES_PER_FRAME != 0 || pcm.size > bytes.size - size) return false
        val tail = (head + size) % bytes.size
        val first = minOf(bytes.size - tail, pcm.size)
        pcm.copyInto(bytes, tail, 0, first)
        pcm.copyInto(bytes, 0, first)
        size += pcm.size
        return true
    }

    /** Advance only by the frames actually accepted by a non-blocking AudioTrack write. */
    fun writeTo(write: (ByteArray, Int, Int) -> Int): Int {
        val count = minOf(size, bytes.size - head)
        val written = write(bytes, head, count)
        check(written in 0..count && written % VoicePcm.BYTES_PER_FRAME == 0)
        head = (head + written) % bytes.size
        size -= written
        framesWritten += written / VoicePcm.BYTES_PER_FRAME
        return written
    }

    fun clear() {
        bytes.fill(0)
        head = 0
        size = 0
        framesWritten = 0L
    }
}
