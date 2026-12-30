package com.silverbp.android.recognition

import android.graphics.Bitmap
import android.util.Base64
import com.silverbp.android.core.network.readLimitedText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException

/** All five modalities share one guarded Gemini request path and the same response envelope. */
private class GeminiPhotoClient(
    apiKey: String,
    private val modelId: String,
    paidConfirmed: Boolean,
) {
    private val client = GeminiContentClient(apiKey, modelId, paidConfirmed)
    fun isReady() = client.ready

    suspend fun recognize(bitmap: Bitmap, prompt: String, tokenLimit: Int, ocr: Boolean = true): String {
        client.requireReady()
        // Keep food colours intact. All other photos are display readings.
        val image = if (ocr) bitmap.preprocessForOcr() else bitmap
        val jpeg = ByteArrayOutputStream().use { os ->
            image.compress(Bitmap.CompressFormat.JPEG, 90, os)
            os.toByteArray()
        }
        val body = GeminiRequest(
            contents = listOf(
                GeminiContent(parts = listOf(
                    GeminiPart(inlineData = GeminiInlineData(
                        mimeType = "image/jpeg", data = Base64.encodeToString(jpeg, Base64.NO_WRAP),
                    )),
                    GeminiPart(text = prompt),
                )),
            ),
            generationConfig = geminiGenerationConfig(modelId, photoTokenLimit = tokenLimit),
        )
        val payload = json.encodeToString(GeminiRequest.serializer(), body)
        val raw = try {
            client.execute(payload) { response ->
                if (!response.isSuccessful) throw BpExtractionError.ApiError(response.code)
                response.body?.readLimitedText().orEmpty()
            }
        } catch (_: IOException) {
            throw BpExtractionError.NetworkError
        }
        val parsed = try {
            json.decodeFromString<GeminiResponse>(raw)
        } catch (_: IllegalArgumentException) {
            throw BpExtractionError.InvalidJson
        }
        return parsed.candidates?.firstOrNull()
            ?.content?.parts?.firstNotNullOfOrNull { it.answerText }
            ?: throw BpExtractionError.InvalidJson
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}

class GeminiCloudRecognizer(
    apiKey: String,
    modelId: String = DEFAULT_MODEL,
    private val systemOverride: String = "",
    paidConfirmed: Boolean = false,
) : BpRecognizer {
    private val client = GeminiPhotoClient(apiKey, modelId, paidConfirmed)
    override fun isReady() = client.isReady()
    override suspend fun extract(bitmap: Bitmap): ExtractedReading = withContext(Dispatchers.IO) {
        BpResponseParser.parse(client.recognize(bitmap, BpPrompt.systemAndExtract(systemOverride), 256))
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-helium"
        val SUPPORTED_MODELS = listOf(
            DEFAULT_MODEL,
            "gemini-4-neon",
            "gemini-4-carbon",
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
        )
    }
}

class GeminiCloudNutritionRecognizer(
    apiKey: String,
    modelId: String = GeminiCloudRecognizer.DEFAULT_MODEL,
    paidConfirmed: Boolean = false,
) : NutritionRecognizer {
    private val client = GeminiPhotoClient(apiKey, modelId, paidConfirmed)
    override val backendTag = "ai_cloud"
    override fun isReady() = client.isReady()
    override suspend fun analyze(bitmap: Bitmap): ExtractedNutrition = withContext(Dispatchers.IO) {
        NutritionResponseParser.parse(client.recognize(bitmap, NutritionPrompt.systemAndAnalyze(), 800, ocr = false))
    }
}

class GeminiCloudMachineRecognizer(
    apiKey: String,
    modelId: String = GeminiCloudRecognizer.DEFAULT_MODEL,
    paidConfirmed: Boolean = false,
) : MachineDisplayRecognizer {
    private val client = GeminiPhotoClient(apiKey, modelId, paidConfirmed)
    override val backendTag = "ai_cloud"
    override fun isReady() = client.isReady()
    override suspend fun analyze(bitmap: Bitmap): ExtractedMachineWorkout = withContext(Dispatchers.IO) {
        MachineResponseParser.parse(client.recognize(bitmap, MachineDisplayPrompt.systemAndAnalyze(), 800))
    }
}

class GeminiCloudGlucoseRecognizer(
    apiKey: String,
    modelId: String = GeminiCloudRecognizer.DEFAULT_MODEL,
    paidConfirmed: Boolean = false,
) : GlucoseRecognizer {
    private val client = GeminiPhotoClient(apiKey, modelId, paidConfirmed)
    override val backendTag = "ai_cloud"
    override fun isReady() = client.isReady()
    override suspend fun extract(bitmap: Bitmap): ExtractedGlucose = withContext(Dispatchers.IO) {
        GlucoseResponseParser.parse(client.recognize(bitmap, GlucosePrompt.systemAndExtract(), 256))
    }
}

class GeminiCloudWeightRecognizer(
    apiKey: String,
    modelId: String = GeminiCloudRecognizer.DEFAULT_MODEL,
    paidConfirmed: Boolean = false,
) : WeightDisplayRecognizer {
    private val client = GeminiPhotoClient(apiKey, modelId, paidConfirmed)
    override val backendTag = "ai_cloud"
    override fun isReady() = client.isReady()
    override suspend fun analyze(bitmap: Bitmap): ExtractedWeight = withContext(Dispatchers.IO) {
        WeightResponseParser.parse(client.recognize(bitmap, WeightPrompt.systemAndAnalyze(), 256))
    }
}

// --- Gemini wire types (minimal) ---

@Serializable
private class GeminiRequest(
    val contents: List<GeminiContent>,
    val generationConfig: GeminiGenConfig,
)

@Serializable
internal class GeminiContent(
    val parts: List<GeminiPart>,
    /** "user" | "model" | "system". Optional so OCR call sites stay byte-identical. */
    val role: String? = null,
)

@Serializable
internal class GeminiPart(
    val text: String? = null,
    @SerialName("inline_data") val inlineData: GeminiInlineData? = null,
    val thought: Boolean = false,
) {
    val answerText: String? get() = text.takeUnless { thought }
}

@Serializable
internal class GeminiInlineData(
    @SerialName("mime_type") val mimeType: String,
    val data: String,
)

@Serializable
internal class GeminiGenConfig(
    val maxOutputTokens: Int,
    val temperature: Double? = null,
    val topP: Double? = null,
    @SerialName("response_mime_type") val responseMimeType: String? = null,
    val thinkingConfig: GeminiThinkingConfig? = null,
)

@Serializable
internal class GeminiThinkingConfig(
    val thinkingLevel: String? = null,
    val thinkingBudget: Int? = null,
)

/** Shared by streaming chat, its non-streaming fallback and all five JSON photo requests. */
internal fun geminiGenerationConfig(
    modelId: String,
    photoTokenLimit: Int? = null,
    chatEffort: ReasoningEffort? = null,
): GeminiGenConfig {
    if (chatEffort != null && photoTokenLimit == null && supportsReasoning(RecognitionBackend.Cloud, modelId)) {
        // Carbon and Gemini 3 top out at HIGH. Give Extra High more room without sending an
        // invalid enum or combining thinkingLevel with the legacy thinkingBudget field.
        val level = if (chatEffort == ReasoningEffort.ExtraHigh && !supportsExtraHigh(RecognitionBackend.Cloud, modelId)) {
            ReasoningEffort.High
        } else chatEffort
        return GeminiGenConfig(
            maxOutputTokens = chatEffort.tokenLimit,
            thinkingConfig = GeminiThinkingConfig(thinkingLevel = level.wireValue.uppercase()),
        )
    }
    val id = modelId.lowercase()
    val usesLevels = id == GeminiCloudRecognizer.DEFAULT_MODEL || id.startsWith("gemini-4-") ||
        id.startsWith("gemini-3.") || id.startsWith("gemini-3-")
    // Keep the old OCR and Coach defaults. A custom chat ID that happens to share a prefix
    // with Gemini 3 or 4 may reject thinkingLevel. Legacy Pro cannot use Flash's zero budget.
    val thinking = when {
        chatEffort != null && photoTokenLimit == null && usesLevels -> null
        "-lite" in id -> null
        id == GeminiCloudRecognizer.DEFAULT_MODEL -> GeminiThinkingConfig(thinkingLevel = "MINIMAL")
        usesLevels -> GeminiThinkingConfig(thinkingLevel = "LOW")
        id.startsWith("gemini-2.5-pro") -> GeminiThinkingConfig(thinkingBudget = 128)
        id.startsWith("gemini-2.5-flash") -> GeminiThinkingConfig(thinkingBudget = 0)
        else -> null
    }
    // The output cap includes reasoning. Leave room for a complete answer, especially for OCR.
    val answerLimit = photoTokenLimit ?: 1024
    return GeminiGenConfig(
        maxOutputTokens = if (usesLevels) 4096 else answerLimit + (thinking?.thinkingBudget ?: 0),
        temperature = when {
            usesLevels -> null
            photoTokenLimit != null -> 0.0
            else -> 0.6
        },
        topP = if (usesLevels) null else 0.95,
        responseMimeType = if (photoTokenLimit != null) "application/json" else null,
        thinkingConfig = thinking,
    )
}

@Serializable
private class GeminiResponse(
    val candidates: List<GeminiCandidate>? = null,
)

@Serializable
private class GeminiCandidate(
    val content: GeminiContent? = null,
    val finishReason: String? = null,
)
