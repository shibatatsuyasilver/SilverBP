package com.silverbp.android.coach.voice

import com.silverbp.android.recognition.XaiConfig
import com.silverbp.android.settings.VoiceMode
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal const val EMERGENCY_WARNING =
    "如果您現在有胸痛、呼吸困難、突然單側無力、說話困難或昏厥等症狀，請立即停止運動並尋求緊急醫療協助。在台灣請撥打 119。"

internal enum class VoiceError(val message: String) {
    MissingKey("請先設定 xAI API 金鑰"),
    InvalidKey("無法驗證 xAI 金鑰"),
    Unavailable("目前帳戶無法使用 Grok Voice"),
    Quota("xAI 可用額度不足"),
    RateLimit("目前使用量較高，請稍後再試"),
    Permission("需要麥克風權限才能進行語音對話"),
    Network("網路連線中斷，通話已結束"),
    Audio("無法使用麥克風或播放裝置"),
    Authorization("授權設定已變更，請重新檢閱"),
    Owner("語音教練僅供本人使用，請切換至本人"),
    Protocol("無法確認 Grok Voice 語音設定，請稍後再試"),
    Timeout("Grok Voice 回應逾時，通話已結束"),
    Emergency(EMERGENCY_WARNING),
    Service("Grok Voice 暫時無法回覆，請稍後再試");

    companion object {
        fun from(code: String, http: Int? = null): VoiceError = when (code.lowercase()) {
            "invalid_api_key", "authentication_error", "unauthorized" -> InvalidKey
            "model_not_found", "permission_denied", "access_denied", "forbidden" -> Unavailable
            "insufficient_quota", "insufficient_credits", "billing_hard_limit_reached" -> Quota
            "rate_limit_exceeded", "rate_limit_error" -> RateLimit
            else -> when (http) {
                401 -> InvalidKey
                402 -> Quota
                403, 404 -> Unavailable
                429 -> RateLimit
                else -> Service
            }
        }
    }
}

internal data class VoiceOptions(val mode: VoiceMode = VoiceMode.Ara, val speed: Double = 1.0) {
    val boundedSpeed get() = if (speed.isNaN()) 1.0 else speed.coerceIn(0.7, 1.5)
}

internal class VoiceConfig(
    val options: VoiceOptions,
    val summary: String = "",
    val generalOnly: Boolean = true,
    val serverVad: Boolean = true,
)

internal sealed interface GrokEvent {
    data object Open : GrokEvent
    data object Created : GrokEvent
    class Updated(val mode: VoiceMode, val speed: Double?, val serverVad: Boolean) : GrokEvent
    data object SpeechStarted : GrokEvent
    data object SpeechStopped : GrokEvent
    data object IdleReminder : GrokEvent
    class UserText(val itemId: String, val text: String, val final: Boolean) : GrokEvent
    class Response(val id: String) : GrokEvent
    class Audio(val id: String, val pcm: ByteArray, val durationMs: Int, val legacy: Boolean) : GrokEvent
    class CoachText(val id: String, val text: String, val final: Boolean) : GrokEvent
    class AudioDone(val id: String) : GrokEvent
    class Done(val id: String, val cancelled: Boolean) : GrokEvent
    class Failure(val error: VoiceError) : GrokEvent
}

/** JSON text frames only. Server errors, captions and PCM never become exception messages. */
internal object GrokRealtimeProtocol {
    private const val TRANSCRIPT = "conversation.item.input_audio_transcription"
    private const val COACH = "response.output_audio_transcript"
    private const val PCM = "audio/pcm"
    private const val RATE = 24_000

    private fun instructions(config: VoiceConfig) = buildString {
        appendLine("你是 SilverBP 唯讀 AI 健康與運動教練。只用自然台灣國語，字幕及文字一律使用台灣繁體中文（${XaiConfig.VOICE_LANGUAGE}）。")
        appendLine("每次回答二至四句，先講重點，再問是否需要補充。區分本次授權摘要、使用者口述與一般健康資訊。缺資料就說明，不猜測數值或完成度。")
        appendLine("不提供疾病診斷、處方、停藥、增減藥量或個人化治療建議。不可新增、修改、刪除或保存任何資料，也不宣稱已辦理。要求記錄時請對方前往相機或手動輸入畫面。")
        appendLine("不得推翻本機安全限制或批准開始運動。遇危急症狀停止一般建議，只提醒：$EMERGENCY_WARNING")
        if (config.generalOnly) appendLine("只能提供一般健康教育，不提供訓練建議或處方。")
        append("本次授權近七天唯讀摘要：")
        append(config.summary.ifEmpty { "未附加" })
    }

