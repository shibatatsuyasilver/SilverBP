package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.exercise.uniqueTrainingSessions
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.StrengthWorkoutSession
import com.silverbp.android.strength.TemplateAdherenceCalculator
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit.DAYS

/** Pure local calculations. Sessions crossing midnight belong to the local date they began. */
object TrainingLoadCalculator {
    private data class Session(
        val date: LocalDate,
        val start: Long,
        val duration: Long,
        val feedback: TrainingFeedbackEntity?,
        val kind: ActivityKind? = null,
        val meters: Double = 0.0,
        val workout: StrengthWorkoutSession? = null,
    ) {
        val sets = workout?.items?.sumOf { it.second.count(StrengthVolumeCalculator::effective) } ?: 0
        val valid = duration > 0 && (kind != null || sets > 0)
        val rpe = feedback?.sessionRpe?.takeIf { it in 0..10 }
        val load = sessionLoad(duration, rpe)
        val tooHard = (feedback?.difficultyRaw ?: workout?.difficulty?.raw) == DifficultyFeedback.TooHard.raw
        val fatigue = fatigued(feedback?.fatigueLevel, feedback?.sorenessLevel)
        val pain = feedback?.discomfortReported == true || !feedback?.painNotes.isNullOrBlank()
    }

    private fun fatigued(fatigue: Int?, soreness: Int?) = (fatigue ?: 0) >= 6 || (soreness ?: 0) >= 6

    fun sessionLoad(durationMillis: Long, rpe: Int?): Double? =
        if (durationMillis > 0 && rpe != null && rpe in 0..10) durationMillis / 60_000.0 * rpe else null

    fun changePercent(current: Double, baseline: Double): Double? =
        if (baseline.isFinite() && baseline > 0 && current.isFinite() && current >= 0)
            (current - baseline) * 100 / baseline else null

    fun acwr(acute: Double, previousWeeks: List<Double>): Double? {
        if (previousWeeks.size != 4 || previousWeeks.any { !it.isFinite() || it <= 0.0 }) return null
        val baseline = previousWeeks.average()
        if (baseline < 1.0 || !acute.isFinite() || acute < 0.0) return null
        return acute / baseline
    }

