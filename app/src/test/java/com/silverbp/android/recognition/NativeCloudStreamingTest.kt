package com.silverbp.android.recognition

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.recognition.RecognitionBackend.Anthropic
import com.silverbp.android.recognition.RecognitionBackend.OpenAI
import com.silverbp.android.recognition.RecognitionBackend.XAI
import com.silverbp.android.recognition.chat.XaiTextClient
import com.silverbp.android.settings.UserSettings
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class NativeCloudStreamingTest {
    private val completions = listOf(OpenAI, XAI)
    private val messages = listOf(ChatMessage(role = ChatMessage.Role.User, text = "test"))
    private val partial = """data: {"choices":[{"delta":{"content":"partial"}}]}""" + "\n\n"
    private val anthropicPartial =
        """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"partial"}}""" + "\n\n"

    /** Split even UTF-8 characters and CRLF. Optionally withhold the tail until the collector sees text. */
    private suspend fun collect(
        provider: RecognitionBackend,
        events: String,
        chunks: MutableList<String> = mutableListOf(),
        afterFirst: ((Call) -> String)? = null,
    ): List<String> {
        val first = CountDownLatch(1)
        var calls = 0
        var closed = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val bytes = Buffer().writeUtf8(events)
            val source = object : ForwardingSource(bytes) {
                var tail = afterFirst
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (bytes.exhausted() && tail != null) {
                        check(first.await(3, TimeUnit.SECONDS))
                        bytes.writeUtf8(tail!!(chain.call()))
                        tail = null
                    }
                    return super.read(sink, minOf(1L, byteCount))
                }

                override fun close() {
                    closed = true
                    super.close()
                }
            }.buffer()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(source.asResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        val client = if (provider == XAI) XaiTextClient(1, http) { "xai-synthetic" } else {
            val settings = UserSettings(
                recognitionBackend = provider, openAiApiKey = "sk-synthetic", anthropicApiKey = "sk-ant-synthetic",
            )
            NativeCloudClient(settings, http).chatRecognizer()
        }
        try {
            client.chat(messages).collect {
                chunks += it
                first.countDown()
            }
            return chunks
        } finally {
            assertEquals(1, calls)
            assertTrue(closed)
        }
    }

    private suspend fun rejected(provider: RecognitionBackend, events: String, afterFirst: String = ""): Throwable {
        val chunks = mutableListOf<String>()
        val tail = if (afterFirst.isEmpty()) null else { _: Call -> afterFirst }
        val error = runCatching { collect(provider, events, chunks, tail) }.exceptionOrNull()
        assertTrue("$provider failed with $error", error is SerializationException)
        assertEquals(if (afterFirst.isEmpty()) emptyList() else listOf("partial"), chunks)
        generateSequence(error) { it.cause }.forEach {
            assertFalse(it.toString().contains("private"))
            assertFalse(it.toString().contains("synthetic"))
        }
        return checkNotNull(error)
    }

    @Test fun chatCompletionsEmitContentInOrderAndStopAtDone() = runBlocking {
        val events = """
            : heartbeat
            data: {"choices":[{"delta":{"role":"assistant","content":""},"finish_reason":null}]}

            data: {"choices":[{"delta":{"reasoning_content":"private","content":null}}]}

            event: message
            data: {"choices":[
            : ignored
            data:{"delta":{"content":"血壓"}}]}

            data: {"choices":[{"delta":{"content":" "}}]}

            data: {"choices":[{"delta":{}},{"delta":{"content":"紀錄"}}]}

            data: [DONE]

            data: {private}
        """.trimIndent().replace("\n", "\r\n")
        for (provider in completions) {
            assertEquals(listOf("血壓", " ", "紀錄"), collect(provider, events))
        }
    }

    @Test fun finalUnterminatedDataLineCanContainTextAndFinishReason() = runBlocking {
        val events = """data: {"choices":[{"delta":{"content":"last"},"finish_reason":"stop"}]}"""
        for (provider in completions) assertEquals(listOf("last"), collect(provider, events))
    }

    @Test fun leadingBomAndUnterminatedEndMarkerPreserveTheFirstDelta() = runBlocking {
        for (provider in completions) {
            assertEquals(listOf("partial"), collect(provider, "\uFEFF" + partial + "data: [DONE]"))
        }
        val stop = """data: {"type":"message_stop"}"""
        assertEquals(listOf("partial"), collect(Anthropic, "\uFEFF" + anthropicPartial + stop))
    }

    @Test fun anthropicOnlyEmitsTextDeltasAndStopsAtMessageStop() = runBlocking {
        val events = """
            event: ping
            data: {"type":"ping"}

            data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"private"}}

            data: {"type":"content_block_delta","delta":{"type":"signature_delta","signature":"private"}}

            data: {"type":"content_block_delta","delta":{"type":"input_json_delta","partial_json":"private"}}

            event: content_block_delta
            data: {"type":"content_block_delta",
            data: "delta":{"type":"text_delta","text":"血壓"}}

            data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"紀錄"}}

            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"stop_sequence"}}

            event: message_stop
            data: {"type":"message_stop"}

            event: error
            data: {"type":"error"}
        """.trimIndent().replace("\n", "\r\n")
        assertEquals(listOf("血壓", "紀錄"), collect(Anthropic, events))
    }

    @Test fun emptyAndMalformedStreamsFailWithoutRetryingOrExposingPayloads() = runBlocking {
        for (provider in completions + Anthropic) {
            val end = if (provider == Anthropic) """{"type":"message_stop"}""" else "[DONE]"
            assertEquals("Empty chat response", rejected(provider, "data: $end\n\n").message)
            rejected(provider, "data: {private}\n\n")
        }
    }

    @Test fun chatCompletionsRejectErrorsRefusalsAndTruncation() = runBlocking {
        val answer = partial + "data: [DONE]\n\n"
        for (provider in completions) {
            rejected(provider, """data: {"error":{"message":"private"}}""" + "\n\n" + answer)
            rejected(provider, """data: {"choices":[{"delta":{"refusal":"private"}}]}""" + "\n\n" + answer)
            for (reason in listOf("length", "content_filter")) {
                val end = """data: {"choices":[{"delta":{},"finish_reason":"$reason"}]}""" + "\n\n"
                rejected(provider, partial, end + "data: [DONE]\n\n")
            }
        }
    }

    @Test fun disconnectedAfterTextPreservesTheDeltaAndDoesNotRetry() = runBlocking {
        for (provider in completions + Anthropic) {
            val events = if (provider == Anthropic) anthropicPartial else partial
            val chunks = mutableListOf<String>()
            val failure = runCatching {
                collect(provider, events, chunks) { throw IOException("private xai-synthetic") }
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(listOf("partial"), chunks)
            generateSequence(failure) { it.cause }.forEach {
                assertFalse(it.toString().contains("private"))
                assertFalse(it.toString().contains("synthetic"))
            }
            chunks.clear()
            val eof = runCatching { collect(provider, events, chunks) { "" } }.exceptionOrNull()
            assertTrue(eof is IOException)
            assertEquals(listOf("partial"), chunks)
        }
    }

    @Test fun cancellationClosesAnActiveStreamDuringABlockingRead() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val job = launch {
            collect(XAI, partial) { call ->
                reading.complete(Unit)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!call.isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                assertTrue(call.isCanceled())
                throw IOException("cancelled")
            }
        }
        withTimeout(3000) {
            reading.await()
            job.cancelAndJoin()
        }
    }

    @Test fun anthropicRejectsEitherErrorSignalAndUnsuccessfulStops() = runBlocking {
        val stop = """data: {"type":"message_stop"}""" + "\n\n"
        rejected(Anthropic, anthropicPartial, "event: error\ndata: {\"message\":\"private\"}\n\n" + stop)
        rejected(Anthropic, anthropicPartial, """data: {"type":"error","message":"private"}""" + "\n\n" + stop)
        for (reason in listOf("max_tokens", "refusal")) {
            val end = """data: {"type":"message_delta","delta":{"stop_reason":"$reason"}}""" + "\n\n"
            rejected(Anthropic, anthropicPartial, end + stop)
        }
    }
}
