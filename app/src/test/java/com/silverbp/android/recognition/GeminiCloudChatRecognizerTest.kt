package com.silverbp.android.recognition

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.recognition.chat.GeminiCloudChatRecognizer
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class GeminiCloudChatRecognizerTest {
    private val confirmed = UserSettings(
        recognitionBackend = RecognitionBackend.Cloud,
        geminiApiKey = "test-key",
        geminiPaidConfirmed = true,
    )
    private val messages = listOf(ChatMessage(role = ChatMessage.Role.User, text = "test"))
    private val answer = """{"candidates":[{"content":{"parts":[{"text":"answer"}]}}]}"""

    @Test fun chatKeepsCurrentAndCustomIdsAndFallsBackForBlankOrGemmaPhotoIds() {
        assertEquals("gemini-helium", ChatRecognizerFactory.geminiChatModel(""))
        assertEquals("gemini-helium", ChatRecognizerFactory.geminiChatModel("gemma-4-31b-it"))
        for (id in GeminiCloudRecognizer.SUPPORTED_MODELS + listOf("gemini-2.5-flash", "custom-model")) {
            assertEquals(id, ChatRecognizerFactory.geminiChatModel(id))
        }
    }

    @Test fun retiredFlashModelsResolveToHeliumAndUseItsSavedEffort() {
        val retired = setOf("gemini-3.8-flash", "gemini-3.5-flash-lite")
        assertEquals(retired, GeminiCloudRecognizer.RETIRED_MODELS)
        for (id in retired) {
            assertEquals("gemini-helium", ChatRecognizerFactory.geminiChatModel(id))
            val settings = confirmed.copy(
                geminiModel = id,
                chatEfforts = mapOf(id to ReasoningEffort.Low, "gemini-helium" to ReasoningEffort.ExtraHigh),
            )
            val assistant = ChatRecognizerFactory.forAssistant(settings) as GeminiCloudChatRecognizer
            assertEquals("XHIGH", assistant.generationConfig.thinkingConfig?.thinkingLevel)
            val coach = ChatRecognizerFactory.forSettings(settings) as GeminiCloudChatRecognizer
            assertEquals("MINIMAL", coach.generationConfig.thinkingConfig?.thinkingLevel)
        }
    }

    @Test fun currentGeminiModelsUseLevelsForChatAndJsonPhotosWithoutSamplingOverrides() {
        val levels = mapOf(
            "gemini-helium" to "MINIMAL",
            "gemini-4-carbon" to "LOW",
            "gemini-4-neon" to "LOW",
        )
        assertEquals(levels.keys.toList(), GeminiCloudRecognizer.SUPPORTED_MODELS)
        for ((id, level) in levels) {
            assertTrue(GeminiCloudChatRecognizer.supportsThinkingConfig(id))
            for (limit in listOf(null, 256, 800)) {
                val config = JSONObject(Json.encodeToString(geminiGenerationConfig(id, limit)))
                assertEquals(limit != null, config.has("response_mime_type"))
                if (limit != null) assertEquals("application/json", config.getString("response_mime_type"))
                assertFalse(config.has("topP") || config.has("temperature"))
                val thinking = config.getJSONObject("thinkingConfig")
                assertEquals(level, thinking.getString("thinkingLevel"))
                assertFalse(thinking.has("thinkingBudget"))
            }
        }
    }

    @Test fun olderModelsUseCompatibleBudgetsAndCustomIdsGetNoThinkingOverride() {
        assertEquals(0, geminiGenerationConfig("gemini-2.5-flash").thinkingConfig?.thinkingBudget)
        assertEquals(128, geminiGenerationConfig("gemini-2.5-pro").thinkingConfig?.thinkingBudget)
        for (id in listOf("gemini-2.5-flash-lite", "gemma-4-31b-it", "custom-model")) {
            assertFalse(GeminiCloudChatRecognizer.supportsThinkingConfig(id))
            assertNull(geminiGenerationConfig(id, 256).thinkingConfig)
        }
    }

    @Test fun assistantLevelsRespectEachGeminiModelAndKeepPhotoRequestsUnchanged() {
        val limits = mapOf("LOW" to 4096, "MEDIUM" to 8192, "HIGH" to 16384, "XHIGH" to 32768)
        for (id in GeminiCloudRecognizer.SUPPORTED_MODELS) {
            val xhigh = id == "gemini-4-neon" || id == "gemini-helium"
            assertTrue(supportsReasoning(RecognitionBackend.Cloud, id))
            assertEquals(xhigh, supportsExtraHigh(RecognitionBackend.Cloud, id))
            val levels = listOf("LOW", "MEDIUM", "HIGH", if (xhigh) "XHIGH" else "HIGH")
            for ((effort, level) in ReasoningEffort.entries.zip(levels)) {
                val config = geminiGenerationConfig(id, chatEffort = effort)
                assertEquals(level, config.thinkingConfig?.thinkingLevel)
                assertNull(config.thinkingConfig?.thinkingBudget)
                assertEquals(limits.getValue(level), config.maxOutputTokens)
                assertEquals(
                    Json.encodeToString(geminiGenerationConfig(id, 256)),
                    Json.encodeToString(geminiGenerationConfig(id, 256, effort)),
                )
            }
        }
        for (id in listOf("custom", "gemini-4-custom", "gemini-3.2-custom")) {
            assertFalse(supportsReasoning(RecognitionBackend.Cloud, id))
            assertNull(geminiGenerationConfig(id, chatEffort = ReasoningEffort.ExtraHigh).thinkingConfig)
        }
    }

    @Test fun factoryAppliesOnlyTheSelectedModelsEffortAndOnlyInAssistant() {
        val settings = confirmed.copy(
            geminiModel = "gemini-4-neon",
            chatEfforts = mapOf("gemini-4-neon" to ReasoningEffort.ExtraHigh, "gemini-4-carbon" to ReasoningEffort.Medium),
        )
        fun assistantLevel(selection: UserSettings) =
            (ChatRecognizerFactory.forAssistant(selection) as GeminiCloudChatRecognizer)
                .generationConfig.thinkingConfig?.thinkingLevel

        assertEquals("XHIGH", assistantLevel(settings))
        assertEquals("MEDIUM", assistantLevel(settings.copy(geminiModel = "gemini-4-carbon")))
        val coach = ChatRecognizerFactory.forSettings(settings, RecognitionBackend.Cloud) as GeminiCloudChatRecognizer
        assertEquals("LOW", coach.generationConfig.thinkingConfig?.thinkingLevel)
        assertFalse(ChatRecognizerFactory.forAssistant(settings.copy(geminiPaidConfirmed = false)).isReady())
    }

    @Test fun selectedThinkingLevelSurvivesStreamingFallback() = runTest {
        val sent = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            sent += Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (sent.size == 1) 405 else 200).message("test").body(answer.toResponseBody()).build()
        }.build()
        val recognizer = GeminiCloudChatRecognizer(
            "test-key", "gemini-4-neon", client, paidConfirmed = true, effort = ReasoningEffort.ExtraHigh,
        ) { confirmed }
        assertEquals(listOf("answer"), recognizer.chat(messages).toList())
        assertEquals(2, sent.size)
        assertEquals(sent[0], sent[1])
        val config = JSONObject(sent[0]).getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals("XHIGH", config.getString("thinkingLevel"))
        assertFalse(config.has("thinkingBudget"))
    }

    @Test fun streamingAndFallbackNeverReturnThoughtParts() = runTest {
        val mixed = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"text":"answer"}]}}]}"""
        for (stream in listOf(true, false)) {
            val recognizer = recognizer(AtomicInteger(), "gemini-helium") { call ->
                when {
                    stream -> 200 to "data: $mixed\n\n".toResponseBody()
                    call == 1 -> 405 to "".toResponseBody()
                    else -> 200 to mixed.toResponseBody()
                }
            }
            assertEquals(listOf("answer"), recognizer.chat(messages).toList())
        }
    }

    private fun recognizer(
        calls: AtomicInteger,
        model: String = "gemini-test",
        currentSettings: suspend () -> UserSettings = { confirmed },
        respond: (Int) -> Pair<Int, ResponseBody>,
    ) = GeminiCloudChatRecognizer("test-key", model, OkHttpClient.Builder().addInterceptor { chain ->
        val (code, body) = respond(calls.incrementAndGet())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(code).message("test").body(body).build()
    }.build(), paidConfirmed = true, currentSettings = currentSettings)

    @Test
    fun uncheckedSavedKeyCannotSendEvenIfCallerIgnoresReadiness() = runTest {
        val recognizer = ChatRecognizerFactory.forSettings(confirmed.copy(geminiPaidConfirmed = false))
        assertFalse(recognizer.isReady())
        val error = runCatching { recognizer.chat(messages).toList() }.exceptionOrNull()
        assertTrue(error is GeminiPaidTierRequired)
    }

    @Test
    fun revocationBeforeStreamingOrFallbackPreventsTheNextSend() = runTest {
        for (revokeAfter in 0..1) {
            val calls = AtomicInteger()
            val recognizer = recognizer(calls, currentSettings = {
                confirmed.copy(geminiPaidConfirmed = calls.get() < revokeAfter)
            }) { 405 to "".toResponseBody() }
            val error = runCatching { recognizer.chat(messages).toList() }.exceptionOrNull()
            assertTrue(error is GeminiPaidTierRequired)
            assertEquals(revokeAfter, calls.get())
        }
    }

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
        val recognizer = GeminiCloudChatRecognizer("test-key", "gemini-test", client, paidConfirmed = true) { confirmed }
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
            assertEquals("Cloud HTTP 401", error.message)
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
