package com.silverbp.android.sync.transport

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Bidirectional framed byte channel. Each `send`/`receive` exchanges one
 * complete length-prefixed frame; chunking and reassembly are the channel's
 * concern.
 *
 * Wire layout per frame:
 * ```
 *   length : 4 bytes big-endian uint
 *   body   : `length` bytes (encrypted by Noise)
 * ```
 *
 * The framing length applies to whatever bytes the caller hands in (for
 * `NoiseTransport`, that's already-encrypted Noise output). Caller must
 * cap frame size at [SyncFraming.MAX_FRAME_BYTES].
 */
interface FrameChannel {
    /** Send one length-prefixed frame. Suspends if the underlying transport blocks. */
    suspend fun send(frame: ByteArray)

    /** Receive one length-prefixed frame. Returns null on clean end-of-stream. */
    suspend fun receive(): ByteArray?

    suspend fun close()
}

/**
 * Adapt a blocking [InputStream]/[OutputStream] pair (e.g. a TCP `Socket`'s
 * streams) to a coroutine-friendly [FrameChannel]. The actual blocking I/O
 * runs on the calling dispatcher; production callers should pump it on
 * `Dispatchers.IO`.
 */
class StreamFrameChannel(
    private val input: InputStream,
    private val output: OutputStream,
) : FrameChannel {
    private val din = DataInputStream(input)
    private val dout = DataOutputStream(output)

    override suspend fun send(frame: ByteArray): Unit = blockingIo {
        require(frame.size <= SyncFraming.MAX_FRAME_BYTES) {
            "frame too large: ${frame.size} > ${SyncFraming.MAX_FRAME_BYTES}"
        }
        dout.writeInt(frame.size)
        dout.write(frame)
        dout.flush()
    }

    override suspend fun receive(): ByteArray? = blockingIo {
        val first = din.read()
        if (first == -1) return@blockingIo null
        // EOF after any prefix byte is truncation, not a clean channel close.
        val len = (first shl 24) or (din.readUnsignedByte() shl 16) or
            (din.readUnsignedByte() shl 8) or din.readUnsignedByte()
        require(len in 0..SyncFraming.MAX_FRAME_BYTES) {
            "frame length out of range: $len"
        }
        val buf = ByteArray(len)
        din.readFully(buf)
        buf
    }

    // Coroutine timeouts must close blocking socket streams; SO_TIMEOUT alone
    // can be defeated by a peer sending one byte before each timeout expires.
    private suspend fun <T> blockingIo(block: () -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { closeStreams() }
            if (continuation.isActive) {
                try { continuation.resume(block()) }
                catch (e: Exception) { continuation.resumeWithException(e) }
            }
        }
    }

    private fun closeStreams() {
        runCatching { input.close() }
        runCatching { output.close() }
    }

    override suspend fun close() = closeStreams()
}

/**
 * In-memory back-to-back [FrameChannel] pair. Useful for testing the
 * Noise + CBOR pipeline without sockets.
 *
 * Returns `(a, b)` where bytes sent on `a` arrive at `b`'s `receive` and
 * vice-versa. Closing one side EOFs the other.
 */
object MemoryPipe {
    fun create(): Pair<FrameChannel, FrameChannel> {
        val aToB = Channel<ByteArray>(capacity = Channel.UNLIMITED)
        val bToA = Channel<ByteArray>(capacity = Channel.UNLIMITED)
        val a = ChannelFrameChannel(send = aToB, receive = bToA)
        val b = ChannelFrameChannel(send = bToA, receive = aToB)
        return a to b
    }
}

internal class ChannelFrameChannel(
    private val send: Channel<ByteArray>,
    private val receive: Channel<ByteArray>,
) : FrameChannel {
    override suspend fun send(frame: ByteArray) {
        send.send(frame)
    }

    override suspend fun receive(): ByteArray? {
        return try {
            receive.receive()
        } catch (e: kotlinx.coroutines.channels.ClosedReceiveChannelException) {
            null
        }
    }

    override suspend fun close() {
        send.close()
    }
}
