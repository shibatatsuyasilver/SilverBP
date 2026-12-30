package com.silverbp.android.recognition

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.ChatMessage.Role
import com.silverbp.android.core.network.MAX_CLOUD_RESPONSE_BYTES
import com.silverbp.android.recognition.RecognitionBackend.Anthropic
import com.silverbp.android.recognition.RecognitionBackend.OpenAI
import com.silverbp.android.recognition.RecognitionBackend.XAI
import com.silverbp.android.recognition.chat.ChatHttpException
import com.silverbp.android.recognition.chat.XaiTextClient
import com.silverbp.android.settings.UserSettings
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** All calls terminate in an application interceptor, before any DNS lookup or connection. */
class NativeCloudClientTest {
    private val providers = listOf(OpenAI, Anthropic)
    private val settings = UserSettings(
        recognitionBackend = OpenAI,
        openAiApiKey = "sk-proj-synthetic",
        anthropicApiKey = "sk-ant-synthetic",
        geminiApiKey = "AIza-synthetic",
        systemPrompt = "private BP instructions",
    )
    private val jpeg = byteArrayOf(1, 2, 3)
    private val user = ChatMessage(role = Role.User, text = "private request")
    private val history = listOf(
        ChatMessage(role = Role.System, text = "persona"),
        ChatMessage(role = Role.System, text = "reviewed summary"),
        ChatMessage(role = Role.Assistant, text = "omitted turns"),
        ChatMessage(role = Role.User, text = "earlier question", imagePath = "old-image"),
        ChatMessage(role = Role.Assistant, text = "earlier answer"),
        user.copy(imagePath = "latest-image"),
    )

