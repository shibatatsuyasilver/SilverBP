package com.silverbp.android.recognition

import android.graphics.Bitmap
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.flow.first

/**
 * Resolves a [BpRecognizer] from current [UserSettings]. Cheap to call —
 * always re-reads settings so toggling backend in the UI applies on next capture.
 */
object RecognizerFactory {
    suspend fun current(): BpRecognizer = forSettings(ServiceLocator.userSettings.flow.first())

    fun forSettings(settings: UserSettings): BpRecognizer =
        when (settings.recognitionBackend) {
            RecognitionBackend.OpenAI, RecognitionBackend.Anthropic ->
                NativeCloudClient(settings).bpRecognizer()
            RecognitionBackend.XAI -> UnsupportedImageRecognizer
            RecognitionBackend.Cloud -> GeminiCloudRecognizer(
                apiKey = settings.geminiApiKey,
                paidConfirmed = GeminiUsagePolicy.allows(settings),
                modelId = settings.geminiModel.ifBlank { GeminiCloudRecognizer.DEFAULT_MODEL },
                systemOverride = settings.systemPrompt,
            )
            RecognitionBackend.Local -> GemmaLocalRecognizer()
            RecognitionBackend.AICore -> AICoreBpRecognizer()
        }
}

internal class ImageProviderRequired : IllegalStateException(
    "此供應商不支援圖片。請選擇支援圖片辨識的 AI 供應商，或改用手動輸入。",
)

/** Text-only providers never trigger image processing or a silent fallback to another provider. */
internal object UnsupportedImageRecognizer : BpRecognizer, GlucoseRecognizer, WeightDisplayRecognizer,
    MachineDisplayRecognizer, NutritionRecognizer {
    override val backendTag = "none"
    override fun isReady() = false
    override suspend fun extract(bitmap: Bitmap): Nothing = throw ImageProviderRequired()
    override suspend fun analyze(bitmap: Bitmap): Nothing = throw ImageProviderRequired()
}
