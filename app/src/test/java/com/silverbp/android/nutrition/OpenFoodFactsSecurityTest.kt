package com.silverbp.android.nutrition

import com.silverbp.android.core.network.MAX_CLOUD_RESPONSE_BYTES
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class OpenFoodFactsSecurityTest {
    @Test fun barcodeCannotInjectAPathQueryOrFragment() = runBlocking {
        val http = client { fail("Invalid barcode must not issue HTTP"); error("unreachable") }
        for (barcode in listOf("../other", "12345678?fields=all", "12345678#fragment", "1234/678", "１２３４５６７８", "1".repeat(15))) {
            assertEquals(BarcodeLookupResult.Error, OpenFoodFactsClient.lookup(barcode, http))
        }
    }

    @Test fun validGtinRemainsAProductPathSegment() = runBlocking {
        val http = client { request ->
            assertEquals("/api/v2/product/12345678901234.json", request.url.encodedPath)
            assertEquals(setOf("fields"), request.url.queryParameterNames)
            response(request, """{"status":1,"product":{"product_name":"sample"}}""".toResponseBody())
        }
        val result = OpenFoodFactsClient.lookup("12345678901234", http)
        assertTrue(result is BarcodeLookupResult.Found)
        assertEquals("sample", (result as BarcodeLookupResult.Found).draft.productName)
    }

    @Test fun oversizedUnknownLengthResponseReturnsErrorAndClosesWithoutReadingToEof() = runBlocking {
        var closed = false
        var bytesRead = 0L
        val body = streamingBody(onClose = { closed = true }) { sink, count ->
            sink.write(ByteArray(count.toInt()) { ' '.code.toByte() })
            bytesRead += count
            count
        }
        val http = client { request -> response(request, body) }
        assertEquals(BarcodeLookupResult.Error, OpenFoodFactsClient.lookup("12345678", http))
        assertTrue(closed)
        assertTrue(bytesRead > MAX_CLOUD_RESPONSE_BYTES)
        assertTrue(bytesRead <= MAX_CLOUD_RESPONSE_BYTES + 8192)
    }

    @Test fun oversizedDeclaredResponseAndReadFailuresReturnError() = runBlocking {
        val oversized = " ".repeat(MAX_CLOUD_RESPONSE_BYTES.toInt() + 1).toResponseBody()
        assertEquals(BarcodeLookupResult.Error, OpenFoodFactsClient.lookup("12345678", client { response(it, oversized) }))
        var closed = false
        val failing = streamingBody(onClose = { closed = true }) { _, _ -> throw IOException("read failed") }
        assertEquals(BarcodeLookupResult.Error, OpenFoodFactsClient.lookup("12345678", client { response(it, failing) }))
        assertTrue(closed)
    }

    @Test fun notFoundAndHttpErrorsNeverReadTheirResponseBodies() = runBlocking {
        for (code in listOf(404, 500)) {
            var closed = false
            val body = streamingBody(onClose = { closed = true }) { _, _ ->
                fail("Error response body must not be consumed")
                error("unreachable")
            }
            val result = OpenFoodFactsClient.lookup("12345678", client { response(it, body, code) })
            assertEquals(if (code == 404) BarcodeLookupResult.NotFound else BarcodeLookupResult.Error, result)
            assertTrue(closed)
        }
    }

    private fun client(handler: (Request) -> Response) = OkHttpClient.Builder()
        .addInterceptor { chain -> handler(chain.request()) }
        .build()

    private fun response(request: Request, body: ResponseBody, code: Int = 200) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
        .body(body)
        .build()

    private fun streamingBody(onClose: () -> Unit, readBlock: (Buffer, Long) -> Long): ResponseBody {
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long) = readBlock(sink, byteCount)
            override fun timeout() = Timeout.NONE
            override fun close() = onClose()
        }.buffer()
        return object : ResponseBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength() = -1L
            override fun source() = source
        }
    }
}
