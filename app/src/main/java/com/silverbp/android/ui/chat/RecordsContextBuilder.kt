package com.silverbp.android.ui.chat

import com.silverbp.android.R
import com.silverbp.android.analytics.StatsEngine
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextSection
import com.silverbp.android.chat.HealthContextSource
import com.silverbp.android.coach.CoachPrompts
import com.silverbp.android.coach.MedicationProgress
import com.silverbp.android.core.BpCategory
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseClassifier
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.PartOfDay
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.db.DietCheckEntity
import com.silverbp.android.core.db.SleepLogEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.ui.components.classify
import com.silverbp.android.ui.exercise.labelResForKind
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Lazy owner-scoped reads. Exercise, sleep, diet checks and meals are inherently
 * owner-only. The other queries must never inherit the selected family member.
 */
internal class OwnerRecordQueries(
    val ownerId: suspend () -> String = { ServiceLocator.memberRepository.ownerId() },
    val nickname: suspend () -> String = { ServiceLocator.userSettings.flow.first().userNickname },
    val displayName: suspend () -> String = { ServiceLocator.memberRepository.owner().displayName },
    val bp: suspend (String, Instant, Instant) -> List<BpReading> = { owner, from, to ->
        val repo = ServiceLocator.bpRepository
        repo.observeRange(owner, from, to).first().ifEmpty { listOfNotNull(repo.observeLatest(owner).first()) }
    },
    val glucose: suspend (String, Instant, Instant) -> List<GlucoseReading> = { owner, from, to ->
        ServiceLocator.glucoseRepository.observeRange(owner, from, to).first()
    },
    val weight: suspend (String, Instant, Instant) -> List<WeightReading> = { owner, from, to ->
        val repo = ServiceLocator.weightRepository
        repo.observeRange(owner, from, to).first().ifEmpty { listOfNotNull(repo.observeLatest(owner).first()) }
    },
    val exercise: suspend (Instant, Instant) -> List<ExerciseSession> = { from, to ->
        ServiceLocator.exerciseRepository.observeRange(from, to).first()
    },
    val sleep: suspend (Long, Long) -> List<SleepLogEntity> = { from, to ->
        ServiceLocator.coachRepository.sleepRange(from, to)
    },
    val diet: suspend (Long, Long) -> List<DietCheckEntity> = { from, to ->
        ServiceLocator.coachRepository.dietRange(from, to)
    },
    val meals: suspend (Instant, Instant) -> List<FoodLog> = { from, to ->
        ServiceLocator.nutritionRepository.rangeOnce(from, to)
    },
    val medication: suspend (String, Instant, ZoneId) -> MedicationProgress = { owner, now, zone ->
        ServiceLocator.coachRepository.medicationProgress(owner, now, zone)
    },
)

/**
 * The preview is the attachment. Each section owns all of its data, including
 * notes. Cross-category profile data, plans and achievements are never appended.
 */
