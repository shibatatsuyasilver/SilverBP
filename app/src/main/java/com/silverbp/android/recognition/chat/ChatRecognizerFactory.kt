package com.silverbp.android.recognition.chat

import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.GeminiUsagePolicy
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.ReasoningEffort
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
        if (saved.isBlank() || saved.startsWith("gemma-", ignoreCase = true)) DEFAULT_CHAT_MODEL
        else GeminiCloudRecognizer.migrateRetiredModel(saved)

    suspend fun current(): ChatRecognizer = forAssistant(ServiceLocator.userSettings.flow.first())

    fun forAssistant(settings: UserSettings): ChatRecognizer =
        create(settings, settings.recognitionBackend, settings.chatReasoningEffort)

    /** Coach and training keep their existing defaults, including the weekly backend override. */
    fun forSettings(
        settings: UserSettings,
        backend: RecognitionBackend = settings.recognitionBackend,
    ): ChatRecognizer = create(settings, backend, effort = null)

    private fun create(
        settings: UserSettings,
        backend: RecognitionBackend,
        effort: ReasoningEffort?,
    ): ChatRecognizer {
        // The only override is Nano's on-device weekly report via Gemma.
        require(backend == settings.recognitionBackend ||
            (backend == RecognitionBackend.Local && settings.recognitionBackend == RecognitionBackend.AICore))
        return when (backend) {
            RecognitionBackend.OpenAI, RecognitionBackend.Anthropic ->
                NativeCloudClient(settings).chatRecognizer(effort ?: ReasoningEffort.Low)
            RecognitionBackend.XAI -> XaiTextClient(settings.xaiKeyVersion)
            RecognitionBackend.Cloud -> GeminiCloudChatRecognizer(
                apiKey = settings.geminiApiKey,
                modelId = geminiChatModel(settings.geminiModel),
                paidConfirmed = GeminiUsagePolicy.allows(settings),
                effort = effort,
            )
            RecognitionBackend.Local -> GemmaLocalChatRecognizer()
            RecognitionBackend.AICore -> AICoreChatRecognizer()
        }
    }
}
