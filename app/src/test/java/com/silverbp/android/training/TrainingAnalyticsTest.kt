package com.silverbp.android.training

import com.silverbp.android.coach.CoachPlan
import com.silverbp.android.coach.CoachTask
import com.silverbp.android.coach.LifestyleModule
import com.silverbp.android.coach.Phase
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrainingAnalyticsTest {
    @Test fun movedStrengthDaySupersedesTheSavedWeekDateAndSkipsAreExcluded() = with(TrainingFixtures) {
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val moved = CoachTask(id = "A", planId = "plan", dayOffset = 0, movedDayOffset = 1,
            module = LifestyleModule.Exercise, title = "")
        val done = moved.copy(id = "B", dayOffset = 1, movedDayOffset = 0, completedAtMillis = start)
        val skipped = moved.copy(id = "C", movedDayOffset = 0, skipped = true)
        val tasks = listOf(moved, done, skipped)
        val plan = CoachPlan("plan", start, start, 2, Phase.Hold, emptyList(), tasks)
        val history = TrainingHistory(plans = listOf(plan), taskDetails = tasks.map {
            TrainingTaskDetailEntity(it.id, "week", "strength", today.plusDays(it.dayOffset.toLong()).toString(),
                updatedAt = start)
        })
        fun completion(days: Long) =
            TrainingAnalytics.analyze(history, profile, TrainingSafety.Allow, today.plusDays(days), zone)
                .report.weeks.last().strengthAdherence
        assertEquals(1.0, completion(0))
        assertEquals(0.5, completion(1))
    }

    @Test fun completedWeeksUseLatestEffectiveScheduleAndActualSessionsWithoutOpeningCoach() = with(TrainingFixtures) {
        val plans = weeks.map { start ->
            val id = start.toString()
            val monday = start.atStartOfDay(zone).toInstant().toEpochMilli()
            val planned = CoachTask(planId = id, dayOffset = 0, module = LifestyleModule.Exercise,
                title = "", targetValue = 30.0, targetUnit = "min")
            CoachPlan(
                id, monday, monday + 1, 2, Phase.Hold, emptyList(),
                listOf(
                    planned.copy(id = "$id-moved", movedDayOffset = 1),
                    planned.copy(id = "$id-skipped", skipped = true, movedDayOffset = 1),
                    planned.copy(id = "$id-thursday", dayOffset = 3),
                    planned.copy(id = "$id-saturday", dayOffset = 5),
                    planned.copy(id = "$id-safety", dayOffset = 6, safetyHold = true),
                ),
            )
        }
        val old = plans.map { it.copy(generatedAtMillis = it.weekStartMillis, tasks = emptyList()) }
        val history = TrainingHistory(walks, feedback = responses, plans = plans + old)
        val normal = TrainingAnalytics.analyze(history, profile, TrainingSafety.Allow, today, zone)
        assertEquals(List(12) { 1.0 }, normal.report.weeks.dropLast(1).map { it.cardioAdherence })
        assertNull(normal.report.weeks.last().cardioAdherence)
        assertEquals(AdjustmentKind.PROGRESS, normal.report.cardio.adjustment.kind)
        assertEquals("beginner", normal.profile.cardioLevel)
        val tired = TrainingCheckinEntity("owner", today.toString(), zone.id, "tired")
        val recovering = history.copy(checkins = listOf(tired))
        val light = TrainingAnalytics.analyze(recovering, profile, TrainingSafety.LightRecovery, today, zone)
        assertEquals(AdjustmentKind.DELOAD, light.report.cardio.adjustment.kind)
        assertNull(light.report.cardio.suggestedLevel)
        assertNull(light.report.cardio.segmentMinutes)
        for (gate in TrainingSafety.entries.filter { it != TrainingSafety.Allow && it != TrainingSafety.LightRecovery }) {
            val restricted = TrainingAnalytics.analyze(recovering, profile.copy(cardioLevel = "advanced"), gate, today, zone)
            assertEquals(AdjustmentKind.SAFETY_HOLD, restricted.report.cardio.adjustment.kind)
            assertNull(restricted.report.cardio.suggestedLevel)
        }
    }
}