class RecordsContextBuilder internal constructor(
    private val records: OwnerRecordQueries,
    private val string: (Int) -> String,
    private val clock: Clock = Clock.systemDefaultZone(),
) : HealthContextSource {
    constructor() : this(OwnerRecordQueries(), { ServiceLocator.context.getString(it) })

    override suspend fun build(policy: HealthContextPolicy, backend: RecognitionBackend): HealthContextPreview {
        val enabled = policy.enabledCategories
        if (enabled.isEmpty()) return HealthContextPreview(policy, backend)

        val owner = records.ownerId()
        val now = clock.instant()
        val week = now.minus(7, ChronoUnit.DAYS)
        val month = now.minus(30, ChronoUnit.DAYS)
        // Day-keyed sleep and diet logs use local midnight, including on DST changes.
        val firstDate = now.atZone(clock.zone).toLocalDate().minusDays(6).atStartOfDay(clock.zone).toInstant()
        val includeNotes = policy.includeNotes && enabled.any {
            it != HealthCategory.Sleep && it != HealthCategory.Medication
        }
        val nickname = if (policy.includeIdentifiers || includeNotes) records.nickname() else ""
        val notes = when {
            !includeNotes -> Notes(null)
            policy.includeIdentifiers -> Notes(emptyList())
            else -> Notes(listOf(nickname, records.displayName()).filter { it.isNotBlank() })
        }
        val sections = HealthCategory.entries.filter { it in enabled }.map { category ->
            when (category) {
                HealthCategory.BloodPressure -> bp(records.bp(owner, month, now), month, week, notes)
                HealthCategory.Glucose -> glucose(records.glucose(owner, week, now), notes)
                HealthCategory.Weight -> weight(records.weight(owner, week, now), week, notes)
                HealthCategory.Exercise -> exercise(records.exercise(week, now), notes)
                HealthCategory.Sleep -> sleep(records.sleep(firstDate.toEpochMilli(), now.toEpochMilli()))
                HealthCategory.Diet -> diet(
                    records.diet(firstDate.toEpochMilli(), now.toEpochMilli()),
                    records.meals(firstDate, now),
                    notes,
                )
                HealthCategory.Medication -> medication(records.medication(owner, now, clock.zone))
            }
        }
        return HealthContextPreview(
            policy = policy,
            backend = backend,
            sections = sections,
            identifier = nickname.trim().takeIf { policy.includeIdentifiers && it.isNotBlank() }
                ?.let { string(R.string.f06_records_nickname).format(it) },
        )
    }

    private fun bp(rows: List<BpReading>, month: Instant, week: Instant, notes: Notes): HealthContextSection =
        section(HealthCategory.BloodPressure, rows.size, R.string.f06_records_bp) {
            val latest = rows.maxBy { it.timestamp }
            val category = when (classify(latest.systolic, latest.diastolic)) {
                BpCategory.Normal -> R.string.pdf_chart_cat_normal
                BpCategory.Elevated -> R.string.pdf_chart_cat_elevated
                BpCategory.Stage1 -> R.string.pdf_chart_cat_stage1
                BpCategory.Stage2 -> R.string.pdf_chart_cat_stage2
                BpCategory.HypertensiveCrisis -> R.string.pdf_chart_cat_crisis
                BpCategory.Hypotension -> R.string.pdf_chart_cat_hypotension
            }
            appendLine(
                string(R.string.f06_records_bp_latest).format(
                    timestamp.format(latest.timestamp), latest.systolic, latest.diastolic,
                    string(category), latest.pulse?.let { string(R.string.f06_records_pulse).format(it) }.orEmpty(),
                ),
            )
            notes.line(latest.note)?.let { appendLine(it) }
            // If the only reading is older than the window, show just its dated value.
            if (latest.timestamp < month) return@section
            appendLine(string(R.string.f06_records_bp_stats))
            val recent = rows.filter { it.timestamp >= week }
            if (recent.isEmpty()) {
                appendLine(string(R.string.f06_records_empty_week))
            } else {
                val sys = recent.map { it.systolic.toDouble() }
                val dia = recent.map { it.diastolic.toDouble() }
                appendLine(
                    string(R.string.f06_records_bp_week).format(
                        recent.size, StatsEngine.mean(sys), StatsEngine.standardDeviation(sys),
                        StatsEngine.mean(dia), StatsEngine.standardDeviation(dia),
                    ),
                )
            }
            val morning = rows.filter { it.partOfDay == PartOfDay.Morning }.map { it.systolic.toDouble() }
            val evening = rows.filter { it.partOfDay == PartOfDay.Evening }.map { it.systolic.toDouble() }
            StatsEngine.morningSurge(morning, evening)?.let {
                appendLine(string(R.string.f06_records_bp_surge).format(it, morning.size, evening.size))
            }
            appendLine(string(R.string.f06_records_bp_month).format(rows.size))
        }

    private fun glucose(rows: List<GlucoseReading>, notes: Notes): HealthContextSection =
        section(HealthCategory.Glucose, rows.size, R.string.f06_records_glucose) {
            val latest = rows.maxBy { it.timestamp }
            appendLine(string(R.string.f06_records_glucose_latest).format(rows.size, latest.valueMgdl))
            val fasting = rows.filter {
                it.measureContext == MeasureContext.Fasting || it.measureContext == MeasureContext.BeforeMeal
            }
            val postMeal = rows.filter { it.measureContext == MeasureContext.AfterMeal }
            if (fasting.isNotEmpty()) {
                appendLine(string(R.string.f06_records_fasting).format(fasting.map { it.valueMgdl }.average(), fasting.size))
            }
            if (postMeal.isNotEmpty()) {
                appendLine(string(R.string.f06_records_after_meal).format(postMeal.map { it.valueMgdl }.average(), postMeal.size))
            }
            val classifier = GlucoseClassifier()
            val low = rows.count { classifier.classify(it.valueMgdl, it.measureContext).isHypoglycemic }
            if (low > 0) appendLine(string(R.string.f06_records_low).format(low))
            notes.line(latest.note)?.let { appendLine(it) }
        }

    private fun weight(rows: List<WeightReading>, week: Instant, notes: Notes): HealthContextSection =
        section(HealthCategory.Weight, rows.size, R.string.f06_records_weight) {
            val latest = rows.maxBy { it.timestamp }
            appendLine(string(R.string.f06_records_weight_latest).format(timestamp.format(latest.timestamp), latest.valueKg))
            if (latest.timestamp >= week) {
                appendLine(string(R.string.f06_records_weight_average).format(rows.map { it.valueKg }.average(), rows.size))
            }
            notes.line(latest.note)?.let { appendLine(it) }
        }

    private fun exercise(rows: List<ExerciseSession>, notes: Notes): HealthContextSection =
        section(HealthCategory.Exercise, rows.size, R.string.f06_records_exercise) {
            appendLine(string(R.string.f06_records_exercise_count).format(rows.size))
            // Match CoachEngine.computeWeeklyReport's per-session rounding.
            val activeMinutes = rows.sumOf { it.activeDurationMillis / 60_000 }
            appendLine(string(R.string.f06_records_exercise_minutes).format(activeMinutes))
            val latest = rows.sortedByDescending { it.startedAt }.take(7)
            for (session in latest) {
                val pace = session.averagePaceSecPerKm?.let { string(R.string.f06_records_session_pace).format(it / 60.0) }
                val steps = session.stepCount?.let { string(R.string.f06_records_session_steps).format(it) }
                appendLine(
                    string(R.string.f06_records_session).format(
                        timestamp.format(session.startedAt), string(labelResForKind(session.kind)),
                        session.distanceMeters / 1000.0, session.activeDurationMillis / 60_000,
                        pace.orEmpty(), steps.orEmpty(),
                    ),
                )
            }
            notes.line(latest.first().note)?.let { appendLine(it) }
        }

    private fun sleep(rows: List<SleepLogEntity>): HealthContextSection =
        section(HealthCategory.Sleep, rows.size, R.string.f06_records_sleep) {
            val meanHours = rows.map { it.durationMin }.average() / 60.0
            appendLine(string(R.string.f06_records_sleep_mean).format(meanHours, rows.size))
        }

    private fun diet(rows: List<DietCheckEntity>, meals: List<FoodLog>, notes: Notes): HealthContextSection =
        section(HealthCategory.Diet, rows.size + meals.size, R.string.f06_records_diet) {
            if (rows.isNotEmpty()) {
                appendLine(
                    string(R.string.f06_records_diet_sodium).format(
                        rows.count { it.sodiumLevelRaw == "low" },
                        rows.count { it.sodiumLevelRaw == "mid" },
                        rows.count { it.sodiumLevelRaw == "high" },
                    ),
                )
                appendLine(string(R.string.f06_records_diet_veg).format(rows.map { it.vegServings }.average()))
            }
            if (meals.isNotEmpty()) {
                appendLine(string(R.string.f06_records_meals).format(meals.size))
                notes.line(meals.maxBy { it.timestamp }.note)?.let { appendLine(it) }
            }
        }

    private fun medication(progress: MedicationProgress): HealthContextSection =
        section(HealthCategory.Medication, progress.scheduled, R.string.f06_records_medication) {
            appendLine(string(R.string.f06_records_doses).format(progress.taken, progress.scheduled))
            appendLine(string(R.string.f06_records_adherence).format((progress.ratio * 100).toInt()))
        }

    private fun section(
        category: HealthCategory,
        count: Int,
        title: Int,
        body: StringBuilder.() -> Unit,
    ): HealthContextSection {
        val text = buildString {
            appendLine(string(title))
            if (count > 0) {
                body()
            } else {
                val allTime = category == HealthCategory.BloodPressure || category == HealthCategory.Weight
                appendLine(string(if (allTime) R.string.f06_records_empty else R.string.f06_records_empty_week))
            }
        }
        return HealthContextSection(category, count, text.trimEnd())
    }

    /** At most one short note per category. Never copy other free-text fields. */
    private inner class Notes(private val excludedNames: List<String>?) {
        fun line(raw: String): String? {
            if (excludedNames == null || raw.isBlank()) return null
            val cleaned = excludedNames.fold(raw) { text, name -> text.replace(name, "…", ignoreCase = true) }
            val singleLine = cleaned.trim().replace(Regex("\\s+"), " ")
            val length = singleLine.codePointCount(0, singleLine.length).coerceAtMost(120)
            val excerpt = singleLine.substring(0, singleLine.offsetByCodePoints(0, length))
            return string(R.string.f06_records_note).format(excerpt)
        }
    }

    private val timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(clock.zone)
}

val CHAT_SYSTEM_PERSONA: String
    get() = CoachPrompts.chatPersona