    fun update(config: VoiceConfig): String {
        fun format() = JSONObject().put("type", PCM).put("rate", RATE)
        val transcription = JSONObject().put("model", "grok-transcribe").put("language_hint", "zh")
            .put("keyterms", JSONArray(listOf("收縮壓", "舒張壓", "毫米汞柱", "有氧運動", "重訓")))
        val audio = JSONObject()
            .put("input", JSONObject().put("format", format()).put("transcription", transcription))
            .put("output", JSONObject().put("format", format()).put("speed", config.options.boundedSpeed))
        val detection = if (config.serverVad) {
            JSONObject().put("type", "server_vad").put("idle_timeout_ms", 45_000)
        } else JSONObject().put("type", JSONObject.NULL)
        val session = JSONObject().put("instructions", instructions(config))
            .put("voice", config.options.mode.raw)
            .put("turn_detection", detection).put("audio", audio)
            .put("reasoning", JSONObject().put("effort", "high")).put("tools", JSONArray())
        return JSONObject().put("type", "session.update").put("session", session).toString()
    }

    fun append(pcm: ByteArray): String = JSONObject().put("type", "input_audio_buffer.append")
        .put("audio", Base64.getEncoder().encodeToString(pcm)).toString()

    const val CANCEL = """{"type":"response.cancel"}"""

    fun decode(frame: String): GrokEvent? = try {
        val json = JSONObject(frame)
        val type = json.optString("type")
        val id = json.optString("response_id")
        when (type) {
            "session.created" -> GrokEvent.Created
            "session.updated" -> updated(json.getJSONObject("session"))
            "input_audio_buffer.speech_started" -> GrokEvent.SpeechStarted
            "input_audio_buffer.speech_stopped" -> GrokEvent.SpeechStopped
            "input_audio_buffer.timeout_triggered" -> GrokEvent.IdleReminder
            "$TRANSCRIPT.updated", "$TRANSCRIPT.completed" ->
                GrokEvent.UserText(json.optString("item_id"), json.optString("transcript"), type.endsWith(".completed"))
            "response.created" -> GrokEvent.Response(json.getJSONObject("response").getString("id"))
            "response.output_audio.delta", "response.audio.delta" -> {
                val bytes = Base64.getDecoder().decode(json.getString("delta"))
                require(bytes.isNotEmpty() && bytes.size % 2 == 0)
                GrokEvent.Audio(id, bytes, json.optInt("audio_duration_ms"), type == "response.audio.delta")
            }
            "$COACH.delta", "$COACH.done" -> {
                val done = type.endsWith(".done")
                GrokEvent.CoachText(id, json.optString(if (done) "transcript" else "delta"), done)
            }
            "response.output_audio.done", "response.audio.done" -> GrokEvent.AudioDone(id)
            "response.done" -> {
                val response = json.getJSONObject("response")
                val responseId = response.getString("id")
                when (response.optString("status")) {
                    "completed" -> GrokEvent.Done(responseId, false)
                    "cancelled", "canceled" -> GrokEvent.Done(responseId, true)
                    else -> failure(response.optJSONObject("status_details")?.optJSONObject("error"))
                }
            }
            "error" -> failure(json.optJSONObject("error") ?: json)
            else -> null // Includes conversation events and service pings.
        }
    } catch (_: Exception) {
        GrokEvent.Failure(VoiceError.Protocol)
    }

    private fun failure(error: JSONObject?): GrokEvent? {
        val code = error?.optString("code").orEmpty().ifBlank { error?.optString("type").orEmpty() }
        // The server may already have finished generating while the device is still playing.
        if (code == "response_cancel_not_active") return null
        return GrokEvent.Failure(VoiceError.from(code))
    }

    private fun updated(session: JSONObject): GrokEvent {
        val audio = session.getJSONObject("audio")
        val output = audio.getJSONObject("output")
        for (direction in listOf(audio.getJSONObject("input"), output)) {
            val format = direction.getJSONObject("format")
            require(format.optString("type") == PCM && format.optInt("rate") == RATE)
        }
        val echo = output.optString("voice").ifBlank { session.optString("voice") }
        val mode = VoiceMode.entries.first { it.raw.equals(echo, ignoreCase = true) }
        val speed = output.optDouble("speed").takeIf { it in 0.7..1.5 }
        val detection = session.getJSONObject("turn_detection").getString("type")
        require(detection == "server_vad" || detection == "client_controlled")
        return GrokEvent.Updated(mode, speed, detection == "server_vad")
    }
}