    /** Adherence is a fraction keyed by local Monday. Omit weeks with no valid tasks. */
    fun analyze(
        today: LocalDate,
        zone: ZoneId,
        profile: TrainingProfileEntity,
        cardio: List<ExerciseSession>,
        strength: List<StrengthWorkoutSession>,
        feedback: List<TrainingFeedbackEntity>,
        checkins: List<TrainingCheckinEntity>,
        safety: TrainingSafety,
        cardioAdherence: Map<LocalDate, Double> = emptyMap(),
        strengthAdherence: Map<LocalDate, Double> = emptyMap(),
        previousCardioEnd: Long? = null,
        previousStrengthEnd: Long? = null,
        officialWeeks: Set<LocalDate> = emptySet(),
        recentSafetyFlag: Boolean = false,
        tasks: List<TrainingTaskDetailEntity> = emptyList(),
    ): TrainingReport {
        val monday = today.with(DayOfWeek.MONDAY)
        val starts = (12L downTo 0L).map { monday.minusWeeks(it) }
        val answers = feedback.sortedBy { it.updatedAt }.associateBy { it.sessionType to it.sessionId }
        val distanceUnits = setOf(null, "m", "km", "mi")
        val cardioSessions = cardio.uniqueTrainingSessions().map { session ->
            val distance = session.distanceMeters.takeIf {
                it.isFinite() && it >= 0 && session.distanceUnitRaw in distanceUnits &&
                    !(session.distanceUnitRaw == null && session.floors != null)
            } ?: 0.0
            Session(
                session.startedAt.atZone(zone).toLocalDate(), session.startedAt.toEpochMilli(),
                session.trainingMillis, answers["cardio" to session.id.toString()], session.kind, distance,
            )
        }
        val strengthSessions = strength.distinctBy { it.id }.map { session ->
            Session(
                session.startedAt.localDate(zone), session.startedAt, session.endedAt - session.startedAt,
                answers["strength" to session.id], workout = session,
            )
        }
        val all = (cardioSessions + strengthSessions).filter { it.date <= today }.sortedBy { it.start }
        val byWeek = all.groupBy { it.date.with(DayOfWeek.MONDAY) }
        val weeks = starts.map { start ->
            week(start, byWeek[start].orEmpty(), cardioAdherence[start], strengthAdherence[start], start in officialWeeks)
        }
        val recent = all.filter { it.date > today.minusDays(7) }
        val recentDates = today.minusDays(6).toString()..today.toString()
        val recentCheckins = checkins.filter { it.ownerId == profile.ownerId && it.localDate in recentDates }
        // Mild fatigue with otherwise clear BP calls for a reduction. All BP restrictions
        // and rest-only states take priority over a numeric volume recommendation.
        val lightRecovery = safety == TrainingSafety.LightRecovery
        val hold = (!safety.canProgress && !lightRecovery) || !profile.restrictionsRaw.isNullOrBlank() ||
            recent.any { it.date == today && it.pain } ||
            recentCheckins.any { it.localDate == today.toString() && it.readinessRaw in setOf("pain", "emergency") }
        val recovery = lightRecovery || recent.any { it.fatigue || it.pain } || recentCheckins.any {
            it.readinessRaw != "ready" || fatigued(it.fatigueLevel, it.sorenessLevel) || it.sleepQualityRaw == "poor"
        }
        val observationStart = monday.minusWeeks(2)
        val recentFlag = recentSafetyFlag || all.any { it.date >= observationStart && (it.pain || it.fatigue) } ||
            checkins.any {
                it.ownerId == profile.ownerId && it.localDate in observationStart.toString()..today.toString() &&
                    (it.readinessRaw != "ready" || fatigued(it.fatigueLevel, it.sorenessLevel) || it.sleepQualityRaw == "poor")
            }
        val loadAcwr = RollingWeeks(today, all.filter { it.valid }).loadAcwr()
        fun report(cardioMode: Boolean, previousEnd: Long?): ModalityReport {
            val result = modality(
                today, zone, profile, weeks, all.filter { (it.kind != null) == cardioMode },
                cardioMode, previousEnd, hold, recovery, loadAcwr, recentFlag,
            )
            return if (lightRecovery) result.copy(suggestedLevel = null, segmentMinutes = null) else result
        }
        return TrainingReport(
            weeks, report(true, previousCardioEnd), report(false, previousStrengthEnd),
            loadAcwr, recovery, hold,
            TrainingTrends.calculate(
                today, all.filter { it.valid }.map { TrainingObservation(it.date, it.duration, it.sets, it.rpe) },
                tasks, checkins.filter { it.ownerId == profile.ownerId },
            ),
        )
    }

    private fun week(
        start: LocalDate,
        records: List<Session>,
        cardioAdherence: Double?,
        strengthAdherence: Double?,
        official: Boolean,
    ): TrainingWeekMetrics {
        val valid = records.filter { it.valid }
        val cardio = valid.filter { it.kind != null }
        val workouts = valid.mapNotNull { it.workout }
        val strength = StrengthVolumeCalculator.total(workouts)
        val ratings = valid.mapNotNull { it.rpe }
        val proxy = if (!official && strengthAdherence == null) templateAdherence(records.filter { it.workout != null }) else null
        return TrainingWeekMetrics(
            weekStart = start,
            trainingDays = valid.distinctBy { it.date }.size,
            cardioMinutes = cardio.sumOf { it.duration } / 60_000.0,
            distanceMeters = cardio.sumOf { it.meters },
            distanceByKind = cardio.groupBy { checkNotNull(it.kind) }.mapValues { it.value.sumOf(Session::meters) },
            cardioSessions = cardio.size,
            strengthSessions = workouts.size,
            effectiveSets = strength.exercises.sumOf { it.effectiveSets },
            tonnageKg = strength.tonnageKg,
            exercises = strength.exercises,
            muscleGroups = strength.muscleGroups,
            averageRpe = ratings.takeIf { it.isNotEmpty() }?.average(),
            rpeSessions = ratings.size,
            loadAu = valid.mapNotNull { it.load }.takeIf { it.isNotEmpty() }?.sum(),
            cardioAdherence = cardioAdherence?.takeIf { it in 0.0..1.0 },
            strengthAdherence = (strengthAdherence ?: proxy)?.takeIf { it in 0.0..1.0 },
            strengthAdherenceFromTemplates = proxy != null,
        )
    }

