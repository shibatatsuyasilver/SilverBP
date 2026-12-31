package com.silverbp.android.recognition

/** Each provider counts reasoning and the visible answer against one output limit. */
enum class ReasoningEffort(internal val wireValue: String, internal val tokenLimit: Int) {
    Low("low", 4096),
    Medium("medium", 8192),
    High("high", 16384),
    ExtraHigh("xhigh", 32768);

    internal fun normalizedFor(backend: RecognitionBackend, modelId: String): ReasoningEffort =
        if (this == ExtraHigh && !supportsExtraHigh(backend, modelId)) High else this
}

/** Keep custom IDs on their existing defaults. A similar name is no guarantee of API support. */
internal fun supportsReasoning(backend: RecognitionBackend, modelId: String): Boolean = when (backend) {
    RecognitionBackend.Cloud -> modelId in GeminiCloudRecognizer.SUPPORTED_MODELS
    RecognitionBackend.OpenAI -> modelId in NativeCloudClient.OPENAI_MODELS
    RecognitionBackend.Anthropic -> modelId in NativeCloudClient.ANTHROPIC_MODELS
    RecognitionBackend.XAI, RecognitionBackend.Local, RecognitionBackend.AICore -> false
}

internal fun supportsExtraHigh(backend: RecognitionBackend, modelId: String): Boolean =
    if (backend == RecognitionBackend.Cloud) modelId == "gemini-4-neon" || modelId == "gemini-helium"
    else supportsReasoning(backend, modelId)
