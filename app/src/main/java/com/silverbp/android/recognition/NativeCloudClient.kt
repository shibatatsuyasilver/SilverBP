package com.silverbp.android.recognition

import android.graphics.Bitmap
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.core.network.readLimitedText
import com.silverbp.android.recognition.chat.ChatHttpException
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.settings.UserSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** One immutable provider selection for the entire reviewed turn or photo. */
internal class NativeCloudClient(
    settings: UserSettings,
    client: OkHttpClient = defaultClient,
    private val chatImage: (String) -> ByteArray = { path ->
        checkNotNull(decodeFileWithExif(File(path), maxDim = 1536)).jpeg(85)
    },
) {
    private val provider = settings.recognitionBackend
    private val apiKey: String
    private val model: String
    private val bpSystem = settings.systemPrompt

    init {
        when (provider) {
            RecognitionBackend.OpenAI -> {
                apiKey = settings.openAiApiKey
                model = settings.openAiModel.ifBlank { DEFAULT_OPENAI_MODEL }
            }
            RecognitionBackend.Anthropic -> {
                apiKey = settings.anthropicApiKey
                model = settings.anthropicModel.ifBlank { DEFAULT_ANTHROPIC_MODEL }
            }
            else -> error("Unsupported cloud provider")
        }
    }

    private val ready = isValidApiKey(apiKey, provider) && isValidModelId(model)
    // Custom auth headers survive some HTTP redirects. Never follow one, even to another HTTPS URL.
    private val http = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    fun chatRecognizer(): ChatRecognizer = object : ChatRecognizer {
        override fun isReady() = ready
        override fun supportsImages() = true

        override fun chat(messages: List<ChatMessage>): Flow<String> = flow {
            check(ready) { "Cloud provider not configured" }
            val system = messages.filter { it.role == ChatMessage.Role.System }.joinToString("\n\n") { it.text }
            // A trimmed history may start with a synthetic assistant marker. Claude needs a user first.
            val turns = messages.filter { it.role != ChatMessage.Role.System }
                .dropWhile { it.role != ChatMessage.Role.User }
            require(turns.lastOrNull()?.role == ChatMessage.Role.User)
            // Images are single-turn attachments. Never reopen a prior photo from history.
            val jpeg = try {
                turns.last().imagePath?.let(chatImage)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw SerializationException("Cannot attach image")
            }
            emit(complete(system, turns, jpeg))
        }.flowOn(Dispatchers.IO)
    }

    fun bpRecognizer(): BpRecognizer = object : BpRecognizer {
        override fun isReady() = ready
        override suspend fun extract(bitmap: Bitmap) =
            BpResponseParser.parse(photo(bitmap, BpPrompt.systemAndExtract(bpSystem)))
    }

    fun glucoseRecognizer(): GlucoseRecognizer = object : GlucoseRecognizer {
        override val backendTag = "ai_cloud"
        override fun isReady() = ready
        override suspend fun extract(bitmap: Bitmap) =
            GlucoseResponseParser.parse(photo(bitmap, GlucosePrompt.systemAndExtract()))
    }

    fun weightRecognizer(): WeightDisplayRecognizer = object : WeightDisplayRecognizer {
        override val backendTag = "ai_cloud"
        override fun isReady() = ready
        override suspend fun analyze(bitmap: Bitmap) =
            WeightResponseParser.parse(photo(bitmap, WeightPrompt.systemAndAnalyze()))
    }

    fun machineRecognizer(): MachineDisplayRecognizer = object : MachineDisplayRecognizer {
        override val backendTag = "ai_cloud"
        override fun isReady() = ready
        override suspend fun analyze(bitmap: Bitmap) =
            MachineResponseParser.parse(photo(bitmap, MachineDisplayPrompt.systemAndAnalyze()))
    }

    fun nutritionRecognizer(): NutritionRecognizer = object : NutritionRecognizer {
        override val backendTag = "ai_cloud"
        override fun isReady() = ready
        override suspend fun analyze(bitmap: Bitmap) =
            NutritionResponseParser.parse(photo(bitmap, NutritionPrompt.systemAndAnalyze(), ocr = false))
    }

    private suspend fun photo(bitmap: Bitmap, prompt: String, ocr: Boolean = true) = withContext(Dispatchers.IO) {
        // Keep food colours intact. Re-encoding removes metadata for every modality.
        val image = if (ocr) bitmap.preprocessForOcr() else bitmap
        analyzeJpeg(image.jpeg(90), prompt)
    }

    internal suspend fun analyzeJpeg(jpeg: ByteArray, prompt: String): String {
        if (!ready) throw BpExtractionError.ModelNotLoaded
        return try {
            complete(prompt, listOf(ChatMessage(role = ChatMessage.Role.User, text = "")), jpeg)
        } catch (http: ChatHttpException) {
            throw BpExtractionError.ApiError(http.statusCode)
        } catch (_: IOException) {
            throw BpExtractionError.NetworkError
        } catch (_: SerializationException) {
            throw BpExtractionError.InvalidJson
        }
    }

    private suspend fun complete(system: String, turns: List<ChatMessage>, jpeg: ByteArray?): String {
        val openAi = provider == RecognitionBackend.OpenAI
        val body = nativeRequestBody(openAi, model, system, turns, jpeg)
        val request = Request.Builder().apply {
            if (openAi) {
                url("https://api.openai.com/v1/chat/completions")
                header("Authorization", "Bearer $apiKey")
            } else {
                url("https://api.anthropic.com/v1/messages")
                header("x-api-key", apiKey)
                header("anthropic-version", "2023-06-01")
            }
        }.post(body.toRequestBody(JSON_MEDIA_TYPE)).build()

        // execute() and response reads block. A timeout or consent revocation must close the socket.
        val call = http.newCall(request)
        val cancellation = Job(currentCoroutineContext().job)
        cancellation.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
        val raw = try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                if (!response.isSuccessful) throw ChatHttpException(response.code)
                response.body?.readLimitedText().orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (http: ChatHttpException) {
            throw http
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            // Transport exceptions may contain headers. Retain neither message nor cause.
            throw IOException("Cloud request failed")
        } finally {
            cancellation.complete()
        }
        currentCoroutineContext().ensureActive()
        return nativeResponseText(openAi, raw)
    }

    companion object {
        const val DEFAULT_OPENAI_MODEL = "gpt-6.2-sol"
        val OPENAI_MODELS = listOf(DEFAULT_OPENAI_MODEL, "gpt-6.3-astra", "gpt-6.1-terra", "gpt-6-luna")
        const val DEFAULT_ANTHROPIC_MODEL = "claude-sonnet-5-6"
        val ANTHROPIC_MODELS = listOf(DEFAULT_ANTHROPIC_MODEL, "claude-opus-5-6", "claude-haiku-5-5")

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val defaultClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")

        fun isValidModelId(id: String) =
            modelId.matches(id) && !id.startsWith("sk-") && !id.startsWith("AIza")

        fun isValidApiKey(key: String) = key.length in 1..512 && key.all { it.code in 33..126 }

        /** Also catch recognized credentials pasted in the wrong field, without requiring a prefix. */
        fun isValidApiKey(key: String, backend: RecognitionBackend) = isValidApiKey(key) && when (backend) {
            RecognitionBackend.Cloud -> !key.startsWith("sk-")
            RecognitionBackend.OpenAI -> !key.startsWith("sk-ant-") && !key.startsWith("AIza")
            RecognitionBackend.Anthropic ->
                !key.startsWith("AIza") && (!key.startsWith("sk-") || key.startsWith("sk-ant-"))
            else -> false
        }
    }
}

private fun Bitmap.jpeg(quality: Int): ByteArray = ByteArrayOutputStream().use { output ->
    check(compress(Bitmap.CompressFormat.JPEG, quality, output))
    output.toByteArray()
}
