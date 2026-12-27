package com.silverbp.android.recognition

import android.graphics.Bitmap

/**
 * Common contract for any blood-pressure-monitor OCR pipeline.
 * Implementations:
 *  - [GemmaLocalRecognizer] — wraps [GemmaBpService] (LiteRT-LM on-device)
 *  - [GeminiCloudRecognizer] and [NativeCloudClient] — authenticated cloud APIs
 *
 * The choice of which to use is driven by [com.silverbp.android.settings.UserSettings.recognitionBackend]
 * via [RecognizerFactory].
 */
interface BpRecognizer {
    /** True iff [extract] is ready to be called (e.g. model loaded, or API key set). */
    fun isReady(): Boolean
    /** Run multimodal OCR on the given bitmap and return parsed reading. Throws [BpExtractionError] on failure. */
    suspend fun extract(bitmap: Bitmap): ExtractedReading
}

/**
 * User-selectable inference backend. Mirror the plain enum in [com.silverbp.android.settings.UserSettings].
 */
enum class RecognitionBackend(
    val raw: String,
    val isCloud: Boolean = false,
    val supportsImages: Boolean = true,
) {
    Local("local"),
    /** The original "cloud" setting always means Google Gemini. */
    Cloud("cloud", isCloud = true),
    OpenAI("openai", isCloud = true),
    Anthropic("anthropic", isCloud = true),
    XAI("xai", isCloud = true, supportsImages = false),

    /**
     * Gemini Nano via AICore (ML Kit GenAI Prompt API). Pixel 9/10 series only.
     * Different model bits than [Local]: AICore-managed Gemini Nano (Gemma-derived,
     * Tensor TPU-accelerated) instead of LiteRT-LM Gemma 4 E2B/E4B on GPU/CPU.
     */
    AICore("aicore");

    companion object {
        fun fromRaw(s: String): RecognitionBackend =
            entries.firstOrNull { it.raw == s } ?: Local
    }
}

/**
 * Power-user override for the LiteRT-LM vision encoder backend. [Auto] consults
 * [DeviceCapabilities.recommendedVisionBackend] and falls back GPU→CPU if init
 * throws; the explicit choices skip detection and disable the fallback.
 */
enum class VisionBackendOverride(val raw: String) {
    Auto("auto"),
    ForceGPU("force_gpu"),
    ForceCPU("force_cpu");

    companion object {
        fun fromRaw(s: String): VisionBackendOverride =
            entries.firstOrNull { it.raw == s } ?: Auto
    }
}
