package com.silverbp.android.chat

import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.XaiConfig
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.recognition.supportsReasoning
import com.silverbp.android.settings.UserSettings

/** IDs are only unique within a provider. Never infer the destination from a custom ID. */
data class ChatModel(val backend: RecognitionBackend, val id: String) {
    override fun toString() = "ChatModel(backend=$backend)"
}

internal val assistantProviders = listOf(
    RecognitionBackend.Cloud, RecognitionBackend.OpenAI, RecognitionBackend.XAI,
    RecognitionBackend.Anthropic, RecognitionBackend.Local,
)

internal fun RecognitionBackend.catalogIds(): List<String> = when (this) {
    RecognitionBackend.Cloud -> GeminiCloudRecognizer.SUPPORTED_MODELS
    RecognitionBackend.OpenAI -> NativeCloudClient.OPENAI_MODELS
    RecognitionBackend.Anthropic -> NativeCloudClient.ANTHROPIC_MODELS
    RecognitionBackend.XAI -> listOf(XaiConfig.TEXT_MODEL)
    RecognitionBackend.Local -> ModelCatalog.variants.map { it.id }
    RecognitionBackend.AICore -> listOf("gemini-nano")
}

private fun UserSettings.savedId(backend: RecognitionBackend): String = when (backend) {
    RecognitionBackend.Cloud -> geminiModel
    RecognitionBackend.OpenAI -> openAiModel
    RecognitionBackend.Anthropic -> anthropicModel
    RecognitionBackend.XAI -> xaiModel
    RecognitionBackend.Local -> ModelCatalog.byId(selectedModelId).id
    RecognitionBackend.AICore -> backend.catalogIds().single()
}

internal val UserSettings.activeChatModel: ChatModel
    get() {
        val id = savedId(recognitionBackend)
        val effective = if (recognitionBackend == RecognitionBackend.Cloud) {
            ChatRecognizerFactory.geminiChatModel(id)
        } else id
        return ChatModel(recognitionBackend, effective)
    }

internal fun UserSettings.chatEffortFor(model: ChatModel): ReasoningEffort? {
    if (!supportsReasoning(model.backend, model.id)) return null
    return chatEfforts[model.id]?.normalizedFor(model.backend, model.id) ?: ReasoningEffort.Low
}

enum class ChatModelAction { Select, ConfirmGemini, OpenSettings }

data class ChatModelOption(
    val model: ChatModel,
    val action: ChatModelAction,
    val effort: ReasoningEffort?,
    val custom: Boolean = false,
) {
    val available get() = action != ChatModelAction.OpenSettings
}

/** Safe to expose to Compose. Never store the settings snapshot or any API key here. */
data class ChatModelDirectory(
    val groups: Map<RecognitionBackend, List<ChatModelOption>>,
    val active: ChatModelOption,
    val geminiPaidConfirmed: Boolean,
) {
    fun find(model: ChatModel) = groups[model.backend]?.find { it.model == model }
}

internal fun UserSettings.chatModelDirectory(downloaded: Set<String>): ChatModelDirectory {
    val active = activeChatModel
    fun option(model: ChatModel, custom: Boolean): ChatModelOption {
        val (backend, id) = model
        val available = when (backend) {
            RecognitionBackend.Cloud -> NativeCloudClient.isValidApiKey(geminiApiKey, backend) &&
                ChatRecognizerFactory.geminiChatModel(id) == id
            RecognitionBackend.OpenAI -> NativeCloudClient.isValidApiKey(openAiApiKey, backend)
            RecognitionBackend.Anthropic -> NativeCloudClient.isValidApiKey(anthropicApiKey, backend)
            RecognitionBackend.XAI -> xaiKeyConfigured
            RecognitionBackend.Local -> id in downloaded
            RecognitionBackend.AICore -> true
        }
        val action = when {
            !available -> ChatModelAction.OpenSettings
            backend == RecognitionBackend.Cloud && !geminiPaidConfirmed -> ChatModelAction.ConfirmGemini
            else -> ChatModelAction.Select
        }
        return ChatModelOption(model, action, chatEffortFor(model), custom)
    }

    val groups = assistantProviders.associateWith { backend ->
        val catalog = backend.catalogIds()
        val extras = listOfNotNull(savedId(backend), customModels[backend])
            .filter { backend.isCloud && backend != RecognitionBackend.XAI && NativeCloudClient.isValidModelId(it) }
            .map { if (backend == RecognitionBackend.Cloud) GeminiCloudRecognizer.migrateRetiredModel(it) else it }
        (catalog + extras).distinct().map { option(ChatModel(backend, it), it !in catalog) }
    }
    val selected = groups[active.backend]?.find { it.model == active }
        ?: if (active.backend == RecognitionBackend.AICore) option(active, false)
        else ChatModelOption(ChatModel(active.backend, ""), ChatModelAction.OpenSettings, null)
    return ChatModelDirectory(groups, selected, geminiPaidConfirmed)
}
