package com.silverbp.android.backup

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Bound allocations while reading, including streams with no trustworthy length. */
internal fun InputStream.readBounded(maxBytes: Int): ByteArray {
    require(maxBytes >= 0)
    val output = ByteArrayOutputStream(minOf(maxBytes, 8192))
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        // At the boundary read one byte to distinguish EOF from oversized input.
        val count = read(buffer, 0, minOf(buffer.size.toLong(), maxBytes.toLong() - total + 1).toInt())
        if (count < 0) break
        if (count == 0) {
            val byte = read()
            if (byte < 0) break
            if (total == maxBytes) throw IOException("Backup exceeds the size limit")
            output.write(byte)
            total++
            continue
        }
        if (count > maxBytes - total) throw IOException("Backup exceeds the size limit")
        output.write(buffer, 0, count)
        total += count
    }
    return output.toByteArray()
}
