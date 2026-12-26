package com.silverbp.android.recognition.chat

import com.silverbp.android.core.network.readLimitedText
import com.silverbp.android.core.network.readLimitedLine
import com.silverbp.android.core.network.MAX_CLOUD_RESPONSE_BYTES
import android.graphics.Bitmap
import android.util.Base64
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.recognition.GeminiContent
import com.silverbp.android.recognition.GeminiInlineData
import com.silverbp.android.recognition.GeminiPart
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.decodeFileWithExif
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Free-form chat recognizer that calls Gemini's REST `:streamGenerateContent`.
 *
 * Reuses the wire types declared in [com.silverbp.android.recognition.GeminiCloudRecognizer]
 * (now `internal`) so we have a single source of truth for the request shape.
 *
 * Streaming uses Server-Sent-Events (`?alt=sse`). Each SSE chunk's
 * `candidates[0].content.parts[*].text` is emitted as a delta. Unsupported
 * streaming endpoints or network failures before visible output may fall back
 * once to `:generateContent`. Partial answers and cancellations are never retried.
 */
class GeminiCloudChatRecognizer(
    private val apiKey: String,
    private val modelId: String,
    client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build(),
) : ChatRecognizer {

    // API keys use a custom header: OkHttp only strips Authorization on a
    // cross-origin redirect, so disable redirects even for an injected client.
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun isReady(): Boolean = NativeCloudClient.isValidApiKey(apiKey, RecognitionBackend.Cloud) &&
        NativeCloudClient.isValidModelId(modelId)
    override fun supportsImages(): Boolean = true

    override fun chat(messages: List<ChatMessage>): Flow<String> = flow {
        require(isReady()) { "Invalid Gemini configuration" }

        val systemText = messages
            .filter { it.role == ChatMessage.Role.System }
            .joinToString("\n\n") { it.text.trim() }
        val turnsForApi = messages.filter { it.role != ChatMessage.Role.System }

        val contents = turnsForApi.map { m ->
            val parts = mutableListOf<GeminiPart>()
            if (m.imagePath != null && m.role == ChatMessage.Role.User) {
                inlineImagePart(m.imagePath)?.let { parts.add(it) }
            }
            if (m.text.isNotBlank()) parts.add(GeminiPart(text = m.text))
            GeminiContent(
                parts = parts,
                role = if (m.role == ChatMessage.Role.User) "user" else "model",
            )
        }

        val body = ChatRequest(
            contents = contents,
            systemInstruction = if (systemText.isNotBlank()) {
                GeminiContent(parts = listOf(GeminiPart(text = systemText)))
            } else null,
            generationConfig = ChatGenConfig(
                temperature = 0.6,
                topP = 0.95,
                maxOutputTokens = 1024,
                // Disable thinking ONLY on models that support the field.
                // Flash 2.5 / Pro 2.5 default thinking=ON and leak the trace
                // ("User asks: ...", "Constraints: ...") into the response.
                // Gemma cloud + flash-lite don't have thinking and reject
                // this field with HTTP 400 INVALID_ARGUMENT.
                thinkingConfig = if (supportsThinkingConfig(modelId)) {
                    ThinkingConfig(thinkingBudget = 0)
                } else null,
            ),
        )
        val payload = json.encodeToString(ChatRequest.serializer(), body)

        if (isGemmaCloudModel(modelId)) {
            // Buffer before cleanup; no partial answer has been shown yet.
            val buffer = StringBuilder()
            streamWithFallback(object : FlowCollector<String> {
                override suspend fun emit(value: String) { buffer.append(value) }
            }, payload, buffered = true)
            val cleaned = stripCotPreambleIfPresent(buffer.toString())
            if (cleaned.isBlank()) throw SerializationException("Empty chat response")
            emit(cleaned)
        } else {
            streamWithFallback(this, payload)
        }
    }.flowOn(Dispatchers.IO)

    private fun isGemmaCloudModel(modelId: String): Boolean =
        modelId.lowercase().startsWith("gemma-")

    private suspend fun streamWithFallback(
        collector: FlowCollector<String>,
        payload: String,
        buffered: Boolean = false,
    ) {
        var emitted = false
        val pending = StringBuilder()
        val sink = object : FlowCollector<String> {
            override suspend fun emit(value: String) {
                if (buffered) pending.append(value) else {
                    // Mark before calling downstream: a collector failure must not retry.
                    emitted = true
                    collector.emit(value)
                }
            }
        }
        val streamed = try {
            streamSse(sink, payload)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (network: IOException) {
            currentCoroutineContext().ensureActive()
            if (emitted) throw network
            false
        }
        currentCoroutineContext().ensureActive()
        if (!streamed) {
            collector.emit(generateContentOnce(payload))
        } else if (buffered) {
            collector.emit(pending.toString())
        }
    }

    /**
     * Last-resort defence against Gemma cloud's "show your work" output style.
     *
     * Patterns observed on `gemma-4-31b-it`:
     *  1. CoT preamble — `* User question: ...`, `* Role: ...`,
     *     `* Constraints: ...`, English bullet labels before the answer.
     *  2. Self-quoted answer — `"<answer>."<answer>.` (quoted then unquoted).
     *  3. Doubled answer — `<answer><answer>` (literal repetition).
     *  4. Self-checklist — `* First word is the answer? Yes. * No headers?
     *     Yes. ...` where the model evaluates its own compliance with the
     *     prompt and the actual answer follows the last `Yes.`.
     *
     * Strategy (idempotent on clean responses):
     *  - Step A: if response contains checklist tails (`? Yes.`, `? No.`,
     *    `？是。`, `？否。`), take everything after the LAST one.
     *  - Step B: drop preamble lines (bullets, headings, CoT labels).
     *  - Step C: if a quoted segment remains, prefer trailing unquoted text;
     *    else use the quoted content itself.
     *  - Step D: dedup if exactly `X + X`.
     */
    internal fun stripCotPreambleIfPresent(raw: String): String {
        if (raw.isBlank()) return raw
        var t = raw.trim()

        // Step A: strip self-checklist preamble.
        val checklistEndRegex = Regex("[?？]\\s*(Yes|No|是|否|True|False|true|false)[.。]?")
        val checklistEnds = checklistEndRegex.findAll(t).toList()
        if (checklistEnds.size >= 2) {
            val last = checklistEnds.last()
            val tail = t.substring(last.range.last + 1).trim()
            if (tail.length >= 10) t = tail
        }

        // Step B: drop preamble lines.
        val cotMarkers = listOf(
            "User question:", "User asks:", "Role:", "Constraints:",
            "Latest blood pressure:", "Final answer:",
        )
        val lines = t.lines()
        val firstAnswerIdx = lines.indexOfFirst { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@indexOfFirst false
            val isMeta = trimmed.startsWith("*") ||
                trimmed.startsWith("-") ||
                trimmed.startsWith("#") ||
                cotMarkers.any { trimmed.contains(it) }
            !isMeta
        }
        if (firstAnswerIdx > 0) {
            t = lines.drop(firstAnswerIdx).joinToString("\n").trim()
        }

        // Step C: strip self-quoted version.
        val selfQuoteRegex = Regex("[\"“「]([^\"”」]{10,})[\"”」]")
        val matches = selfQuoteRegex.findAll(t).toList()
        if (matches.isNotEmpty()) {
            val lastMatch = matches.last()
            val tail = t.substring(lastMatch.range.last + 1).trim()
            t = if (tail.isNotEmpty()) tail else lastMatch.groupValues[1].trim()
        }

        // Step D: dedup exact repetition.
        return dedupExactRepeat(t)
    }

    /**
     * Drop a duplicated trailing copy. Two cases:
     *  1. Whole string is `X + X` → return `X`.
     *  2. Trailing suffix is repeated: `<preamble><X><X>` → return `<preamble><X>`.
     */
    private fun dedupExactRepeat(s: String): String {
        val t = s.trim()
        val n = t.length
        if (n < 20) return t

        // Case 1: whole string is X+X (with small whitespace slack).
        val mid = n / 2
        for (offset in -3..3) {
            val cut = mid + offset
            if (cut < 10 || cut > n - 10) continue
            val a = t.substring(0, cut).trim()
            val b = t.substring(cut).trim()
            if (a.isNotEmpty() && a == b) return a
        }

        // Case 2: longest repeated trailing suffix.
        // Find largest L in [10..n/2] such that t[n-2L..n-L].trim() == t[n-L..n].trim().
        for (L in (n / 2) downTo 10) {
            if (n - 2 * L < 0) continue
            val a = t.substring(n - 2 * L, n - L).trim()
            val b = t.substring(n - L).trim()
            if (a == b && a.length >= 10) {
                return t.substring(0, n - L).trimEnd()
            }
        }
        return t
    }

    // execute() and body reads block. Propagate a timeout or consent withdrawal immediately,
    // even when there is no next chunk on which to check the coroutine's cancellation.
    private suspend inline fun <T> execute(request: Request, read: (Response) -> T): T {
        val call = client.newCall(request)
        val cancellation = Job(currentCoroutineContext().job)
        cancellation.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        return try {
            currentCoroutineContext().ensureActive()
            call.execute().use(read)
        } finally {
            cancellation.complete()
        }
    }

    /** Returns true iff at least one delta was emitted. Caller passes the FlowCollector. */
    private suspend fun streamSse(collector: FlowCollector<String>, payload: String): Boolean {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:streamGenerateContent?alt=sse"
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        currentCoroutineContext().ensureActive()
        return execute(request) { response ->
            if (!response.isSuccessful) {
                // Retry only endpoints that do not support streaming. Never log bodies.
                if (response.code in setOf(400, 404, 405, 501)) return@execute false
                throw ChatHttpException(response.code)
            }
            var emitted = false
            val reader = response.body?.source()
                ?: throw SerializationException("Missing chat response")
            reader.use { source ->
                var received = 0L
                while (!source.exhausted()) {
                    val (line, consumed) = source.readLimitedLine(MAX_CLOUD_RESPONSE_BYTES - received)
                    received += consumed
                    currentCoroutineContext().ensureActive()
                    if (!line.startsWith("data:")) continue
                    val payloadJson = line.removePrefix("data:").trim()
                    if (payloadJson == "[DONE]") break
                    if (payloadJson.isEmpty()) continue
                    // Malformed chunks are errors, not silently missing answer fragments.
                    val parsed = decodeChunk(payloadJson)
                    val text = parsed.text()
                    if (text.isNotEmpty()) {
                        collector.emit(text)
                        emitted = true
                    }
                }
            }
            if (!emitted) throw SerializationException("Empty chat response")
            true
        }
    }

    private suspend fun generateContentOnce(payload: String): String {
        currentCoroutineContext().ensureActive()
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent"
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return execute(request) { response ->
            if (!response.isSuccessful) throw ChatHttpException(response.code)
            val raw = response.body?.readLimitedText().orEmpty()
            currentCoroutineContext().ensureActive()
            val text = decodeChunk(raw).text()
            if (text.isBlank()) throw SerializationException("Empty chat response")
            text
        }
    }

    // JSON diagnostics can quote the full response body.
    private fun decodeChunk(raw: String): ChatStreamChunk = try {
        json.decodeFromString<ChatStreamChunk>(raw)
    } catch (_: IllegalArgumentException) {
        throw SerializationException("Invalid chat response")
    }

    private fun inlineImagePart(path: String): GeminiPart? {
        val file = File(path)
        if (!file.exists()) return null
        val bmp: Bitmap = decodeFileWithExif(file, maxDim = CHAT_IMAGE_MAX_DIM) ?: return null
        val bytes = ByteArrayOutputStream().use { os ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, os)
            os.toByteArray()
        }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return GeminiPart(inlineData = GeminiInlineData(mimeType = "image/jpeg", data = b64))
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val CHAT_IMAGE_MAX_DIM = 1536

        /**
         * Only `gemini-2.5-pro` and `gemini-2.5-flash` accept `thinkingConfig`
         * on the REST API. `gemini-2.5-flash-lite` and Gemma cloud models
         * reject it with 400 INVALID_ARGUMENT.
         */
        internal fun supportsThinkingConfig(modelId: String): Boolean {
            val m = modelId.lowercase()
            if (!m.startsWith("gemini-2.5-")) return false
            if (m.contains("flash-lite")) return false
            return true
        }
    }
}

@Serializable
private class ChatRequest(
    val contents: List<GeminiContent>,
    @SerialName("system_instruction") val systemInstruction: GeminiContent? = null,
    val generationConfig: ChatGenConfig,
)

@Serializable
private class ChatGenConfig(
    val temperature: Double,
    val topP: Double,
    val maxOutputTokens: Int,
    val thinkingConfig: ThinkingConfig? = null,
)

@Serializable
private data class ThinkingConfig(
    val thinkingBudget: Int,
)

@Serializable
private class ChatStreamChunk(
    val candidates: List<ChatCandidate>? = null,
) {
    fun text(): String = candidates?.firstOrNull()?.content?.parts
        ?.mapNotNull { it.text }?.joinToString("").orEmpty()
}

@Serializable
private class ChatCandidate(
    val content: GeminiContent? = null,
    val finishReason: String? = null,
)
