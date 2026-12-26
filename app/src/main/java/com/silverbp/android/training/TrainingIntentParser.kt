package com.silverbp.android.training

import java.text.Normalizer
import java.time.LocalDate
import kotlinx.serialization.Serializable

/** ISO weekdays for this week only. A time limit can only reduce the saved budget. */
@Serializable
data class TrainingIntent(
    val availableDays: List<Int> = emptyList(),
    val maxSessionMinutes: Int? = null,
    val gentle: Boolean = false,
    val action: String = "plan",
    val fromDay: Int? = null,
    val toDay: Int? = null,
)

object TrainingIntentParser {
    private val keywords = linkedMapOf(
        "only" to """\bonly\b|只有|僅有|只能|限定|僅限""",
        "except" to """\b(?:except|unavailable|can't|cannot|not)\b|除了|沒空|無法|不能|不行""",
        "max" to """\b(?:maximum|max|at most|up to)\b|最多|至多|不超過""",
        "gentle" to """\b(?:gentle|lighter|light|easy|easier|deload)\b|輕鬆|輕量|溫和|減量|減輕""",
        "skip" to """\b(?:skip|cancel|rest)\b|跳過|略過|取消|休息""",
        "swap" to """\b(?:swap|move|switch|reschedule)\b|對調|調換|交換|挪|移|改到|改至|換到""",
        "to" to """\bto\b|到|至""",
        "today" to """\btoday\b|今天|今日""",
        "tomorrow" to """\btomorrow\b|明天|明日""",
        "weekend" to """\bweekends?\b|週末|周末""",
        "weekday" to """\bweekdays?\b|平日""",
        "day1" to """\bmon(?:day)?\b""",
        "day2" to """\btue(?:s(?:day)?)?\b""",
        "day3" to """\bwed(?:nesday)?\b""",
        "day4" to """\bthu(?:rs?(?:day)?)?\b""",
        "day5" to """\bfri(?:day)?\b""",
        "day6" to """\bsat(?:urday)?\b""",
        "day7" to """\bsun(?:day)?\b""",
        "zhDay" to """(?:星期|禮拜|週|周|(?<=只有)|(?<=只能)|(?<=僅有)|(?<=僅限)|(?<=[、,/與和]))\s*[一二三四五六日天]""",
        "minutes" to """[0-9]+\s*(?:min(?:ute)?s?\b|分鐘|分)""",
    )
    private val lexeme = Regex(keywords.values.joinToString("|") { "($it)" })
    private val invalid = Regex(
        """\bnext week\b|下(?:一)?(?:星期|禮拜|週|周)|[./-]\s*[0-9]+\s*(?:min|分)|\b(?:hours?|hrs?)\b|小時""",
    )
    // This entry point cannot assess symptoms or interpret a reading as a time constraint.
    private val medical = Regex(
        """\b(?:bp|blood pressure|systolic|diastolic|mm\s*hg|chest pain|dizzy)\b|血壓|收縮壓|舒張壓|胸痛|頭暈|[0-9]{2,3}\s*/\s*[0-9]{2,3}""",
    )
    private val chineseMinutes = Regex("""([一二三四五六七八九]?)十([一二三四五六七八九]?)(?=\s*分)""")

    private fun duration(match: MatchResult): String {
        fun digit(i: Int, fallback: Int) = match.groupValues[i].firstOrNull()?.let { "一二三四五六七八九".indexOf(it) + 1 }
            ?: fallback
        return (10 * digit(1, 1) + digit(2, 0)).toString()
    }

