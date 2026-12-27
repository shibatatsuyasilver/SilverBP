package com.silverbp.android.settings

/** Device-local preferences only. No permission to send audio or health data is persisted. */
data class CoachVoiceSettings(val mode: VoiceMode = VoiceMode.Ara)

enum class VoiceMode(val raw: String, val label: String) {
    Ara("ara", "溫和陪伴 Ara"),
    Rex("rex", "硬派特訓 Rex"),
    Eve("eve", "數據分析 Eve"),
    Leo("leo", "慢速清晰 Leo");

    companion object {
        fun fromRaw(raw: String?): VoiceMode = entries.firstOrNull { it.raw == raw } ?: Ara
    }
}
