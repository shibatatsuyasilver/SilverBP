package com.silverbp.android.recognition

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.recognition.chat.GeminiCloudChatRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class GeminiCloudChatRecognizerTest {
    private val messages = listOf(ChatMessage(role = ChatMessage.Role.User, text = "test"))
    private val answer = """{"candidates":[{"content":{"parts":[{"text":"answer"}]}}]}"""

    private fun recognizer(
        calls: AtomicInteger,
        model: String = "gemini-test",
        respond: (Int) -> Pair<Int, ResponseBody>,
    ) = GeminiCloudChatRecognizer("test-key", model, OkHttpClient.Builder().addInterceptor { chain ->
        val (code, body) = respond(calls.incrementAndGet())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(code).message("test").body(body).build()
    }.build())

    @Test
    fun cancellationStopsAnAlreadyBlockingCallWithoutRetry() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            started.complete(Unit)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            check(chain.call().isCanceled())
            throw IOException("cancelled")
        }.build()
        val recognizer = GeminiCloudChatRecognizer("test-key", "gemini-test", client)
        val job = launch { recognizer.chat(messages).toList() }
        withTimeout(3000) {
            started.await()
            job.cancelAndJoin()
        }
        assertEquals(1, calls.get())
    }

    @Test
    fun `unsupported stream falls back exactly once`() = runTest {
        val calls = AtomicInteger()
        val recognizer = recognizer(calls) {
            if (it == 1) 404 to "private error".toResponseBody() else 200 to answer.toResponseBody()
        }
        assertEquals(listOf("answer"), recognizer.chat(messages).toList())
        assertEquals(2, calls.get())
    }

    @Test
    fun `network failure before output may retry once`() = runTest {
        val calls = AtomicInteger()
        val recognizer = recognizer(calls) {
            if (it == 1) throw IOException("offline")
            200 to answer.toResponseBody()
        }
        assertEquals(listOf("answer"), recognizer.chat(messages).toList())
        assertEquals(2, calls.get())
    }

    @Test
    fun `cancellation never invokes fallback for either model path`() = runTest {
        for (model in listOf("gemini-test", "gemma-test")) {
            val calls = AtomicInteger()
            val cancelled = CancellationException("stop")
            val recognizer = recognizer(calls, model) { throw cancelled }
            try {
                recognizer.chat(messages).toList()
                fail("Cancellation was swallowed")
            } catch (error: CancellationException) { assertEquals(cancelled.message, error.message) }
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun `broken stream after a delta reports error without a full answer retry`() = runTest {
        val calls = AtomicInteger()
        val body = object : ResponseBody() {
            val data = object : ForwardingSource(Buffer().writeUtf8("data: $answer\n\n")) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val read = super.read(sink, byteCount)
                    if (read == -1L) throw IOException("disconnected")
                    return read
                }
            }.buffer()
            override fun contentType() = "text/event-stream".toMediaType()
            override fun contentLength() = -1L
            override fun source(): BufferedSource = data
        }
        val recognizer = recognizer(calls) { 200 to body }
        try {
            recognizer.chat(messages).toList()
            fail("Expected broken stream")
        } catch (_: IOException) { }
        assertEquals(1, calls.get())
    }

    @Test
    fun `malformed chunks and empty responses are parsing errors`() = runTest {
        for (body in listOf("data: {broken}\n\n", "data: $answer\n\ndata: {broken}\n\n", "data: {}\n\n")) {
            val calls = AtomicInteger()
            val recognizer = recognizer(calls) { 200 to body.toResponseBody() }
            try {
                recognizer.chat(messages).toList()
                fail("Expected parsing error")
            } catch (_: SerializationException) { }
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun `successful streaming yields deltas and closes response`() = runTest {
        val calls = AtomicInteger()
        var closed = false
        val body = object : ResponseBody() {
            val data = object : ForwardingSource(Buffer().writeUtf8("data: $answer\n\ndata: $answer\n\ndata: [DONE]\n\n")) {
                override fun close() { closed = true; super.close() }
            }.buffer()
            override fun contentType() = "text/event-stream".toMediaType()
            override fun contentLength() = -1L
            override fun source(): BufferedSource = data
        }
        assertEquals(listOf("answer", "answer"), recognizer(calls) { 200 to body }.chat(messages).toList())
        assertEquals(1, calls.get())
        assertTrue(closed)
    }

    @Test
    fun `HTTP errors expose status only and do not retry authorization failures`() = runTest {
        val calls = AtomicInteger()
        val recognizer = recognizer(calls) { 401 to "private health content".toResponseBody() }
        try {
            recognizer.chat(messages).toList()
            fail("Expected HTTP error")
        } catch (error: Exception) {
            assertEquals("Gemini HTTP 401", error.message)
        }
        assertEquals(1, calls.get())
    }

    @Test
    fun `failed fallback is not retried again in buffered Gemma path`() = runTest {
        val calls = AtomicInteger()
        val recognizer = recognizer(calls, "gemma-test") {
            if (it == 1) 404 to "unsupported".toResponseBody() else throw IOException("offline")
        }
        try {
            recognizer.chat(messages).toList()
            fail("Expected network error")
        } catch (_: IOException) { }
        assertEquals(2, calls.get())
    }

    @Test
    fun `malformed non stream fallback reports parsing error`() = runTest {
        val calls = AtomicInteger()
        val recognizer = recognizer(calls) {
            if (it == 1) 404 to "unsupported".toResponseBody() else 200 to "{broken}".toResponseBody()
        }
        try {
            recognizer.chat(messages).toList()
            fail("Expected parsing error")
        } catch (_: SerializationException) { }
        assertEquals(2, calls.get())
    }
}
