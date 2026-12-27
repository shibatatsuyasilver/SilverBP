package com.silverbp.android.recognition

import com.silverbp.android.recognition.RecognitionBackend.AICore
import com.silverbp.android.recognition.RecognitionBackend.Anthropic
import com.silverbp.android.recognition.RecognitionBackend.Cloud
import com.silverbp.android.recognition.RecognitionBackend.Local
import com.silverbp.android.recognition.RecognitionBackend.OpenAI
import com.silverbp.android.recognition.RecognitionBackend.XAI
import com.silverbp.android.recognition.chat.AICoreChatRecognizer
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.recognition.chat.GemmaLocalChatRecognizer
import com.silverbp.android.recognition.chat.XaiTextClient
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.chat.ChatUiState
import org.junit.Assert.*
import org.junit.Test

class ProviderRoutingTest {
    private val allKeys = UserSettings(
        geminiApiKey = "AIza-fixture",
        geminiPaidConfirmed = true,
        openAiApiKey = "sk-proj-fixture",
        anthropicApiKey = "sk-ant-fixture",
        xaiKeyVersion = 1,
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
                Anthropic -> settings.copy(anthropicApiKey = "")
                else -> error("Expected an image-capable cloud provider")
            }
            assertTrue(readiness(settings).all { it })
            assertTrue(readiness(withoutKey).none { it })
            assertTrue(ChatRecognizerFactory.forSettings(settings).supportsImages())
            assertEquals("ai_cloud", NutritionRecognizerFactory.forSettings(settings).backendTag)
            assertTrue(ChatUiState(sessionId = "session", backend = backend).canSend("draft"))
            val camera = RecognitionReadiness(backend, ModelLoadPhase.Failed("offline"), geminiPaidConfirmed = true)
            assertTrue(camera.ready)
            assertFalse(camera.showModelBanner)
        }
    }

    @Test fun xaiOnlyRoutesTextEvenWhenOtherCloudKeysAndLocalModelsExist() {
        val selected = allKeys.copy(recognitionBackend = XAI, modelDownloaded = true)
        assertEquals(XAI, RecognitionBackend.fromRaw("xai"))
        assertTrue(XAI.isCloud)
        val chat = ChatRecognizerFactory.forSettings(selected)
        assertTrue(chat is XaiTextClient)
        assertFalse(chat.supportsImages())
        assertEquals(listOf(true, false, false, false, false, false), readiness(selected))
        assertTrue(readiness(selected.copy(xaiKeyVersion = 0)).none { it })
        val camera = RecognitionReadiness(XAI, ModelLoadPhase.Ready)
        assertFalse(camera.ready)
        assertFalse(camera.showModelBanner)
        assertTrue(ChatUiState(sessionId = "session", backend = XAI).canSend("draft"))
    }

    @Test fun savedGeminiKeyAloneCannotEnableAnyContentRoute() {
        val selected = allKeys.copy(recognitionBackend = Cloud, geminiPaidConfirmed = false)
        assertTrue(readiness(selected).none { it })
        assertFalse(RecognitionReadiness(Cloud, ModelLoadPhase.Ready).ready)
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
            for (requested in RecognitionBackend.entries.filter { it.isCloud && it != selected }) {
                assertThrows(IllegalArgumentException::class.java) {
                    ChatRecognizerFactory.forSettings(allKeys.copy(recognitionBackend = selected), requested)
                }
            }
        }
    }
}
