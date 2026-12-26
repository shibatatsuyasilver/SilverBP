package com.silverbp.android.coach

import org.junit.Assert.assertEquals
import org.junit.Test
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.TrainingSafety

/**
 * Phase progression for non-first weeks, via the pure companion seams
 * [CoachEngine.exerciseAdherenceRatio] + [CoachEngine.phaseFor] that
 * [CoachEngine.generateWeeklyPlan] consumes the deterministic decision.
 *
 * Regression context: Diet/Sleep/Medication `coach_task` rows never get
 * `completedAt` set (their rings derive from logged rows), so computing
 * adherence across ALL modules capped the ratio around 5/26 and locked every
 * plan into [Phase.DeRamp] — adherence must come from the Exercise rows only.
 */
class CoachEnginePhaseTest {

    private val delta = 1e-4f

    /** A typical plan week: N exercise days plus the three daily never-completed modules. */
    private fun weekRows(exerciseDone: Int, exerciseScheduled: Int = 5) = listOf(
        Adherence(LifestyleModule.Exercise, completed = exerciseDone, scheduled = exerciseScheduled),
        Adherence(LifestyleModule.Diet, completed = 0, scheduled = 7),
        Adherence(LifestyleModule.Sleep, completed = 0, scheduled = 7),
        Adherence(LifestyleModule.Medication, completed = 0, scheduled = 7),
    )

    // --- exerciseAdherenceRatio: Exercise rows only ---

    @Test
    fun `ratio ignores the never-completed Diet Sleep Medication rows`() {
        // All-module ratio would be 5/26 ≈ 0.19 (the DeRamp-forever bug).
        assertEquals(1f, CoachEngine.exerciseAdherenceRatio(weekRows(exerciseDone = 5)), delta)
    }

    @Test
    fun `partial exercise adherence is the exercise fraction`() {
        assertEquals(0.6f, CoachEngine.exerciseAdherenceRatio(weekRows(exerciseDone = 3)), delta)
    }

    @Test
    fun `no rows at all yields zero`() {
        assertEquals(0f, CoachEngine.exerciseAdherenceRatio(emptyList()), delta)
    }

    @Test
    fun `non-exercise rows alone yield zero`() {
        val rows = weekRows(exerciseDone = 0).filter { it.module != LifestyleModule.Exercise }
        assertEquals(0f, CoachEngine.exerciseAdherenceRatio(rows), delta)
    }

    @Test fun `ramping requires policy evidence a baseline and no restrictions`() {
        assertEquals(Phase.Ramp, CoachEngine.phaseFor(AdjustmentKind.PROGRESS, TrainingSafety.Allow, true))
        assertEquals(Phase.Baseline, CoachEngine.phaseFor(AdjustmentKind.PROGRESS, TrainingSafety.Allow, false))
        for (safety in TrainingSafety.entries - TrainingSafety.Allow) {
            assertEquals(Phase.Hold, CoachEngine.phaseFor(AdjustmentKind.PROGRESS, safety, true))
        }
    }

    @Test fun `only the deterministic policy can authorize volume changes`() {
        assertEquals(Phase.Hold, CoachEngine.phaseFor(null, TrainingSafety.Allow, true))
        assertEquals(Phase.Hold, CoachEngine.phaseFor(AdjustmentKind.MAINTAIN, TrainingSafety.Allow, true))
        for (decision in listOf(AdjustmentKind.DELOAD, AdjustmentKind.RESTART)) {
            assertEquals(Phase.DeRamp, CoachEngine.phaseFor(decision, TrainingSafety.Allow, true))
        }
    }
}
