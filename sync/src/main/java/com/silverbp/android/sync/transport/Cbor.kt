package com.silverbp.android.sync.transport

import java.io.ByteArrayOutputStream

/**
 * Minimal CBOR (RFC 8949) encoder/decoder for our wire format. We need only
 * a small subset: uint / nint / bytes / text / array / map / null / bool /
 * float64. Uses the smallest length encoding so frames stay compact.
 *
 * iOS counterpart at `Packages/BPSharing/Sources/BPSharing/Transport/CBORCodec.swift`
 * mirrors this byte-for-byte. The cross-platform fixture test in `:sync`
 * unit tests + `BPSharingTests` exercises both decoders against the same
 * binary blob to guarantee interop.
 */
object Cbor {
    const val MT_UINT = 0
    const val MT_NINT = 1
    const val MT_BYTES = 2
    const val MT_TEXT = 3
    const val MT_ARRAY = 4
    const val MT_MAP = 5
    const val MT_TAG = 6
    const val MT_SIMPLE = 7

    const val SIMPLE_FALSE = 20
    const val SIMPLE_TRUE = 21
    const val SIMPLE_NULL = 22
    const val SIMPLE_FLOAT64 = 27
}

/** Streaming CBOR writer. Output retrievable via [toByteArray]. */
class CborWriter {
    private val buf = ByteArrayOutputStream()

    fun writeUInt(value: Long) {
        require(value >= 0) { "writeUInt: value must be >= 0, got $value" }
        writeHeader(Cbor.MT_UINT, value)
    }

    /** Writes a signed integer using uint/nint major types per RFC 8949. */
    fun writeInt(value: Long) {
        if (value >= 0) {
            writeHeader(Cbor.MT_UINT, value)
        } else {
            // CBOR negative encoding: -1 - n  →  n
            writeHeader(Cbor.MT_NINT, -1L - value)
        }
    }

    fun writeText(s: String) {
        val utf8 = s.toByteArray(Charsets.UTF_8)
        writeHeader(Cbor.MT_TEXT, utf8.size.toLong())
        buf.write(utf8)
    }

    fun writeBytes(b: ByteArray) {
        writeHeader(Cbor.MT_BYTES, b.size.toLong())
        buf.write(b)
    }

    fun writeArrayHeader(size: Int) {
        require(size >= 0)
        writeHeader(Cbor.MT_ARRAY, size.toLong())
    }

    fun writeMapHeader(size: Int) {
        require(size >= 0)
        writeHeader(Cbor.MT_MAP, size.toLong())
    }

    fun writeBool(value: Boolean) {
        val s = if (value) Cbor.SIMPLE_TRUE else Cbor.SIMPLE_FALSE
        buf.write((Cbor.MT_SIMPLE shl 5) or s)
    }

    fun writeNull() {
        buf.write((Cbor.MT_SIMPLE shl 5) or Cbor.SIMPLE_NULL)
    }

    fun writeDouble(value: Double) {
        buf.write((Cbor.MT_SIMPLE shl 5) or Cbor.SIMPLE_FLOAT64)
        val bits = java.lang.Double.doubleToRawLongBits(value)
        for (i in 7 downTo 0) buf.write(((bits shr (i * 8)) and 0xFF).toInt())
    }

    fun toByteArray(): ByteArray = buf.toByteArray()

    private fun writeHeader(majorType: Int, length: Long) {
        require(length >= 0)
        val mt = majorType shl 5
        when {
            length <= 23L -> buf.write(mt or length.toInt())
            length <= 0xFFL -> {
                buf.write(mt or 24)
                buf.write(length.toInt() and 0xFF)
            }
            length <= 0xFFFFL -> {
                buf.write(mt or 25)
                buf.write(((length shr 8) and 0xFF).toInt())
                buf.write((length and 0xFF).toInt())
            }
            length <= 0xFFFF_FFFFL -> {
                buf.write(mt or 26)
                for (i in 3 downTo 0) buf.write(((length shr (i * 8)) and 0xFF).toInt())
            }
            else -> {
                buf.write(mt or 27)
                for (i in 7 downTo 0) buf.write(((length shr (i * 8)) and 0xFF).toInt())
            }
        }
    }
}

/** Bounded reader: every allocation and recursive skip is checked before consuming input. */
class CborReader(private val bytes: ByteArray) {
    private var pos = 0
    init { require(bytes.size <= SyncFraming.MAX_FRAME_BYTES) { "CBOR frame too large" } }
    val remaining: Int get() = bytes.size - pos

