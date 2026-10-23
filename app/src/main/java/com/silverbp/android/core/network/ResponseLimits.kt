package com.silverbp.android.core.network

import okhttp3.ResponseBody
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
