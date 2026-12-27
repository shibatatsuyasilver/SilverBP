package com.silverbp.android.recognition.chat

import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.GeminiUsagePolicy
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.flow.first

/**
 * Mirror of [com.silverbp.android.recognition.RecognizerFactory] for chat.
 * Re-reads settings on every call so backend toggles in Settings take effect
 * on the next user turn — same UX as OCR.
 */
object ChatRecognizerFactory {
    const val DEFAULT_CHAT_MODEL = GeminiCloudRecognizer.DEFAULT_MODEL

    // Legacy Gemma cloud selections were OCR-only because they can expose reasoning in chat.
    internal fun geminiChatModel(saved: String): String =
        if (saved.isBlank() || saved.startsWith("gemma-", ignoreCase = true)) DEFAULT_CHAT_MODEL else saved

    suspend fun current(): ChatRecognizer = forSettings(ServiceLocator.userSettings.flow.first())

    /** Pin the request to the backend shown at review, including the weekly override. */
    fun forSettings(
        settings: UserSettings,
        backend: RecognitionBackend = settings.recognitionBackend,
    ): ChatRecognizer {
        // The only override is Nano's on-device weekly report via Gemma.
        require(backend == settings.recognitionBackend ||
            (backend == RecognitionBackend.Local && settings.recognitionBackend == RecognitionBackend.AICore))
        return when (backend) {
            RecognitionBackend.OpenAI, RecognitionBackend.Anthropic -> NativeCloudClient(settings).chatRecognizer()
            RecognitionBackend.XAI -> XaiTextClient(settings.xaiKeyVersion)
            RecognitionBackend.Cloud -> GeminiCloudChatRecognizer(
                apiKey = settings.geminiApiKey,
                modelId = geminiChatModel(settings.geminiModel),
                paidConfirmed = GeminiUsagePolicy.allows(settings),
            )
            RecognitionBackend.Local -> GemmaLocalChatRecognizer()
            RecognitionBackend.AICore -> AICoreChatRecognizer()
        }
    }
}
