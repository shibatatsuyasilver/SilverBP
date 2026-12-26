package com.silverbp.android.coach

import androidx.annotation.StringRes
import com.silverbp.android.R
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ExerciseRepository
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.exercise.uniqueTrainingSessions
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.settings.TrainingStyle
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.settings.UserSettingsRepository
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.TrainingSafetyPolicy
import com.silverbp.android.training.TrainingSafetyPolicy.blocks
import com.silverbp.android.training.TrainingSafetyPolicy.needsReview
import com.silverbp.android.training.TrainingSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Rule-driven plan generator. The narrator (PR3) only paraphrases this output;
 * intensities, durations, and frequencies must never be decided by an LLM.
 *
 * Numeric thresholds annotated with their source so future maintainers can
 * audit. References:
 *  - WHO 2020 physical activity guidelines: 150 min/week moderate aerobic.
 *  - AHA: dietary sodium target <2000 mg/day.
 *  - National Sleep Foundation: 7–8 h/night for adults.
 *  - Exercise limits are product rules, defined in [TrainingSafetyPolicy].
 */
class CoachEngine(
    private val bp: BpRepository,
    private val exercise: ExerciseRepository,
    private val coachRepo: CoachRepository,
    private val settings: UserSettingsRepository,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val zone: ZoneId = ZoneId.systemDefault(),
) {

    /**
     * Recent-window BP anomaly. Triggered when the most recent 24 h contain
     * ≥3 consecutive readings of ≥160 systolic OR ≥100 diastolic. Escalates
     * to [Severity.Critical] when any of those readings is ≥180 systolic or
     * ≥110 diastolic.
     *
     * Caller is expected to debounce (cooldown is owned by the watcher).
     */
    suspend fun detectAnomaly(now: Instant = clock.instant()): CoachEvent.Anomaly? {
        val from = now.minus(24, ChronoUnit.HOURS)
        // Coach is owner-only by design (roadmap §3): family members don't get
        // their own anomaly alerts / weekly plans, so we read the owner's BP.
        val ownerId = ServiceLocator.memberRepository.ownerId()
        val readings: List<BpReading> = bp.observeRange(ownerId, from, now).first()
            .sortedBy { it.timestamp }
        if (readings.size < ANOMALY_MIN_CONSECUTIVE) return null

        // Slide a 3-reading window through the chronologically-ordered list.
        // First time we see three in a row over the threshold → fire.
        for (i in 0..readings.size - ANOMALY_MIN_CONSECUTIVE) {
            val window = readings.subList(i, i + ANOMALY_MIN_CONSECUTIVE)
            if (window.all { it.needsReview() }) {
                val critical = window.any { it.blocks() }
                val latest = window.last()
                return CoachEvent.Anomaly(
                    severity = if (critical) Severity.Critical else Severity.Caution,
                    latestSystolic = latest.systolic,
                    latestDiastolic = latest.diastolic,
                    triggeredAtMillis = latest.timestamp.toEpochMilli(),
                )
            }
        }
        return null
    }

    /**
     * Instance wrapper over [Companion.shouldAllowWorkout] using the engine clock.
     * Pure logic lives in the companion so it is unit-testable without the full
     * repository chain (mirrors [aerobicDaysFor] / [startingPhaseFor]).
     */
    fun shouldAllowWorkout(
        recentBp: List<BpReading>,
        now: Instant = clock.instant(),
    ): WorkoutBpGate = Companion.shouldAllowWorkout(recentBp, now)

    /** Instance wrapper over [Companion.computeWorkoutIntensity] using the engine clock. */
    fun computeWorkoutIntensity(
        recentBp: List<BpReading>,
        lastWorkoutPostBp: BpReading?,
        phase: Phase,
    ): TaskIntensity =
        Companion.computeWorkoutIntensity(recentBp, lastWorkoutPostBp, phase, clock.instant())

    /**
     * Snapshot used by [CoachNarrator.narrateWeeklyReport]. Derived from the
     * past 7 days of records — pure read, no writes.
     *
     * "Highlights" / "nextWeekFocus" are deliberately empty: the narrator
     * picks those out of the prose. Engine should not editorialise.
     */
    suspend fun computeWeeklyReport(now: Instant = clock.instant()): WeeklyReport {
        val sevenDaysAgo = now.minus(7, ChronoUnit.DAYS)
        val fourteenDaysAgo = now.minus(14, ChronoUnit.DAYS)
        val s = settings.flow.first()

        val ownerId = ServiceLocator.memberRepository.ownerId()
        val recentBp = bp.observeRange(ownerId, sevenDaysAgo, now).first()
        val priorBp = bp.observeRange(ownerId, fourteenDaysAgo, sevenDaysAgo).first()

        val sbpMean = if (recentBp.isEmpty()) 0.0
            else recentBp.map { it.systolic.toDouble() }.average()
        val sbpDelta = if (priorBp.isEmpty() || recentBp.isEmpty()) 0.0
            else sbpMean - priorBp.map { it.systolic.toDouble() }.average()

        val recentExercise = exercise.observeRange(sevenDaysAgo, now).first()
        val aerobicMin = (recentExercise.uniqueTrainingSessions().sumOf { it.trainingMillis } / 60_000L).toInt()

        val sleepRows = coachRepo.sleepRange(sevenDaysAgo.toEpochMilli(), now.toEpochMilli())
        val sleepMeanH = if (sleepRows.isEmpty()) 0.0
            else sleepRows.map { it.durationMin }.average() / 60.0

        val dietRows = coachRepo.dietRange(sevenDaysAgo.toEpochMilli(), now.toEpochMilli())
        val sodiumDaysOver = dietRows.count { it.sodiumLevelRaw == "high" }

        val medAdherence = coachRepo.medicationAdherence(ownerId, now, zone)

        return WeeklyReport(
            weekStartMillis = currentWeekStart().atStartOfDay(zone).toInstant().toEpochMilli(),
            sbpMean = sbpMean,
            sbpDelta = sbpDelta,
            aerobicMin = aerobicMin,
            aerobicTarget = s.weeklyAerobicMinTarget,
            sleepMeanH = sleepMeanH,
            sodiumDaysOver = sodiumDaysOver,
            medAdherence = medAdherence,
            highlights = emptyList(),
            nextWeekFocus = emptyList(),
        )
    }

    private val planLock = Mutex()

    /**
     * Keep lifestyle tasks usable during a hold. When clearance returns, add only
     * future exercise tasks, preserving all existing ids, moves and completions.
     */
    suspend fun ensureCurrentPlan(): CoachPlan = planLock.withLock {
        val plan = coachRepo.currentPlan(clock.millis())
            ?: return@withLock generateWeeklyPlan().also { coachRepo.savePlan(it) }
        if (plan.ruleVersion != RULE_VERSION || plan.tasks.any { it.module == LifestyleModule.Exercise }) {
            return@withLock plan
        }
        val snapshot = trainingSnapshot() ?: return@withLock plan
        if (!snapshot.safety.canSchedule || snapshot.profile.assessmentVersion > 0) return@withLock plan
        val today = LocalDate.now(clock.withZone(zone))
        val offset = ChronoUnit.DAYS.between(plan.startDate(zone), today)
        val deferred = buildTasks(
            plan.id, Phase.Baseline, TaskIntensity.Light, snapshot, settings.flow.first(),
        ).filter { it.module == LifestyleModule.Exercise && it.dayOffset >= offset }
        coachRepo.appendExerciseTasks(plan, deferred)
    }

    /** Reuse one lifestyle plan across every F12 revision, including next week's preview. */
    internal suspend fun lifestylePlanId(weekStart: LocalDate, snapshot: TrainingSnapshot): String = planLock.withLock {
        val midweek = weekStart.plusDays(2).atStartOfDay(snapshot.zone).toInstant().toEpochMilli()
        val existing = coachRepo.currentPlan(midweek)
        existing?.id ?: generateWeeklyPlan(weekStart, snapshot).also { coachRepo.savePlan(it) }.id
    }

    suspend fun generateWeeklyPlan(weekStart: LocalDate = currentWeekStart()): CoachPlan =
        generateWeeklyPlan(weekStart, trainingSnapshot())

    private suspend fun generateWeeklyPlan(weekStart: LocalDate, snapshot: TrainingSnapshot?): CoachPlan {
        val weekStartInstant = weekStart.atStartOfDay(zone).toInstant()
        val weekStartMillis = weekStartInstant.toEpochMilli()
        val now = clock.instant()
        val s = settings.flow.first()
        val safety = snapshot?.safety ?: TrainingSafety.MeasureFirst
        val phase = phaseFor(snapshot?.report?.cardio?.adjustment?.kind, safety,
            hasBaseline = snapshot?.report?.weeks?.dropLast(1)?.any { it.cardioMinutes > 0 } == true)

        val planId = UUID.randomUUID().toString()
        val tasks = buildTasks(
            planId = planId,
            phase = phase,
            intensityCap = safety.intensityCap,
            snapshot = snapshot,
            settings = s,
        )

        val goals = buildGoals(s, tasks.filter { it.module == LifestyleModule.Exercise }.sumOf { it.targetValue ?: 0.0 })

        return CoachPlan(
            id = planId,
            weekStartMillis = weekStartMillis,
            generatedAtMillis = now.toEpochMilli(),
            ruleVersion = RULE_VERSION,
            phase = phase,
            goals = goals,
            tasks = tasks,
        )
    }

    // A history or profile failure must not generate exercise targets. Lifestyle tasks still work.
    private suspend fun trainingSnapshot(): TrainingSnapshot? = try {
        ServiceLocator.trainingAnalytics.load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun buildTasks(
        planId: String,
        phase: Phase,
        intensityCap: TaskIntensity,
        snapshot: TrainingSnapshot?,
        settings: UserSettings,
    ): List<CoachTask> {
        val out = mutableListOf<CoachTask>()
        val profile = snapshot?.profile?.takeIf { it.assessmentVersion > 0 }
        val aerobicDays = when {
            profile != null || snapshot?.safety?.canSchedule != true -> emptySet()
            else -> aerobicDaysFor(settings.weeklyAvailabilityDays)
        }
        val perSessionMin = if (snapshot == null || aerobicDays.isEmpty()) 0
            else perSessionMinutes(phase, settings, snapshot, aerobicDays.size)
        val intensity = if (profile?.gentleMode == true) TaskIntensity.Light
            else capDown(phaseBaselineIntensity(phase), intensityCap)

        for (offset in 0..6) {
            if (perSessionMin > 0 && offset in aerobicDays) {
                out += CoachTask(
                    planId = planId,
                    dayOffset = offset,
                    module = LifestyleModule.Exercise,
                    title = ServiceLocator.context.getString(R.string.coach_task_walk_minutes, perSessionMin),
                    targetValue = perSessionMin.toDouble(),
                    targetUnit = "min",
                    intensity = intensity,
                )
            }
            // Diet — daily reminder; user logs sodium level via the diet sub-route.
            out += CoachTask(
                planId = planId,
                dayOffset = offset,
                module = LifestyleModule.Diet,
                title = ServiceLocator.context.getString(R.string.coach_task_sodium_target, settings.dailySodiumTargetMg),
                targetValue = settings.dailySodiumTargetMg.toDouble(),
                targetUnit = "mg",
                intensity = TaskIntensity.Light,
            )
            // Sleep — daily target.
            out += CoachTask(
                planId = planId,
                dayOffset = offset,
                module = LifestyleModule.Sleep,
                title = ServiceLocator.context.getString(R.string.coach_task_sleep_hours, settings.targetSleepHours),
                targetValue = settings.targetSleepHours.toDouble(),
                targetUnit = "h",
                intensity = TaskIntensity.Light,
            )
            // Medication — daily, value = scheduled doses (PR2 placeholder of 1).
            out += CoachTask(
                planId = planId,
                dayOffset = offset,
                module = LifestyleModule.Medication,
                title = ServiceLocator.context.getString(R.string.coach_task_take_medication),
                targetValue = 1.0,
                targetUnit = "doses",
                intensity = TaskIntensity.Light,
            )
        }
        return out
    }

    private fun perSessionMinutes(
        phase: Phase,
        settings: UserSettings,
        snapshot: TrainingSnapshot,
        days: Int,
    ): Int {
        val profile = snapshot.profile.takeIf { it.assessmentVersion > 0 }
        val cardio = snapshot.report.cardio
        val weeklyTarget = settings.weeklyAerobicMinTarget * aerobicEmphasis(profile?.trainingStyleRaw ?: settings.trainingStyle)
        val previous = snapshot.report.weeks.dropLast(1).lastOrNull { it.cardioMinutes > 0 }?.cardioMinutes
        // An old high target is not evidence of completed volume. Never round an increase up.
        val base = previous?.coerceAtMost(weeklyTarget) ?: minOf(weeklyTarget, 15.0 * days)
        val change = when (phase) {
            Phase.Ramp -> cardio.adjustment.percent.coerceIn(0.0, 8.0)
            Phase.DeRamp -> cardio.adjustment.percent.coerceAtMost(0.0)
            else -> 0.0
        }
        val cap = when {
            profile?.gentleMode == true || !snapshot.safety.canProgress -> 10
            phase == Phase.Baseline || cardio.adjustment.kind == AdjustmentKind.RESTART -> 15
            else -> cardio.segmentMinutes ?: 18
        }
        return minOf((base * (1 + change / 100) / days).toInt(), cap, profile?.availableMinutes ?: 18)
    }

    private fun buildGoals(settings: UserSettings, scheduledMinutes: Double): List<CoachGoal> {
        return listOf(
            CoachGoal(
                module = LifestyleModule.Exercise,
                targetValue = scheduledMinutes,
                targetUnit = "min",
                rationaleKey = "coach_rationale_aerobic_who",
            ),
            CoachGoal(
                module = LifestyleModule.Diet,
                targetValue = settings.dailySodiumTargetMg.toDouble(),
                targetUnit = "mg",
                rationaleKey = "coach_rationale_sodium_aha",
            ),
            CoachGoal(
                module = LifestyleModule.Sleep,
                targetValue = settings.targetSleepHours.toDouble(),
                targetUnit = "h",
                rationaleKey = "coach_rationale_sleep_nsf",
            ),
            CoachGoal(
                module = LifestyleModule.Medication,
                targetValue = 7.0,
                targetUnit = "doses",
                rationaleKey = "coach_rationale_med_adherence",
            ),
        )
    }

    private fun currentWeekStart(): LocalDate {
        val today = LocalDate.now(clock)
        return today.minusDays((today.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())
    }

    companion object {
        const val RULE_VERSION = 2
        private const val ANOMALY_MIN_CONSECUTIVE = 3

        /** The legacy three-way presentation delegates to the same policy as all starts. */
        fun shouldAllowWorkout(recentBp: List<BpReading>, now: Instant): WorkoutBpGate =
            when (val safety = TrainingSafetyPolicy.evaluate(recentBp, now)) {
                TrainingSafety.Allow -> WorkoutBpGate.Allow
                TrainingSafety.Block -> WorkoutBpGate.Block(R.string.training_warning_pause)
                TrainingSafety.MeasureFirst -> WorkoutBpGate.Caution(R.string.coach_gate_measure_first)
                else -> WorkoutBpGate.Caution(requireNotNull(safety.reasonRes))
            }

        fun computeWorkoutIntensity(
            recentBp: List<BpReading>,
            lastWorkoutPostBp: BpReading?,
            phase: Phase,
            now: Instant,
        ): TaskIntensity {
            val safety = TrainingSafetyPolicy.evaluate(recentBp, now)
            val intensity = capDown(phaseBaselineIntensity(phase), safety.intensityCap)
            return if (lastWorkoutPostBp != null &&
                lastWorkoutPostBp.systolic > TrainingSafetyPolicy.POST_SPIKE_SYSTOLIC
            ) capDown(intensity, TaskIntensity.Light) else intensity
        }

        /** Phase's normal (unconstrained-by-BP) intensity baseline. */
        private fun phaseBaselineIntensity(phase: Phase): TaskIntensity = when (phase) {
            Phase.Baseline -> TaskIntensity.Light   // first week — ease in
            Phase.DeRamp -> TaskIntensity.Moderate
            Phase.Hold -> TaskIntensity.Moderate
            Phase.Ramp -> TaskIntensity.Moderate
        }

        /** Lower of two intensities by severity (Rest < Light < Moderate < Vigorous). */
        private fun capDown(current: TaskIntensity, cap: TaskIntensity): TaskIntensity =
            if (cap.ordinal < current.ordinal) cap else current

        /**
         * Day offsets (0 = Mon … 6 = Sun) on which an aerobic task is scheduled.
         * [availabilityDays] is the onboarding preference; 0 (unset) keeps the
         * historical 5-day cadence. Values are clamped to a safe 2..6 range and
         * the days are spread evenly across the week so sessions don't bunch up.
         */
        fun aerobicDaysFor(availabilityDays: Int): Set<Int> {
            if (availabilityDays <= 0) return setOf(0, 1, 3, 4, 6) // unset → 5-day default
            val n = availabilityDays.coerceIn(2, 6)
            // Even spread: pick n offsets from 0..6 at proportional positions.
            return (0 until n)
                .map { (it * 7 / n) }
                .toSet()
        }

        /**
         * Aerobic-volume multiplier driven by [TrainingStyle]. Strength tasks
         * aren't wired yet (later phase), so a strength-leaning user simply gets
         * a lighter aerobic target rather than new task types; cardio-focused
         * users get more. Unknown / unset → 1.0 (no change).
         */
        fun aerobicEmphasis(trainingStyleRaw: String): Double =
            when (TrainingStyle.fromRaw(trainingStyleRaw)) {
                TrainingStyle.CardioFocus -> 1.2
                TrainingStyle.StrengthFocus -> 0.8
                else -> 1.0
            }

        /**
         * Last week's adherence over the Exercise rows ONLY — the module the
         * phase actually ramps. Diet/Sleep tasks never get `completedAt` set
         * (their rings are derived from the logged rows themselves, see
         * [CoachRepository.observeWeeklyLifestyleLogs]), so an all-module ratio
         * tops out around 5/26 and locked every plan into [Phase.DeRamp] no
         * matter how adherent the user was.
         */
        fun exerciseAdherenceRatio(rows: List<Adherence>): Float {
            var done = 0
            var total = 0
            for (a in rows) {
                if (a.module != LifestyleModule.Exercise) continue
                done += a.completed
                total += a.scheduled
            }
            return if (total == 0) 0f else done.toFloat() / total
        }

        /** Only the multi-week policy may propose a ramp. A fresh safety restriction wins. */
        fun phaseFor(decision: AdjustmentKind?, safety: TrainingSafety, hasBaseline: Boolean): Phase = when {
            !safety.canSchedule -> Phase.Hold
            decision == AdjustmentKind.DELOAD || decision == AdjustmentKind.RESTART -> Phase.DeRamp
            !hasBaseline -> Phase.Baseline
            decision == AdjustmentKind.PROGRESS && safety.canProgress -> Phase.Ramp
            else -> Phase.Hold
        }

        /**
         * First-ever plan phase, biased by [ExperienceLevel]: beginners (or
         * unset) ease in at [Phase.Baseline] (volume-capped); advanced users
         * skip the easing cap and start at [Phase.Hold].
         */
        fun startingPhaseFor(settings: UserSettings): Phase =
            when (ExperienceLevel.fromRaw(settings.experienceLevel)) {
                ExperienceLevel.Advanced -> Phase.Hold
                else -> Phase.Baseline
            }
    }
}

/** Legacy summary only. Never use a Caution as authorization to start. */
sealed interface WorkoutBpGate {
    @get:StringRes val reasonRes: Int?

    object Allow : WorkoutBpGate {
        override val reasonRes: Int? = null
    }

    data class Caution(@get:StringRes override val reasonRes: Int) : WorkoutBpGate

    data class Block(@get:StringRes override val reasonRes: Int) : WorkoutBpGate
}