    /** Only emit vocabulary symbols and validated limits. Never forward unmatched words or numbers. */
    fun tokens(text: String, today: LocalDate): List<String> {
        if (text.length !in 1..512) return emptyList()
        val input = chineseMinutes.replace(Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(), ::duration)
        if (invalid.containsMatchIn(input) || medical.containsMatchIn(input)) return emptyList()
        val result = mutableListOf<String>()
        for (match in lexeme.findAll(input)) {
            val group = (1 until match.groups.size).first { match.groups[it] != null }
            when (val token = keywords.keys.elementAt(group - 1)) {
                "minutes" -> {
                    val minutes = match.value.takeWhile(Char::isDigit).toIntOrNull() ?: return emptyList()
                    if (minutes !in 5..1440) return emptyList()
                    result += "${minutes}min"
                }
                "zhDay" -> result += "day${minOf(7, "一二三四五六日天".indexOf(match.value.last()) + 1)}"
                "today" -> result += "day${today.dayOfWeek.value}"
                "tomorrow" -> {
                    if (today.dayOfWeek.value == 7) return emptyList()
                    result += "day${today.dayOfWeek.value + 1}"
                }
                "weekday" -> result += (1..5).map { "day$it" }
                "weekend" -> result += listOf("day6", "day7")
                "swap" -> {
                    result += token
                    if (match.value.endsWith("到") || match.value.endsWith("至")) result += "to"
                }
                else -> result += token
            }
        }
        return result.takeIf { it.size <= 32 }.orEmpty()
    }

    fun parse(text: String, today: LocalDate): TrainingIntent? = interpret(tokens(text, today))

    fun validate(intent: TrainingIntent): TrainingIntent? = with(intent) {
        if (maxSessionMinutes != null && maxSessionMinutes !in 5..1440) return null
        if (availableDays.size > 7 || availableDays.distinct().size != availableDays.size ||
            (availableDays + listOfNotNull(fromDay, toDay)).any { it !in 1..7 }
        ) return null
        when (action) {
            "plan" -> if (fromDay != null || toDay != null ||
                (availableDays.isEmpty() && maxSessionMinutes == null && !gentle)
            ) return null
            "skip", "swap" -> if (availableDays.isNotEmpty() || maxSessionMinutes != null || gentle ||
                (toDay != null && (action == "skip" || toDay == fromDay))
            ) return null
            else -> return null
        }
        copy(availableDays = availableDays.sorted())
    }

    /** A model cannot invent, relax or omit a constraint, or turn a request into a different action. */
    fun supported(intent: TrainingIntent, tokens: List<String>): Boolean {
        val valid = validate(intent) ?: return false
        val local = interpret(tokens) ?: return false
        if (valid == local) return true
        // A lone weekday in a swap without "to" can designate either end of the move.
        return local.action == "swap" && local.fromDay != null && local.toDay == null &&
            valid == local.copy(fromDay = null, toDay = local.fromDay)
    }

    private fun interpret(tokens: List<String>): TrainingIntent? {
        val days = tokens.filter { it.startsWith("day") }.map { it.drop(3).toIntOrNull() ?: return null }.distinct()
        val limits = tokens.filter { it.endsWith("min") }.map { it.dropLast(3).toIntOrNull() ?: return null }.distinct()
        if (days.any { it !in 1..7 }) return null
        if (limits.size > 1 || ("max" in tokens && limits.isEmpty())) return null
        val swap = "swap" in tokens
        val skip = "skip" in tokens
        if (swap && skip) return null
        if (swap || skip) {
            if ("except" in tokens || "gentle" in tokens || limits.isNotEmpty() ||
                days.size > (if (skip) 1 else 2)
            ) return null
            val targetOnly = swap && days.size == 1 && tokens.indexOf("to") in 0 until tokens.indexOf("day${days[0]}")
            return validate(TrainingIntent(
                action = if (swap) "swap" else "skip",
                fromDay = if (targetOnly) null else days.firstOrNull(),
                toDay = if (targetOnly) days.first() else days.getOrNull(1),
            ))
        }
        val available = if ("except" in tokens) {
            if (days.isEmpty() || days.size == 7 || "only" in tokens) return null
            (1..7).filterNot { it in days }
        } else days
        return validate(TrainingIntent(available, limits.firstOrNull(), "gentle" in tokens))
    }
}
