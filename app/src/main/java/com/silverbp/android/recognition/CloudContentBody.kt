package com.silverbp.android.recognition

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

/** Only an explicit retry can recheck consent. Prevent OkHttp from replaying a POST on 503. */
internal class CloudContentBody(payload: String) : RequestBody() {
    private val bytes = payload.toByteArray()

    override fun isOneShot() = true
    override fun contentType() = JSON_MEDIA_TYPE
    override fun contentLength() = bytes.size.toLong()
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