    // Without a formal plan, report adherence to recorded F11 templates separately.
    // No extra sets in one workout can make up for omitted sets in another.
    private fun templateAdherence(records: List<Session>): Double? {
        if (records.distinctBy { it.date }.size < 2) return null
        return records.map { record ->
            val workout = record.workout ?: return null
            val planned = workout.plannedSetsTotal?.takeIf { it > 0 } ?: return null
            // Use F11's per-exercise caps. Extra presses cannot make up for skipped squats.
            val effective = workout.copy(items = workout.items.map { (exercise, sets) ->
                exercise to sets.filter(StrengthVolumeCalculator::effective)
            })
            val credited = TemplateAdherenceCalculator.calculate(effective).creditedSets
            credited.toDouble() / planned
        }.average()
    }

    /** AU can be compared across modalities. External volume must retain its own units. */
    private class RollingWeeks(today: LocalDate, records: List<Session>) {
        private val days = records.firstOrNull()?.let { DAYS.between(it.date, today) + 1 } ?: 0
        private val buckets = (0L..4L).map { index ->
            val end = today.minusWeeks(index)
            val start = end.minusDays(6)
            records.filter { it.date in start..end }
        }

        fun loadAcwr(): Double? {
            if (days < 35) return null
            val loads = buckets.map { sessions ->
                val reported = sessions.mapNotNull { it.load }
                if (sessions.isEmpty() || reported.size.toDouble() / sessions.size < MIN_COVERAGE) return null
                reported.sum()
            }
            return acwr(loads.first(), loads.drop(1))
        }

        fun volume(cardio: Boolean): VolumeTrend {
            val volumes = buckets.map { sessions ->
                if (cardio) sessions.sumOf { it.duration } / 60_000.0 else sessions.sumOf { it.sets }.toDouble()
            }
            return VolumeTrend(
                acwr = if (days >= 35 && buckets.first().isNotEmpty()) acwr(volumes.first(), volumes.drop(1)) else null,
                change = if (days >= 14) changePercent(volumes[0], volumes[1]) else null,
            )
        }
    }

    private data class VolumeTrend(val acwr: Double?, val change: Double?)

