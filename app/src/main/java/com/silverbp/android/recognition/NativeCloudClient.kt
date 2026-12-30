package com.silverbp.android.recognition

import android.graphics.Bitmap
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.recognition.chat.ChatHttpException
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.settings.UserSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import okhttp3.OkHttpClient

/** One immutable provider selection for the entire reviewed turn or photo. */
internal class NativeCloudClient(
    settings: UserSettings,
    client: OkHttpClient = NativeCloudTransport.defaultClient,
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
            RecognitionBackend.XAI -> error("xAI only supports text via XaiTextClient")
            else -> error("Unsupported cloud provider")
        }
    }

    private val ready = isValidApiKey(apiKey, provider) && isValidModelId(model)
    private val transport = NativeCloudTransport(provider, client)

    fun chatRecognizer(effort: ReasoningEffort = ReasoningEffort.Low): ChatRecognizer = object : ChatRecognizer {
        override fun isReady() = ready
        override fun supportsImages() = true

        override fun chat(messages: List<ChatMessage>): Flow<String> = flow {
            check(ready) { "Cloud provider not configured" }
            val chat = NativeChatTurns(messages)
            // Images are single-turn attachments. Never reopen a prior photo from history.
            val jpeg = try {
                chat.turns.last().imagePath?.let(chatImage)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw SerializationException("Cannot attach image")
            }
            emit(transport.complete(apiKey, model, chat.system, chat.turns, jpeg, effort))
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
            val user = ChatMessage(role = ChatMessage.Role.User, text = "")
            transport.complete(apiKey, model, prompt, listOf(user), jpeg)
        } catch (http: ChatHttpException) {
            throw BpExtractionError.ApiError(http.statusCode)
        } catch (_: IOException) {
            throw BpExtractionError.NetworkError
        } catch (_: SerializationException) {
            throw BpExtractionError.InvalidJson
        }
    }

    companion object {
        const val DEFAULT_OPENAI_MODEL = "gpt-6.2-sol"
        val OPENAI_MODELS = listOf(DEFAULT_OPENAI_MODEL, "gpt-6.3-astra", "gpt-6.1-terra", "gpt-6-luna")
        const val DEFAULT_ANTHROPIC_MODEL = "claude-sonnet-5-6"
        val ANTHROPIC_MODELS = listOf(DEFAULT_ANTHROPIC_MODEL, "claude-opus-5-6", "claude-haiku-5-5")

        private val modelId = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")

        fun isValidModelId(id: String) =
            modelId.matches(id) && !id.startsWith("sk-") && !id.startsWith("AIza") && !isXaiKey(id)

        private fun isXaiKey(value: String) = value.startsWith("xai-", ignoreCase = true)

        fun isValidApiKey(key: String) = key.length in 1..512 && key.all { it.code in 33..126 }

        /** Also catch recognized credentials pasted in the wrong field, without requiring a prefix. */
        fun isValidApiKey(key: String, backend: RecognitionBackend) = isValidApiKey(key) && when (backend) {
            RecognitionBackend.Cloud -> !isXaiKey(key) && !key.startsWith("sk-")
            RecognitionBackend.OpenAI -> !isXaiKey(key) && !key.startsWith("sk-ant-") && !key.startsWith("AIza")
            RecognitionBackend.Anthropic ->
                !isXaiKey(key) && !key.startsWith("AIza") && (!key.startsWith("sk-") || key.startsWith("sk-ant-"))
            RecognitionBackend.XAI -> !key.startsWith("sk-") && !key.startsWith("AIza")
            else -> false
        }
    }
}

private fun Bitmap.jpeg(quality: Int): ByteArray = ByteArrayOutputStream().use { output ->
    check(compress(Bitmap.CompressFormat.JPEG, quality, output))
    output.toByteArray()
}
