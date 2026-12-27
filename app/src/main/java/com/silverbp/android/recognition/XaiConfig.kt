package com.silverbp.android.recognition

/** Voice metadata only. A text connection test never opens a realtime session. */
internal object XaiConfig {
    const val TEXT_MODEL = "grok-4.7"
    const val VOICE_MODEL = "grok-voice-latest"
    const val REALTIME_ENDPOINT = "wss://api.x.ai/v1/realtime"
    const val VOICE_LANGUAGE = "zh-TW"
}
