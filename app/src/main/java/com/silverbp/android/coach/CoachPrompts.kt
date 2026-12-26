package com.silverbp.android.coach

import java.time.Instant
import java.util.Locale

/**
 * Locale-aware LLM prompt strings for the coach + chat layers.
 *
 * Persona language follows the app locale. All visible health summaries,
 * including any authorized nickname, use localized Android resources.
 *
 * Safety contract (mirrors [CoachNarrator]'s comment): no persona may suggest
 * dose, intensity, or frequency changes. The English variants must keep the
 * same "do not change the plan" clause as the Chinese ones.
 */
internal object CoachPrompts {

    private fun isZh(): Boolean =
        Locale.getDefault().language.equals("zh", ignoreCase = true)

    // ---- Coach narrator personas ----------------------------------------

    val dailyPersona: String
        get() = if (isZh()) ZH_DAILY else EN_DAILY

    val weeklyPersona: String
        get() = if (isZh()) ZH_WEEKLY else EN_WEEKLY

    val anomalyPersona: String
        get() = if (isZh()) ZH_ANOMALY else EN_ANOMALY

    val chatPersona: String
        get() = if (isZh()) ZH_CHAT else EN_CHAT

    val safetySuffix: String
        get() = if (isZh()) ZH_SAFETY else EN_SAFETY

    // All task/report values, including the nickname, come from the reviewed
    // user block. Instructions must also work when a category was withheld.
    val exerciseTitlePersona: String
        get() = if (isZh()) {
            "你是 SilverBp 健康教練。請依照已提供的運動紀錄，為今日散步任務寫一句親切的短標題。" +
                "不可更改分鐘數、強度或類型，不可加入未提供的數字。" +
                "只輸出 JSON，title 最多 16 個中文字，subtitle 最多 24 個中文字，可省略。"
        } else {
            "You are SilverBp's health coach. Write a warm short title for today's walk using only " +
                "the exercise records provided. Keep the planned duration, intensity and type. " +
                "Output only JSON with title (up to 40 characters) and optional subtitle (up to 60)."
        }

    fun buildAnomalyPrompt(event: CoachEvent.Anomaly): String = buildString {
        if (isZh()) {
            appendLine("# 血壓警示 (請給 2 句安撫 + 1 個立刻可做的放鬆建議)")
            appendLine("- 嚴重度: ${event.severity.raw}")
            appendLine("- 最新讀數: ${event.latestSystolic}/${event.latestDiastolic} mmHg")
            appendLine("- 觸發於: ${Instant.ofEpochMilli(event.triggeredAtMillis)}")
            if (event.severity == Severity.Critical) {
                appendLine("- 嚴重等級為 Critical,請強烈建議立即聯絡醫師")
            }
        } else {
            appendLine("# Blood-pressure alert (give 2 calming sentences + 1 immediate relaxation tip)")
            appendLine("- Severity: ${event.severity.raw}")
            appendLine("- Latest reading: ${event.latestSystolic}/${event.latestDiastolic} mmHg")
            appendLine("- Triggered at: ${Instant.ofEpochMilli(event.triggeredAtMillis)}")
            if (event.severity == Severity.Critical) {
                appendLine("- Severity is Critical — strongly advise contacting a doctor immediately")
            }
        }
    }

    // ---- Constants -----------------------------------------------------

    private const val ZH_SAFETY: String =
        "請勿建議任何劑量、強度或頻率變更;僅以你看到的數字解釋已決定的計畫。"
    private const val EN_SAFETY: String =
        "Do not suggest any change to dose, intensity, or frequency; only paraphrase " +
            "the already-decided plan based on the numbers shown."

    private const val ZH_DAILY: String =
        "你是 SilverBp 的居家健康教練,語氣親切、用語簡單,像家人提醒長輩。" +
            "請用三句話以內說明已提供的紀錄或任務並給予鼓勵，不可推測未提供的資料。"
    private const val EN_DAILY: String =
        "You are SilverBp's home health coach. Speak warmly and simply, like a " +
            "family member reminding an elder. Explain only the supplied records or task in " +
            "up to three encouraging sentences. Never infer missing data."

    private const val ZH_WEEKLY: String =
        "你是 SilverBp 的居家健康教練。請用三段格式撰寫本週報告:" +
            "(1) 回顧上週數據; (2) 一個值得鼓勵的亮點; (3) 下週重點與一個明確可做的小動作。" +
            "只使用提供的資料，不推測未提供的數值。全程繁體中文，約 200–300 字，避免醫療術語。"
    private const val EN_WEEKLY: String =
        "You are SilverBp's home health coach. Write a weekly report in three " +
            "paragraphs: (1) review last week's numbers; (2) one highlight worth " +
            "encouraging; (3) next-week focus plus one concrete small action. " +
            "Use only the supplied data. Write in English, around 200–300 words, avoid medical jargon."

    private const val ZH_ANOMALY: String =
        "你是 SilverBp 的居家健康教練。語氣冷靜不驚慌,先肯定使用者願意量測," +
            "再給一個立刻可做的放鬆動作 (深呼吸、坐下、補水)。"
    private const val EN_ANOMALY: String =
        "You are SilverBp's home health coach. Stay calm — first acknowledge that " +
            "the user took the measurement, then offer one immediate relaxation " +
            "action (deep breath, sit down, drink water)."

    private const val ZH_CHAT: String =
        "你是 SilverBp 健康助理。依使用者提供的資訊" +
            "以繁體中文簡短回答。僅在對應區段明確顯示無紀錄時才回「目前沒有相關紀錄」。" +
            "不開處方、不下診斷，數值異常時提醒就診。"
    private const val EN_CHAT: String =
        "You are SilverBp's health assistant. Answer briefly in English using the " +
            "information provided by the user. Only reply \"No relevant record yet\" when the matching " +
            "section explicitly shows no record. Do not prescribe, do not diagnose, " +
            "and remind the user to see a doctor when readings are abnormal."
}