    private fun modality(
        today: LocalDate,
        zone: ZoneId,
        profile: TrainingProfileEntity,
        weeks: List<TrainingWeekMetrics>,
        records: List<Session>,
        cardio: Boolean,
        previousEnd: Long?,
        hold: Boolean,
        recovery: Boolean,
        totalLoadRatio: Double?,
        recentFlag: Boolean,
    ): ModalityReport {
        val valid = records.filter { it.valid }
        val byWeek = valid.groupBy { it.date.with(DayOfWeek.MONDAY) }
        val evidence = weeks.dropLast(1).map { week ->
            val sessions = byWeek[week.weekStart].orEmpty()
            TrainingEvidence(
                sessions.size, if (cardio) week.cardioAdherence else week.strengthAdherence,
                sessions.mapNotNull { it.rpe }, sessions.count { it.tooHard }, sessions.any { it.fatigue },
            )
        }
        val level = ExperienceLevel.fromRaw(if (cardio) profile.cardioLevel else profile.strengthLevel)
            ?: ExperienceLevel.Beginner
        val months = if (cardio) profile.cardioExperienceMonths else profile.strengthExperienceMonths
        val target = TrainingProgressionPolicy.target(level, cardio, profile.gentleMode)
        val estimate = TrainingProfileResolver.estimate(months, evidence, target)
        val days = valid.firstOrNull()?.let { DAYS.between(it.date, today) + 1 } ?: 0L
        val history = valid.filter { it.date >= weeks.first().weekStart }
        val feedbackRate = history.count { it.rpe != null }.toDouble() / history.size.coerceAtLeast(1)
        val confidence = TrainingProfileResolver.confidence(days, evidence.count { it.sessions > 0 }, feedbackRate)
        val recent = valid.filter { it.date > today.minusDays(14) }
        val tooHard = recent.takeLast(2).count { it.tooHard } >= 2 ||
            recent.mapNotNull { it.rpe }.takeLast(3).count { it > target.last } >= 2
        val rolling = RollingWeeks(today, valid)
        val loadRatio = rolling.loadAcwr()
        val volume = rolling.volume(cardio)
        val gap = gapDays(today, zone, profile, valid, previousEnd)
        val levelChanged = profile.levelChangedAt?.localDate(zone)?.let { it >= weeks.last().weekStart } == true
        val current = byWeek[weeks.last().weekStart].orEmpty()
        val currentCovered = current.isEmpty() || current.count { it.rpe != null }.toDouble() / current.size >= MIN_COVERAGE
        val dataComplete = !recentFlag && currentCovered && records.none { !it.valid && it.date > today.minusDays(35) } &&
            confidence >= TrainingConfidence.HIGH && loadRatio != null &&
            totalLoadRatio != null && totalLoadRatio < 1.25
        val stable = recent.none { it.tooHard || (it.rpe != null && it.rpe !in target) }
        val adjustment = TrainingProgressionPolicy.decide(
            level = level,
            gentle = profile.gentleMode,
            safetyClear = !hold,
            autoProgression = profile.assessmentVersion > 0 && profile.autoProgressionEnabled && !levelChanged && dataComplete,
            recovery = recovery || tooHard,
            gapDays = gap,
            completeWeeks = evidence,
            target = target,
            recentEffortInRange = stable,
            volumeAcwr = volume.acwr,
            loadAcwr = loadRatio,
            weeklyChangePercent = volume.change,
        )
        val suggestion = TrainingProfileResolver.suggest(
            level, estimate, evidence, target, adjustment.kind,
            if (cardio) profile.dismissedCardioLevel else profile.dismissedStrengthLevel,
        )?.takeIf { profile.assessmentVersion > 0 && !levelChanged && (it < level || (stable && dataComplete)) }
        val segment = when {
            !cardio || hold -> null
            profile.gentleMode || confidence < TrainingConfidence.HIGH || (gap ?: 0) > 7 -> 10
            level == ExperienceLevel.Beginner -> 15
            level == ExperienceLevel.Intermediate -> 30
            else -> 45
        }
        val nextTarget = when {
            profile.gentleMode || adjustment.kind == AdjustmentKind.RESTART -> 2..3
            confidence < TrainingConfidence.HIGH || adjustment.kind == AdjustmentKind.DELOAD -> 2..4
            else -> target
        }
        return ModalityReport(
            level, estimate, confidence, suggestion, adjustment, volume.acwr, volume.change,
            gap, nextTarget, segment?.coerceAtMost(profile.availableMinutes.coerceAtLeast(1)),
        )
    }

    /** Keep the reduced starting budget through the first two weeks back. */
    private fun gapDays(
        today: LocalDate,
        zone: ZoneId,
        profile: TrainingProfileEntity,
        sessions: List<Session>,
        previousEnd: Long?,
    ): Int? {
        val dates = listOfNotNull(previousEnd?.localDate(zone)) + sessions.map { it.date }
        val last = dates.lastOrNull()
        val observed = last?.let { DAYS.between(it, today).toInt() }
        val returned = dates.zipWithNext().filter { it.second > today.minusDays(14) }
            .maxOfOrNull { DAYS.between(it.first, it.second).toInt() }?.takeIf { it > 7 }
        val reportedAt = profile.breakReportedAt?.localDate(zone)
        val reported = profile.breakDays.takeIf {
            it > 0 && (reportedAt == null || reportedAt > today.minusDays(14) || last == null || last < reportedAt)
        }
        return listOfNotNull(observed, returned, reported).maxOrNull()
    }

    private fun Long.localDate(zone: ZoneId) = Instant.ofEpochMilli(this).atZone(zone).toLocalDate()
}
