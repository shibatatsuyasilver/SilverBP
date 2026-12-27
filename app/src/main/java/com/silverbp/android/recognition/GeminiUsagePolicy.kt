package com.silverbp.android.recognition

import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.flow.first

/** Applies to all Gemini content, including plain text. Metadata lookups have no user content. */
internal object GeminiUsagePolicy {
    fun allows(backend: RecognitionBackend, geminiPaidConfirmed: Boolean): Boolean =
        backend != RecognitionBackend.Cloud || geminiPaidConfirmed

    fun allows(settings: UserSettings): Boolean =
        allows(settings.recognitionBackend, settings.geminiPaidConfirmed)

    suspend fun currentSettings(): UserSettings = ServiceLocator.userSettings.flow.first()

    /** An older recognizer must never borrow confirmation for a new key or another destination. */
    fun requireCurrent(apiKey: String, current: UserSettings) {
        if (current.recognitionBackend != RecognitionBackend.Cloud ||
            !allows(current) || apiKey.isBlank() || apiKey != current.geminiApiKey
        ) throw GeminiPaidTierRequired()
    }
}

internal class GeminiPaidTierRequired : IllegalStateException(
    "請先在「AI 供應商」設定中確認您使用的是付費方案的 Gemini API。",
)
