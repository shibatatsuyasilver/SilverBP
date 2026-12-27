package com.silverbp.android.coach.voice

import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.core.Source
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.exercise.ExerciseSource
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.exercise.uniqueTrainingSessions
import com.silverbp.android.training.StrengthVolumeCalculator
import com.silverbp.android.training.TrainingSafetyPolicy.validRestingReading
import com.silverbp.android.training.countsForAdherence
import java.time.Clock
import java.time.LocalDate
import java.util.Locale

/** The reviewed text is the entire attachment. No record, member ID or free text is retained. */
internal class VoiceContext(val exercise: String? = null, val bloodPressure: String? = null) {
    val summary = listOfNotNull(exercise, bloodPressure).joinToString("\n")
    val categories = buildSet {
        if (exercise != null) add(HealthCategory.Exercise)
        if (bloodPressure != null) add(HealthCategory.BloodPressure)
    }

    override fun toString() = "VoiceContext(redacted)"
}

internal class VoiceContextBuilder(
    private val queries: VoiceReadQueries = VoiceReadQueries(),
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    suspend fun build(
        ownerId: String,
        policy: HealthContextPolicy,
        selected: Set<HealthCategory>,
    ): VoiceContext {
        val allowed = policy.enabledCategories.intersect(selected)
        val exercise = HealthCategory.Exercise in allowed
        val pressure = HealthCategory.BloodPressure in allowed
        if (!exercise && !pressure) return VoiceContext()
        check(ownerId.isNotBlank() && queries.currentOwner() == ownerId)

        val now = clock.instant()
        val today = now.atZone(clock.zone).toLocalDate()
        val first = today.minusDays(6)
        val range = first.atStartOfDay(clock.zone).toInstant().toEpochMilli()..now.toEpochMilli()
        val context = VoiceContext(
            exercise = if (exercise) exerciseSummary(ownerId, range, first, today) else null,
            bloodPressure = if (pressure) pressureSummary(ownerId, range) else null,
        )
        check(queries.currentOwner() == ownerId)
        return context
    }

    private suspend fun pressureSummary(owner: String, range: LongRange): String? {
        val readings = queries.readings(owner, range).filter {
            it.memberId == owner && it.timestamp in range &&
                (it.source == Source.Manual.raw || it.source == Source.CameraGemma.raw)
        }.mapNotNull { runCatching { it.toDomain() }.getOrNull() }
            .filter { it.validRestingReading() }
        if (readings.isEmpty()) return null
        val systolic = readings.map { it.systolic }.average().formatted()
        val diastolic = readings.map { it.diastolic }.average().formatted()
        return "近 7 天血壓共 ${readings.size} 筆，平均收縮壓 $systolic、舒張壓 $diastolic 毫米汞柱。"
    }

    private suspend fun exerciseSummary(owner: String, range: LongRange, first: LocalDate, today: LocalDate): String? {
        // These two tables only store the owner's workouts. hcRecordId marks mirroring to
        // Health Connect, so use the original source to distinguish local records from imports.
        val cardio = queries.cardio(range).filter {
            it.startedAt in range && it.endedAt <= range.last && it.source in localSources
        }.mapNotNull { runCatching { it.toDomain() }.getOrNull() }
            .uniqueTrainingSessions().sumOf { it.trainingMillis }
        val sets = queries.strength(range).filter {
            it.session.startedAt in range && it.session.endedAt in (it.session.startedAt + 1)..range.last
        }.sumOf { workout ->
            workout.sets.count { StrengthVolumeCalculator.effective(it.toDomain()) }
        }
        val due = queries.tasks(owner, first, today).distinctBy { it.taskId }.filter {
            it.countsForAdherence && it.effectiveDate in first.toString()..today.toString()
        }
        val fields = buildList {
            if (cardio > 0) add("有氧運動 ${(cardio / 60_000.0).formatted()} 分鐘")
            if (sets > 0) add("有效重訓 $sets 組")
            if (due.isNotEmpty()) add("到期訓練 ${due.size} 次，已完成 ${due.count { it.statusRaw == "completed" }} 次")
        }
        return fields.takeIf { it.isNotEmpty() }?.joinToString("，", prefix = "近 7 天", postfix = "。")
    }

    private fun Double.formatted() = String.format(Locale.ROOT, "%.1f", this).removeSuffix(".0")

    private companion object {
        val localSources = setOf(
            ExerciseSource.Gps.raw, ExerciseSource.Pedometer.raw, ExerciseSource.Manual.raw, ExerciseSource.Ocr.raw,
        )
    }
}