    private fun need(count: Int) {
        require(count >= 0 && count <= remaining) { "CBOR: truncated value" }
    }

    fun peekFirstByte(): Int { need(1); return bytes[pos].toInt() and 0xFF }
    fun peekMajorType(): Int = peekFirstByte() ushr 5
    fun isNextNull(): Boolean = remaining > 0 && peekFirstByte() == 0xf6
    fun consumeNull() { require(isNextNull()) { "CBOR: expected null" }; pos++ }

    fun readBool(): Boolean = when (peekFirstByte()) {
        0xf4 -> { pos++; false }
        0xf5 -> { pos++; true }
        else -> error("CBOR: expected bool")
    }

    fun readDouble(): Double {
        require(peekFirstByte() == 0xfb) { "CBOR: expected float64" }
        pos++
        need(8)
        var bits = 0L
        repeat(8) { bits = (bits shl 8) or (bytes[pos++].toLong() and 0xFF) }
        return java.lang.Double.longBitsToDouble(bits).also {
            require(it.isFinite()) { "CBOR: non-finite float" }
        }
    }

    fun readUInt(): Long {
        val (mt, len) = readHeader()
        require(mt == Cbor.MT_UINT) { "CBOR: expected uint" }
        return len
    }

    fun readUIntInt(): Int = readUInt().also {
        require(it <= Int.MAX_VALUE) { "CBOR: integer out of range" }
    }.toInt()

    fun readInt(): Long {
        val (mt, len) = readHeader()
        return when (mt) {
            Cbor.MT_UINT -> len
            Cbor.MT_NINT -> -1L - len
            else -> error("CBOR: expected int")
        }
    }

    private fun length(expected: Int, max: Int): Int {
        val (mt, len) = readHeader()
        require(mt == expected && len <= max.toLong()) { "CBOR: invalid type or length" }
        val count = len.toInt()
        // Every array member needs at least one byte; every map entry needs two.
        need(if (expected == Cbor.MT_MAP) count * 2 else count)
        return count
    }

    fun readText(): String {
        val count = length(Cbor.MT_TEXT, remaining)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return decoder.decode(java.nio.ByteBuffer.wrap(bytes, pos, count)).toString().also { pos += count }
    }

    fun readBytes(): ByteArray {
        val count = length(Cbor.MT_BYTES, remaining)
        return bytes.copyOfRange(pos, pos + count).also { pos += count }
    }

    fun readArrayHeader(): Int = length(Cbor.MT_ARRAY, MAX_COLLECTION_ITEMS)
    fun readMapHeader(): Int = length(Cbor.MT_MAP, MAX_COLLECTION_ITEMS)

    fun skipValue() = skipValue(0)

    private fun skipValue(depth: Int) {
        require(depth <= MAX_NESTING_DEPTH) { "CBOR: nesting too deep" }
        if (isNextNull()) { consumeNull(); return }
        when (peekMajorType()) {
            Cbor.MT_UINT, Cbor.MT_NINT -> readInt()
            Cbor.MT_TEXT -> readText()
            Cbor.MT_BYTES -> readBytes()
            Cbor.MT_ARRAY -> repeat(readArrayHeader()) { skipValue(depth + 1) }
            Cbor.MT_MAP -> repeat(readMapHeader()) { skipValue(depth + 1); skipValue(depth + 1) }
            Cbor.MT_TAG -> { readHeader(); skipValue(depth + 1) }
            Cbor.MT_SIMPLE -> if (peekFirstByte() == 0xfb) readDouble() else readBool()
            else -> error("CBOR: unsupported type")
        }
    }

    private fun readHeader(): Pair<Int, Long> {
        val first = peekFirstByte()
        pos++
        val info = first and 0x1F
        val count = when (info) {
            in 0..23 -> 0
            24 -> 1
            25 -> 2
            26 -> 4
            27 -> 8
            else -> error("CBOR: indefinite or reserved length")
        }
        need(count)
        // This protocol uses signed Long values; uint64 values above Long.MAX_VALUE are invalid.
        if (count == 8) require(bytes[pos].toInt() >= 0) { "CBOR: uint64 overflow" }
        var value = if (count == 0) info.toLong() else 0L
        repeat(count) { value = (value shl 8) or (bytes[pos++].toLong() and 0xFF) }
        return (first ushr 5) to value
    }

    companion object {
        const val MAX_COLLECTION_ITEMS = 100_000
        const val MAX_NESTING_DEPTH = 32
    }
}