    private class Fixture(val beforeRequest: Fixture.(Int) -> Unit = {}) {
        val sent = mutableListOf<Request>()
        var status = 200
        var body = ""
        var failure: IOException? = null

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request()
            beforeRequest(sent.size)
            failure?.let { throw it }
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("private error")
                .header("Location", "https://other.invalid/")
                .body(body.toResponseBody()).build()
        }.build()
    }

    private fun Request.payload() = JSONObject(Buffer().also { body!!.writeTo(it) }.readUtf8())

    private fun assertStreamingBody(original: JSONObject, streaming: JSONObject) {
        assertFalse(original.has("stream"))
        assertEquals(
            Json.parseToJsonElement(original.put("stream", true).toString()),
            Json.parseToJsonElement(streaming.toString()),
        )
    }

    @Test fun presetsUseProviderSpecificEffortOptionsWithoutChangingLegacyRequests() {
        fun payload(provider: RecognitionBackend, id: String) =
            JSONObject(nativeRequestBody(provider, id, "", listOf(user), null))

        assertEquals(
            listOf("gpt-6.2-sol", "gpt-6.3-astra", "gpt-6.1-terra", "gpt-6-luna"),
            NativeCloudClient.OPENAI_MODELS,
        )
        for (id in NativeCloudClient.OPENAI_MODELS) {
            val body = payload(OpenAI, id)
            assertEquals("low", body.getString("reasoning_effort"))
            assertTrue(body.has("max_completion_tokens"))
            assertFalse(body.getBoolean("store"))
            assertFalse(body.has("max_tokens") || body.has("output_config"))
        }
        assertFalse(payload(OpenAI, "gpt-5.4-mini").has("reasoning_effort"))

        assertEquals(
            listOf("claude-sonnet-5-6", "claude-opus-5-6", "claude-haiku-5-5"),
            NativeCloudClient.ANTHROPIC_MODELS,
        )
        for (id in NativeCloudClient.ANTHROPIC_MODELS) {
            val body = payload(Anthropic, id)
            assertEquals("low", body.getJSONObject("output_config").getString("effort"))
            assertTrue(body.has("max_tokens"))
            assertFalse(body.has("thinking") || body.has("temperature") || body.has("reasoning_effort"))
        }
        assertFalse(payload(Anthropic, "claude-haiku-4-5").has("output_config"))
    }

    private fun answer(provider: RecognitionBackend, text: String) = if (provider == OpenAI || provider == XAI) {
        """{"choices":[{"message":{"content":${JSONObject.quote(text)},"refusal":null},"finish_reason":"stop"}]}"""
    } else {
        """{"stop_reason":"end_turn","content":[{"type":"text","text":${JSONObject.quote(text)}}]}"""
    }

    private fun stream(provider: RecognitionBackend, vararg parts: String) = buildString {
        fun event(data: String) { append("data: $data\n\n") }
        if (provider == Anthropic) {
            event("""{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"hidden"}}""")
            for (text in parts) {
                event("""{"type":"content_block_delta","delta":{"type":"text_delta","text":${JSONObject.quote(text)}}}""")
            }
            event("""{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""")
            event("""{"type":"message_stop"}""")
        } else {
            for (text in parts) event("""{"choices":[{"delta":{"content":${JSONObject.quote(text)}}}]}""")
            event("""{"choices":[{"delta":{},"finish_reason":"stop"}]}""")
            event("[DONE]")
        }
    }

    @Test fun assistantEffortIsEncodedForEveryNativePresetAndNeverAppliedToOcr() = runBlocking {
        val chat = NativeChatTurns(history)
        for (provider in providers) {
            val ids = if (provider == OpenAI) NativeCloudClient.OPENAI_MODELS else NativeCloudClient.ANTHROPIC_MODELS
            val fixture = Fixture()
            fun JSONObject.effort() = if (provider == OpenAI) getString("reasoning_effort")
                else getJSONObject("output_config").getString("effort")
            for (id in ids) {
                assertTrue(supportsReasoning(provider, id))
                assertTrue(supportsExtraHigh(provider, id))
                val config = if (provider == OpenAI) settings.copy(openAiModel = id)
                    else settings.copy(recognitionBackend = provider, anthropicModel = id)
                val client = NativeCloudClient(config, fixture.http) { jpeg }
                fixture.body = stream(provider, "o", "k")
                var previousLimit = 0
                for ((effort, expected) in ReasoningEffort.entries.zip(listOf("low", "medium", "high", "xhigh"))) {
                    assertEquals(listOf("o", "k"), client.chatRecognizer(effort).chat(history).toList())
                    val body = fixture.sent.last().payload()
                    val original = JSONObject(nativeRequestBody(provider, id, chat.system, chat.turns, jpeg, effort))
                    assertStreamingBody(original, body)
                    assertEquals(expected, body.effort())
                    val limit = body.getInt(if (provider == OpenAI) "max_completion_tokens" else "max_tokens")
                    assertTrue(limit > previousLimit)
                    previousLimit = limit
                    assertFalse(body.has("thinking") || body.has("reasoning"))
                }
                fixture.body = answer(provider, "ok")
                client.analyzeJpeg(jpeg, "photo")
                assertEquals("low", fixture.sent.last().payload().effort())
                assertFalse(fixture.sent.last().payload().has("stream"))
            }
            assertEquals(ids.size * (ReasoningEffort.entries.size + 1), fixture.sent.size)
        }
    }

    @Test fun unknownModelsAndTextOnlyGrokNeverReceiveAssistantOptions() {
        for ((provider, id) in listOf(OpenAI to "custom", Anthropic to "custom", XAI to XaiConfig.TEXT_MODEL)) {
            assertFalse(supportsReasoning(provider, id))
            val original = nativeRequestBody(provider, id, "", listOf(user), null)
            assertEquals(original, nativeRequestBody(provider, id, "", listOf(user), null, ReasoningEffort.ExtraHigh))
        }
        for (variant in ModelCatalog.variants) assertFalse(supportsReasoning(RecognitionBackend.Local, variant.id))
        assertFalse(supportsReasoning(RecognitionBackend.AICore, "nano"))
    }

    @Test
    fun xaiUsesOnlyItsOwnKeyAndTextModelForReviewedMessages() = runBlocking {
        val fixture = Fixture().apply { body = stream(XAI, "o", "k") }
        var lookups = 0
        val client = XaiTextClient(9, fixture.http) { version ->
            assertEquals(9L, version)
            lookups++
            "xai-synthetic"
        }
        assertTrue(client.isReady())
        assertFalse(client.supportsImages())
        val response = client.chat(history.map { it.copy(imagePath = null) })
        assertEquals(0, lookups)
        assertEquals(listOf("o", "k"), response.toList())
        assertEquals(1, lookups)
        val sent = fixture.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("https://api.x.ai/v1/chat/completions", sent.url.toString())
        assertTrue(sent.body!!.isOneShot())
        assertEquals("application/json; charset=utf-8", sent.body!!.contentType().toString())
        assertEquals("Bearer xai-synthetic", sent.header("Authorization"))
        assertNull(sent.header("x-api-key"))
        assertNull(sent.header("x-goog-api-key"))
        assertNull(sent.header("anthropic-version"))
        val body = sent.payload()
        assertEquals("grok-4.7", body.getString("model"))
        assertEquals(4096, body.getInt("max_completion_tokens"))
        assertTrue(body.getBoolean("stream"))
        assertEquals(setOf("model", "max_completion_tokens", "messages", "stream"), body.keys().asSequence().toSet())
        val turns = body.getJSONArray("messages")
        assertEquals(4, turns.length())
        assertEquals("system", turns.getJSONObject(0).getString("role"))
        assertEquals("persona\n\nreviewed summary", turns.getJSONObject(0).getString("content"))
        assertEquals("assistant", turns.getJSONObject(2).getString("role"))
        assertEquals(user.text, turns.getJSONObject(3).getString("content"))
        assertFalse(body.toString().contains("synthetic"))
    }

    @Test
    fun xaiDoesNotFollowRedirectsOrRepeatFailedRequests() = runBlocking {
        for (status in listOf(307, 503)) {
            val fixture = Fixture().apply { this.status = status }
            val client = XaiTextClient(1, fixture.http) { "xai-synthetic" }
            val error = runCatching { client.chat(listOf(user)).single() }.exceptionOrNull()
            assertEquals(status, (error as ChatHttpException).statusCode)
            assertFalse(error.toString().contains("private"))
            assertFalse(error.toString().contains("xai-synthetic"))
            assertTrue(fixture.sent.single().body!!.isOneShot())
        }
    }

    @Test
    fun xaiRejectsImagesAndMissingReplacedOrWrongKeysBeforeHttp() = runBlocking {
        val fixture = Fixture()
        val configured = XaiTextClient(1, fixture.http) { error("Unexpected key read") }
        val imageFailure = runCatching { configured.chat(history).single() }.exceptionOrNull()
        assertTrue(imageFailure is IllegalArgumentException)
        assertThrows(IllegalArgumentException::class.java) {
            nativeRequestBody(XAI, XaiConfig.TEXT_MODEL, "private", listOf(user), jpeg)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeCloudClient(settings.copy(recognitionBackend = XAI), fixture.http)
        }
        for (key in listOf("", settings.openAiApiKey, settings.anthropicApiKey, settings.geminiApiKey)) {
            val client = XaiTextClient(8, fixture.http) { key }
            val failure = runCatching { client.chat(listOf(user)).single() }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertFalse(failure.toString().contains("synthetic"))
        }
        assertTrue(fixture.sent.isEmpty())
    }

    @Test
    fun openAiUsesOnlyBearerAndEncodesLatestUserPhotoAsDataUrl() = runBlocking {
        val fixture = Fixture().apply { body = stream(OpenAI, "ans", "wer") }
        val model = NativeCloudClient(settings.copy(openAiModel = "selected-openai"), fixture.http) {
            assertEquals("latest-image", it)
            jpeg
        }.chatRecognizer()
        assertEquals(listOf("ans", "wer"), model.chat(history).toList())
        val sent = fixture.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("https://api.openai.com/v1/chat/completions", sent.url.toString())
        assertTrue(sent.body!!.isOneShot())
        assertEquals("Bearer sk-proj-synthetic", sent.header("Authorization"))
        assertNull(sent.header("x-api-key"))
        assertNull(sent.header("x-goog-api-key"))
        assertNull(sent.header("anthropic-version"))
        assertEquals("application/json; charset=utf-8", sent.body!!.contentType().toString())
        val body = sent.payload()
        assertTrue(body.getBoolean("stream"))
        assertEquals("selected-openai", body.getString("model"))
        assertFalse(body.has("reasoning_effort"))
        assertFalse(body.getBoolean("store"))
        assertTrue(body.getInt("max_completion_tokens") > 0)
        assertFalse(body.has("max_tokens"))
        assertFalse(body.has("system"))
        val turns = body.getJSONArray("messages")
        assertEquals(4, turns.length())
        assertEquals("system", turns.getJSONObject(0).getString("role"))
        assertEquals("persona\n\nreviewed summary", turns.getJSONObject(0).getString("content"))
        assertEquals("earlier question", turns.getJSONObject(1).getString("content"))
        assertEquals("assistant", turns.getJSONObject(2).getString("role"))
        val blocks = turns.getJSONObject(3).getJSONArray("content")
        assertEquals("image_url", blocks.getJSONObject(0).getString("type"))
        assertEquals("data:image/jpeg;base64,AQID", blocks.getJSONObject(0).getJSONObject("image_url").getString("url"))
        assertEquals(user.text, blocks.getJSONObject(1).getString("text"))
        assertFalse(body.toString().contains("synthetic"))
    }

    @Test
    fun anthropicUsesTopLevelSystemAndBase64AndOnlyReturnsTextBlocks() = runBlocking {
        val fixture = Fixture().apply { body = stream(Anthropic, "hel", "lo") }
        val config = settings.copy(recognitionBackend = Anthropic, anthropicModel = "selected-claude")
        val model = NativeCloudClient(config, fixture.http) {
            assertEquals("latest-image", it)
            jpeg
        }.chatRecognizer()
        assertEquals(listOf("hel", "lo"), model.chat(history).toList())
        val sent = fixture.sent.single()
        assertEquals("POST", sent.method)
        assertEquals("https://api.anthropic.com/v1/messages", sent.url.toString())
        assertTrue(sent.body!!.isOneShot())
        assertNull(sent.header("Authorization"))
        assertNull(sent.header("x-goog-api-key"))
        assertEquals("sk-ant-synthetic", sent.header("x-api-key"))
        assertEquals("2023-06-01", sent.header("anthropic-version"))
        val body = sent.payload()
        assertTrue(body.getBoolean("stream"))
        assertEquals("selected-claude", body.getString("model"))
        assertFalse(body.has("output_config"))
        assertTrue(body.getInt("max_tokens") > 0)
        assertFalse(body.has("max_completion_tokens"))
        assertEquals("persona\n\nreviewed summary", body.getString("system"))
        val turns = body.getJSONArray("messages")
        assertEquals(3, turns.length())
        assertEquals("user", turns.getJSONObject(0).getString("role"))
        assertEquals("earlier question", turns.getJSONObject(0).getString("content"))
        assertEquals("assistant", turns.getJSONObject(1).getString("role"))
        assertEquals("earlier answer", turns.getJSONObject(1).getString("content"))
        val blocks = turns.getJSONObject(2).getJSONArray("content")
        assertEquals("image", blocks.getJSONObject(0).getString("type"))
        val source = blocks.getJSONObject(0).getJSONObject("source")
        assertEquals("image/jpeg", source.getString("media_type"))
        assertEquals("base64", source.getString("type"))
        assertEquals("AQID", source.getString("data"))
        assertEquals(user.text, blocks.getJSONObject(1).getString("text"))
        assertFalse(body.toString().contains("synthetic"))
    }

    @Test
    fun textOnlyTurnsUseProviderDefaultsWithoutAttachingOtherSettings() = runBlocking {
        for (provider in providers) {
            val fixture = Fixture().apply { body = stream(provider, "o", "k") }
            val config = settings.copy(recognitionBackend = provider, openAiModel = "", anthropicModel = "")
            val model = NativeCloudClient(config, fixture.http).chatRecognizer()
            assertTrue(model.isReady())
            assertTrue(model.supportsImages())
            assertEquals(listOf("o", "k"), model.chat(listOf(user)).toList())
            val body = fixture.sent.single().payload()
            assertTrue(body.getBoolean("stream"))
            assertEquals(if (provider == OpenAI) "gpt-6.2-sol" else "claude-sonnet-5-6", body.getString("model"))
            assertFalse(body.has("system"))
            assertFalse(body.toString().contains(settings.systemPrompt))
            val turns = body.getJSONArray("messages")
            assertEquals(1, turns.length())
            assertEquals(user.text, turns.getJSONObject(0).getString("content"))
        }
    }

    @Test
    fun imageOnlyRequestsRoundTripExistingPromptsAndValidators() = runBlocking {
        for (provider in providers) {
            val fixture = Fixture()
            val client = NativeCloudClient(settings.copy(recognitionBackend = provider), fixture.http)
            suspend fun image(prompt: String, result: String): String {
                fixture.body = answer(provider, result)
                val text = client.analyzeJpeg(jpeg, prompt)
                val body = fixture.sent.last().payload()
                assertFalse(body.has("stream"))
                val turns = body.getJSONArray("messages")
                val system = if (provider == OpenAI) turns.getJSONObject(0).getString("content") else body.getString("system")
                assertEquals(prompt, system)
                assertEquals(1, turns.getJSONObject(turns.length() - 1).getJSONArray("content").length())
                return text
            }
            val bp = BpPrompt.systemAndExtract(settings.systemPrompt)
            assertEquals(125, BpResponseParser.parse(image(bp, """{"systolic":125,"diastolic":80}""")).systolic)
            val invalid = image(bp, """{"systolic":80,"diastolic":125}""")
            assertThrows(BpExtractionError.InvalidReading::class.java) { BpResponseParser.parse(invalid) }
            val glucose = image(GlucosePrompt.systemAndExtract(), """{"value":6.4}""")
            assertTrue(GlucoseResponseParser.parse(glucose).unitInferred)
            val weight = image(WeightPrompt.systemAndAnalyze(), """{"value":69.4,"unit":"kg"}""")
            assertEquals(69.4, WeightResponseParser.parse(weight).value!!, 0.01)
            val machine = image(MachineDisplayPrompt.systemAndAnalyze(), """{"time_text":"05:20"}""")
            assertEquals("05:20", MachineResponseParser.parse(machine).timeText)
            val meal = image(NutritionPrompt.systemAndAnalyze(), """{"items":[{"name":"麵"}]}""")
            assertEquals("麵", NutritionResponseParser.parse(meal).items.single().name)
        }
    }

    @Test
    fun missingWrongOrMalformedCredentialsNeverReachHttp() = runBlocking {
        val fixture = Fixture()
        for (invalid in listOf(
            settings.copy(openAiApiKey = ""),
            settings.copy(openAiApiKey = settings.anthropicApiKey),
            settings.copy(openAiApiKey = settings.geminiApiKey),
            settings.copy(openAiApiKey = "private\ninvalid"),
            settings.copy(openAiModel = "https://other.invalid"),
            settings.copy(recognitionBackend = Anthropic, anthropicApiKey = ""),
            settings.copy(recognitionBackend = Anthropic, anthropicApiKey = settings.openAiApiKey),
            settings.copy(recognitionBackend = Anthropic, anthropicApiKey = settings.geminiApiKey),
            settings.copy(recognitionBackend = Anthropic, anthropicModel = settings.anthropicApiKey),
        )) {
            val client = NativeCloudClient(invalid, fixture.http)
            assertFalse(client.chatRecognizer().isReady())
            assertFalse(client.bpRecognizer().isReady())
            assertFalse(client.glucoseRecognizer().isReady())
            assertFalse(client.machineRecognizer().isReady())
            assertFalse(client.weightRecognizer().isReady())
            assertFalse(client.nutritionRecognizer().isReady())
            val failure = runCatching { client.chatRecognizer().chat(listOf(user)).single() }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertFalse(failure.toString().contains("private"))
            assertFalse(failure.toString().contains("synthetic"))
            assertFalse(client.toString().contains("synthetic"))
            assertFalse(client.toString().contains("private"))
        }
        assertTrue(fixture.sent.isEmpty())
        assertFalse(NativeCloudClient.isValidApiKey(settings.openAiApiKey, RecognitionBackend.Cloud))
        assertFalse(NativeCloudClient.isValidApiKey(settings.anthropicApiKey, RecognitionBackend.Cloud))
    }

    @Test
    fun undecodableAttachmentStopsBeforeSendingTextOrPath() = runBlocking {
        for (provider in providers) {
            val fixture = Fixture()
            val client = NativeCloudClient(settings.copy(recognitionBackend = provider), fixture.http) {
                throw IOException("private image path")
            }
            val failure = runCatching { client.chatRecognizer().chat(history).single() }.exceptionOrNull()
            assertTrue(failure is SerializationException)
            assertFalse(failure.toString().contains("private"))
            assertTrue(fixture.sent.isEmpty())
        }
    }

    @Test
    fun malformedTruncatedRefusedOrEmptyRepliesAreNeverEmitted() {
        val openAi = listOf(
            """{"choices":[{"finish_reason":"length","message":{"content":"private"}}]}""",
            """{"choices":[{"finish_reason":"stop","message":{"refusal":"private","content":"other"}}]}""",
            """{"choices":[{"finish_reason":"stop","message":{"content":12}}]}""",
            """{"choices":[]}""",
        )
        val claude = listOf(
            """{"stop_reason":"max_tokens","content":[{"type":"text","text":"private"}]}""",
            """{"stop_reason":"refusal","content":[{"type":"text","text":"private"}]}""",
            """{"stop_reason":"end_turn","content":[{"type":"thinking","thinking":"private"}]}""",
            """{"stop_reason":"end_turn","content":[{"type":"text"}]}""",
        )
        for (provider in providers + XAI) {
            val examples = if (provider == Anthropic) claude else openAi
            for (body in examples + listOf("{private", "{}", answer(provider, "  "))) {
                val error = assertThrows(SerializationException::class.java) {
                    nativeResponseText(provider, body)
                }
                assertFalse(error.toString().contains("private"))
                assertNull(error.cause)
            }
        }
    }

    @Test
    fun redirectsAndHttpErrorsExposeOnlyStatusWithoutFallback() = runBlocking {
        for (provider in providers) {
            val fixture = Fixture().apply { body = "private details" }
            val client = NativeCloudClient(settings.copy(recognitionBackend = provider), fixture.http)
            for (code in listOf(307, 401, 403, 429, 503)) {
                fixture.status = code
                val failure = runCatching { client.chatRecognizer().chat(listOf(user)).single() }.exceptionOrNull()
                assertEquals(code, (failure as ChatHttpException).statusCode)
                assertFalse(failure.toString().contains("private"))
                val imageFailure = runCatching { client.analyzeJpeg(jpeg, "private") }.exceptionOrNull()
                assertEquals(BpExtractionError.ApiError(code), imageFailure)
            }
            assertEquals(10, fixture.sent.size)
        }
    }

    @Test
    fun onlyUnsupportedStreamingOrEarlyIoRetriesOnceWithTheSameReviewedTurn() = runBlocking {
        for (provider in providers + XAI) {
            for (code in listOf(400, 404, 405, 501, null)) {
                val fixture = Fixture { attempt ->
                    status = if (attempt == 1) code ?: throw IOException("private") else 200
                    body = answer(provider, "complete answer")
                }
                val model = if (provider == XAI) XaiTextClient(9, fixture.http) { "xai-synthetic" } else {
                    NativeCloudClient(settings.copy(recognitionBackend = provider), fixture.http) { jpeg }
                        .chatRecognizer(ReasoningEffort.High)
                }
                val messages = if (provider == XAI) history.map { it.copy(imagePath = null) } else history
                assertEquals(listOf("complete answer"), model.chat(messages).toList())
                assertEquals(2, fixture.sent.size)
                val (stream, fallback) = fixture.sent
                assertTrue(stream.body!!.isOneShot() && fallback.body!!.isOneShot())
                assertEquals(stream.url, fallback.url)
                assertEquals("text/event-stream", stream.header("Accept"))
                assertNull(fallback.header("Accept"))
                assertStreamingBody(fallback.payload(), stream.payload())
            }
        }
    }

    @Test
    fun eofBeforeAnswerFallsBackOnceAndOnlyStreamingAddsACallTimeout() = runBlocking {
        val timeouts = mutableListOf<Long>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            timeouts += chain.call().timeout().timeoutNanos()
            val body = if (timeouts.size == 1) ": heartbeat\n\n" else answer(XAI, "complete")
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val model = XaiTextClient(9, http) { "xai-synthetic" }
        assertEquals(listOf("complete"), model.chat(listOf(user)).toList())
        assertEquals(listOf(TimeUnit.MINUTES.toNanos(10), 0L), timeouts)
    }

    @Test
    fun localAndCollectorFailuresAreNotRetriedAsTransportErrors() = runBlocking {
        val broken = Fixture { throw IllegalStateException("private") }
        val model = XaiTextClient(9, broken.http) { "xai-synthetic" }
        val failure = runCatching { model.chat(listOf(user)).toList() }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertFalse(failure.toString().contains("private"))
        assertEquals(1, broken.sent.size)

        val fixture = Fixture().apply { body = stream(XAI, "first", "second") }
        val client = XaiTextClient(9, fixture.http) { "xai-synthetic" }
        val sentinel = IOException("collector failed")
        // Collect on the producer's dispatcher so the failure propagates directly through emit.
        withContext(Dispatchers.IO) {
            val error = runCatching { client.chat(listOf(user)).collect { throw sentinel } }.exceptionOrNull()
            assertSame(sentinel, error)
        }
        assertEquals(1, fixture.sent.size)
    }

    @Test
    fun xaiDoesNotRetryWithARevokedKey() = runBlocking {
        val fixture = Fixture().apply { status = 405 }
        val model = XaiTextClient(9, fixture.http) { version ->
            assertEquals(9L, version)
            if (fixture.sent.isEmpty()) "xai-synthetic" else ""
        }
        val failure = runCatching { model.chat(listOf(user)).toList() }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(1, fixture.sent.size)
    }

    @Test
    fun networkFailuresAndOversizedBodiesAreSanitized() = runBlocking {
        for (provider in providers) {
            val fixture = Fixture().apply { body = "x".repeat(MAX_CLOUD_RESPONSE_BYTES.toInt() + 1) }
            val client = NativeCloudClient(settings.copy(recognitionBackend = provider), fixture.http)
            val limit = runCatching { client.chatRecognizer().chat(listOf(user)).single() }.exceptionOrNull()
            assertTrue(limit is IOException)
            fixture.body = "{private"
            val malformed = runCatching { client.analyzeJpeg(jpeg, "private") }.exceptionOrNull()
            assertEquals(BpExtractionError.InvalidJson, malformed)
            fixture.failure = IOException("private ${settings.anthropicApiKey}")
            val failure = runCatching { client.chatRecognizer().chat(listOf(user)).single() }.exceptionOrNull()
            assertTrue(failure is IOException)
            // Coroutine stack-trace recovery can wrap the sanitized exception.
            generateSequence(failure) { it.cause }.forEach {
                assertFalse(it.toString().contains("private"))
                assertFalse(it.toString().contains("synthetic"))
            }
            val imageFailure = runCatching { client.analyzeJpeg(jpeg, "private") }.exceptionOrNull()
            assertEquals(BpExtractionError.NetworkError, imageFailure)
            // Only chat gets a single non-streaming retry on an I/O failure before output.
            assertEquals(
                listOf(true, false, false, true, false, false),
                fixture.sent.map { it.payload().has("stream") },
            )
        }
    }

    @Test
    fun cancellationClosesBlockingCallsWithoutRetry() = runBlocking {
        for (provider in providers + XAI) {
            val started = CompletableDeferred<Unit>()
            val count = AtomicInteger()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                count.incrementAndGet()
                started.complete(Unit)
                val limit = System.nanoTime() + 5_000_000_000L
                while (!chain.call().isCanceled() && System.nanoTime() < limit) Thread.sleep(5)
                check(chain.call().isCanceled())
                throw IOException("private")
            }.build()
            val model = if (provider == XAI) XaiTextClient(1, http) { "xai-synthetic" }
                else NativeCloudClient(settings.copy(recognitionBackend = provider), http).chatRecognizer()
            val job = launch { model.chat(listOf(user)).toList() }
            withTimeout(3000) {
                started.await()
                job.cancelAndJoin()
            }
            assertEquals(1, count.get())
        }
    }
}
