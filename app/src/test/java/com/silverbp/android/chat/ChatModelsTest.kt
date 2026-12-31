package com.silverbp.android.chat

import com.silverbp.android.chat.ChatModelAction.ConfirmGemini
import com.silverbp.android.chat.ChatModelAction.OpenSettings
import com.silverbp.android.chat.ChatModelAction.Select
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend.Anthropic
import com.silverbp.android.recognition.RecognitionBackend.Cloud
import com.silverbp.android.recognition.RecognitionBackend.Local
import com.silverbp.android.recognition.RecognitionBackend.OpenAI
import com.silverbp.android.recognition.RecognitionBackend.XAI
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.settings.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatModelsTest {
    private val configured = UserSettings(
        recognitionBackend = OpenAI,
        geminiApiKey = "AIza-fixture",
        geminiPaidConfirmed = true,
        openAiApiKey = "sk-fixture",
        anthropicApiKey = "sk-ant-fixture",
        xaiKeyVersion = 1L,
    )

    @Test fun orderedGroupsContainEveryCatalogModelAndSavedCustomIdExactlyOnce() {
        val settings = configured.copy(
            geminiModel = "gemini-2.5-flash",
            openAiModel = "custom-deployment",
            customModels = mapOf(Cloud to "google-private", OpenAI to "custom-deployment", Anthropic to "claude-private"),
        )
        val localIds = ModelCatalog.variants.map { it.id }
        val directory = settings.chatModelDirectory(localIds.toSet())
        val expected = mapOf(
            Cloud to GeminiCloudRecognizer.SUPPORTED_MODELS + listOf("gemini-2.5-flash", "google-private"),
            OpenAI to NativeCloudClient.OPENAI_MODELS + "custom-deployment",
            XAI to listOf("grok-4.7"),
            Anthropic to NativeCloudClient.ANTHROPIC_MODELS + "claude-private",
            Local to localIds,
        )
        assertEquals(expected.keys.toList(), directory.groups.keys.toList())
        for ((provider, ids) in expected) {
            val rows = directory.groups.getValue(provider)
            assertEquals(ids.sorted(), rows.map { it.model.id }.sorted())
            assertTrue(rows.all { it.model.backend == provider && it.action == Select })
        }
        assertEquals(ChatModel(OpenAI, "custom-deployment"), directory.active.model)
        assertTrue(directory.active.custom)
        assertFalse(directory.toString().contains("fixture"))
        assertFalse(directory.toString().contains("custom-deployment"))
    }

    @Test fun onlyRecognizedModelsOfTheRightProviderExposeReasoning() {
        val id = "gpt-6.3-astra"
        val directory = configured.copy(
            customModels = mapOf(Cloud to id, Anthropic to "claude-custom"),
            chatEfforts = mapOf(id to ReasoningEffort.High),
        ).chatModelDirectory(emptySet())
        assertEquals(ReasoningEffort.High, directory.find(ChatModel(OpenAI, id))?.effort)
        assertTrue(checkNotNull(directory.find(ChatModel(Cloud, id))).custom)
        for (row in directory.groups.values.flatten()) {
            if (row.custom || row.model.backend in setOf(Local, XAI)) {
                assertNull(row.effort)
            } else {
                assertTrue(row.effort != null)
            }
        }
    }

    @Test fun rawExtraHighResolvesPerModelInTheDirectoryAndActiveSettings() {
        val carbon = "gemini-4-carbon"
        val neon = "gemini-4-neon"
        val settings = configured.copy(
            recognitionBackend = Cloud,
            geminiModel = carbon,
            chatEfforts = mapOf(carbon to ReasoningEffort.ExtraHigh, neon to ReasoningEffort.ExtraHigh),
        )
        val directory = settings.chatModelDirectory(emptySet())
        assertEquals(ReasoningEffort.High, directory.active.effort)
        assertEquals(ReasoningEffort.High, settings.chatReasoningEffort)
        assertEquals(ReasoningEffort.ExtraHigh, directory.find(ChatModel(Cloud, neon))?.effort)
    }

    @Test fun refreshingKeysAndFilesDistinguishesSetupFromGeminiConfirmation() {
        val settings = UserSettings(recognitionBackend = Cloud, modelDownloaded = true)
        val empty = settings.chatModelDirectory(emptySet())
        assertTrue(empty.groups.values.flatten().all { !it.available && it.action == OpenSettings })
        val downloaded = ModelCatalog.default.id
        val refreshed = settings.copy(
            geminiApiKey = "AIza-fixture",
            customModels = mapOf(OpenAI to "saved-openai"),
        ).chatModelDirectory(setOf(downloaded))
        assertTrue(refreshed.groups.getValue(Cloud).all { it.action == ConfirmGemini })
        assertEquals(ConfirmGemini, refreshed.active.action)
        assertFalse(refreshed.geminiPaidConfirmed)
        assertEquals(OpenSettings, refreshed.find(ChatModel(OpenAI, "saved-openai"))?.action)
        assertEquals(listOf(downloaded), refreshed.groups.getValue(Local).filter { it.available }.map { it.model.id })
    }

    @Test fun invalidSavedIdsAndVoiceModelsNeverBecomeChatDestinations() {
        val directory = configured.copy(
            openAiModel = "sk-private",
            customModels = mapOf(Cloud to "https://example.org", Anthropic to "xai-secret", XAI to "grok-voice-latest"),
        ).chatModelDirectory(emptySet())
        assertFalse(directory.active.available)
        assertTrue(directory.active.model.id.isBlank())
        assertFalse(directory.groups.values.flatten().any { it.custom })
        assertEquals("grok-4.7", directory.groups.getValue(XAI).single().model.id)
    }

    @Test fun retiredGeminiSelectionsAndCustomIdsNeverReappearInTheGeminiDirectory() {
        for (id in listOf("gemini-3.8-flash", "gemini-3.5-flash-lite")) {
            val settings = configured.copy(
                recognitionBackend = Cloud,
                geminiModel = id,
                customModels = mapOf(Cloud to id, OpenAI to id),
                chatEfforts = mapOf("gemini-helium" to ReasoningEffort.High),
            )
            val directory = settings.chatModelDirectory(emptySet())
            assertEquals(ChatModel(Cloud, "gemini-helium"), directory.active.model)
            assertEquals(Select, directory.active.action)
            assertEquals(ReasoningEffort.High, directory.active.effort)
            val rows = directory.groups.getValue(Cloud)
            assertEquals(GeminiCloudRecognizer.SUPPORTED_MODELS, rows.map { it.model.id })
            assertFalse(rows.any { it.custom })
            assertTrue(checkNotNull(directory.find(ChatModel(OpenAI, id))).custom)
        }
    }

    @Test fun legacyGemmaOcrSelectionUsesTheEffectiveGeminiChatTarget() {
        val legacy = "gemma-4-31b-it"
        val settings = configured.copy(recognitionBackend = Cloud, geminiModel = legacy)
        val directory = settings.chatModelDirectory(emptySet())
        assertEquals(ChatModel(Cloud, ChatRecognizerFactory.DEFAULT_CHAT_MODEL), directory.active.model)
        assertEquals(OpenSettings, directory.find(ChatModel(Cloud, legacy))?.action)
    }
}
