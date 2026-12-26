package com.silverbp.android.recognition

import com.silverbp.android.recognition.RecognitionBackend.AICore
import com.silverbp.android.recognition.RecognitionBackend.Anthropic
import com.silverbp.android.recognition.RecognitionBackend.Cloud
import com.silverbp.android.recognition.RecognitionBackend.Local
import com.silverbp.android.recognition.RecognitionBackend.OpenAI
import com.silverbp.android.recognition.chat.AICoreChatRecognizer
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.recognition.chat.GemmaLocalChatRecognizer
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.chat.ChatUiState
import org.junit.Assert.*
import org.junit.Test

class ProviderRoutingTest {
    private val allKeys = UserSettings(
        geminiApiKey = "AIza-fixture",
        openAiApiKey = "sk-proj-fixture",
        anthropicApiKey = "sk-ant-fixture",
    )

    private fun readiness(settings: UserSettings) = listOf(
        ChatRecognizerFactory.forSettings(settings).isReady(),
        RecognizerFactory.forSettings(settings).isReady(),
        GlucoseRecognizerFactory.forSettings(settings).isReady(),
        WeightRecognizerFactory.forSettings(settings).isReady(),
        MachineDisplayRecognizerFactory.forSettings(settings).isReady(),
        NutritionRecognizerFactory.forSettings(settings).isReady(),
    )

    @Test fun eachCloudUsesOnlyItsOwnKeyEvenWhenGemmaIsDownloaded() {
        for (backend in listOf(Cloud, OpenAI, Anthropic)) {
            val settings = allKeys.copy(recognitionBackend = backend, modelDownloaded = true)
            val withoutKey = when (backend) {
                Cloud -> settings.copy(geminiApiKey = "")
                OpenAI -> settings.copy(openAiApiKey = "")
                else -> settings.copy(anthropicApiKey = "")
            }
            assertTrue(readiness(settings).all { it })
            assertTrue(readiness(withoutKey).none { it })
            assertTrue(ChatRecognizerFactory.forSettings(settings).supportsImages())
            assertEquals("ai_cloud", NutritionRecognizerFactory.forSettings(settings).backendTag)
            assertTrue(ChatUiState(sessionId = "session", backend = backend).canSend("draft"))
            val camera = RecognitionReadiness(backend, ModelLoadPhase.Failed("offline"))
            assertTrue(camera.ready)
            assertFalse(camera.showModelBanner)
        }
    }

    @Test fun localChoicesAndUnknownSettingsNeverResolveToCloud() {
        assertEquals(Cloud, RecognitionBackend.fromRaw("cloud"))
        assertEquals(Local, RecognitionBackend.fromRaw("unknown"))
        for (route in RecognitionBackend.entries) assertEquals(route, RecognitionBackend.fromRaw(route.raw))
        val gemma = allKeys.copy(recognitionBackend = Local)
        val nano = allKeys.copy(recognitionBackend = AICore)
        assertTrue(ChatRecognizerFactory.forSettings(gemma) is GemmaLocalChatRecognizer)
        assertTrue(ChatRecognizerFactory.forSettings(nano) is AICoreChatRecognizer)
        assertTrue(ChatRecognizerFactory.forSettings(nano, Local) is GemmaLocalChatRecognizer)
        assertTrue(RecognizerFactory.forSettings(gemma) is GemmaLocalRecognizer)
        assertTrue(RecognizerFactory.forSettings(nano) is AICoreBpRecognizer)
        for (s in listOf(gemma, nano)) {
            assertTrue(NutritionRecognizerFactory.forSettings(s) is NotConfiguredNutritionRecognizer)
            assertFalse(ChatUiState(sessionId = "session", backend = s.recognitionBackend).canSend("draft"))
        }
    }

    @Test fun explicitOverridesCanNeverChangeTheCloudDestination() {
        for (selected in RecognitionBackend.entries) {
            for (requested in listOf(Cloud, OpenAI, Anthropic).filterNot { it == selected }) {
                assertThrows(IllegalArgumentException::class.java) {
                    ChatRecognizerFactory.forSettings(allKeys.copy(recognitionBackend = selected), requested)
                }
            }
        }
    }
}
