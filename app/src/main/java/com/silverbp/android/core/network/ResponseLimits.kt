package com.silverbp.android.core.network

import okhttp3.ResponseBody
import okio.BufferedSource
import java.io.IOException

/** Includes unknown Content-Length and transparently decompressed HTTP bodies. */
internal fun ResponseBody.readLimitedText(maxBytes: Long = MAX_CLOUD_RESPONSE_BYTES): String {
    require(maxBytes in 1..MAX_CLOUD_RESPONSE_BYTES)
    if (contentLength() > maxBytes) throw IOException("Response exceeds size limit")
    val source = source()
    source.request(maxBytes + 1)
    if (source.buffer.size > maxBytes) throw IOException("Response exceeds size limit")
    return source.buffer.readUtf8()
}

internal const val MAX_CLOUD_RESPONSE_BYTES = 2L * 1024L * 1024L

/** Count the bytes consumed on the wire, including both bytes of CRLF line endings. */
internal fun BufferedSource.readLimitedLine(maxBytes: Long, allowUnterminated: Boolean = false): Pair<String, Long> {
    require(maxBytes in 0..MAX_CLOUD_RESPONSE_BYTES)
    val newline = indexOf('\n'.code.toByte(), 0, maxBytes)
    if (newline < 0 && allowUnterminated && !request(maxBytes + 1)) {
        val remaining = buffer.size
        return readUtf8(remaining) to remaining
    }
    if (newline < 0) throw IOException("Response line exceeds size limit or is truncated")
    return readUtf8LineStrict(newline) to (newline + 1)
}
