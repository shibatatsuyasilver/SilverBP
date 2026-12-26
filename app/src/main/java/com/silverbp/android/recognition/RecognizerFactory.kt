package com.silverbp.android.recognition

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
            RecognitionBackend.Cloud -> GeminiCloudRecognizer(
                apiKey = settings.geminiApiKey,
                modelId = settings.geminiModel.ifBlank { GeminiCloudRecognizer.DEFAULT_MODEL },
                systemOverride = settings.systemPrompt,
            )
            RecognitionBackend.Local -> GemmaLocalRecognizer()
            RecognitionBackend.AICore -> AICoreBpRecognizer()
        }
}
