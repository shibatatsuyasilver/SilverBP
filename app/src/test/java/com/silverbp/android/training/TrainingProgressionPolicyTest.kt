package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.strength.DifficultyFeedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingProgressionPolicyTest {
    @Test fun progressRequiresTwoCompleteAdherentWeeksAndHealthySignals() = with(TrainingFixtures) {
        for (level in ExperienceLevel.entries) {
            val result = regular(profile.copy(cardioLevel = level.raw)).cardio.adjustment
            assertEquals(AdjustmentKind.PROGRESS, result.kind)
            assertTrue(result.percent in 2.5..8.0)
        }
        for (week in weeks.takeLast(2)) {
            val below = regular(adherenceRates = adherence + (week to 0.849))
            val missing = regular(adherenceRates = adherence - week)
            assertEquals(AdjustmentKind.MAINTAIN, below.cardio.adjustment.kind)
            assertEquals(AdjustmentKind.MAINTAIN, missing.cardio.adjustment.kind)
        }
        assertEquals(AdjustmentKind.MAINTAIN, regular(profile.copy(autoProgressionEnabled = false)).cardio.adjustment.kind)
        assertEquals(AdjustmentKind.MAINTAIN, regular(profile.copy(assessmentVersion = 0)).cardio.adjustment.kind)
        assertEquals(AdjustmentKind.SAFETY_HOLD, regular(safetyClear = false).cardio.adjustment.kind)
        assertEquals(AdjustmentKind.SAFETY_HOLD, regular(profile.copy(restrictionsRaw = "medical")).cardio.adjustment.kind)
    }

    @Test fun gentleModeRequiresLongerAdaptationAndUsesShortSegments() = with(TrainingFixtures) {
        val gentle = profile.copy(gentleMode = true)
        val report = regular(gentle).cardio
        assertEquals(10, report.segmentMinutes)
        assertEquals(2..3, report.targetRpe)
        assertEquals(LoadAdjustment(AdjustmentKind.PROGRESS, 2.5), report.adjustment)
        val onlyTwo = adherence - weeks.takeLast(3).first()
        assertEquals(AdjustmentKind.MAINTAIN, regular(gentle, adherenceRates = onlyTwo).cardio.adjustment.kind)
        assertEquals(AdjustmentKind.PROGRESS, regular(adherenceRates = onlyTwo).cardio.adjustment.kind)
    }

    @Test fun missingIntensitySparseWeeksInvalidDurationsAndLoadSpikesPreventProgress() = with(TrainingFixtures) {
        assertEquals(AdjustmentKind.MAINTAIN, regular(feedback = emptyList()).cardio.adjustment.kind)
        assertEquals(AdjustmentKind.MAINTAIN, regular(feedback = responses.dropLast(1)).cardio.adjustment.kind)
        val unratedToday = report(
            cardio = walks + cardio(today, 5), feedback = responses, cardioAdherence = adherence,
        )
        assertEquals(AdjustmentKind.MAINTAIN, unratedToday.cardio.adjustment.kind)
        val sparse = report(cardio = walks.takeLast(6), feedback = responses, cardioAdherence = adherence)
        assertEquals(AdjustmentKind.MAINTAIN, sparse.cardio.adjustment.kind)
        assertNull(sparse.loadAcwr)
        fun withLast(minutes: Int) = report(
            cardio = walks.dropLast(1) + cardio(dates.last(), minutes), feedback = responses, cardioAdherence = adherence,
        )
        assertEquals(AdjustmentKind.MAINTAIN, withLast(0).cardio.adjustment.kind)
        assertEquals(AdjustmentKind.MAINTAIN, withLast(90).cardio.adjustment.kind)
        assertEquals(AdjustmentKind.MAINTAIN, regular(feedback = responses.map { it.copy(sessionRpe = 0) }).cardio.adjustment.kind)
    }

    @Test fun hardSessionsFatigueOrPoorRecoveryDeloadButPainIsAHold() = with(TrainingFixtures) {
        val hard = responses.dropLast(3) + responses.takeLast(3).mapIndexed { index, item ->
            if (index == 1) item else item.copy(sessionRpe = 8)
        }
        val tired = responses.dropLast(1) + responses.last().copy(fatigueLevel = 6)
        val poor = TrainingCheckinEntity("owner", today.toString(), zone.id, "tired")
        for (level in ExperienceLevel.entries) {
            val settings = profile.copy(cardioLevel = level.raw)
            for (analysis in listOf(regular(settings, hard), regular(settings, tired), regular(settings, checkins = listOf(poor)))) {
                val adjustment = analysis.cardio.adjustment
                assertEquals(AdjustmentKind.DELOAD, adjustment.kind)
                assertTrue(adjustment.percent in -40.0..-20.0)
                assertNull(analysis.cardio.suggestedLevel)
            }
        }
        assertEquals(AdjustmentKind.SAFETY_HOLD, regular(checkins = listOf(poor.copy(readinessRaw = "pain"))).cardio.adjustment.kind)
        val other = regular(checkins = listOf(poor.copy(ownerId = "other")))
        assertEquals(AdjustmentKind.PROGRESS, other.cardio.adjustment.kind)
        val workouts = dates.takeLast(2).map { strength(it).copy(difficulty = DifficultyFeedback.TooHard) }
        assertEquals(AdjustmentKind.DELOAD, report(strength = workouts).strength.adjustment.kind)
    }

    @Test fun longBreakReducesStartingVolumeWithoutErasingExperienceOrImmediatelyRebounding() = with(TrainingFixtures) {
        val experienced = profile.copy(cardioLevel = "advanced")
        for ((days, percent) in listOf(8 to -15.0, 15 to -35.0, 45 to -45.0, 57 to -50.0)) {
            val inactive = report(experienced, cardio = listOf(cardio(today.minusDays(days.toLong())))).cardio
            assertEquals(ExperienceLevel.Advanced, inactive.level)
            assertEquals(LoadAdjustment(AdjustmentKind.RESTART, percent), inactive.adjustment)
            assertEquals(10, inactive.segmentMinutes)
        }
        val beyondWindow = today.minusDays(100).atStartOfDay(zone).toInstant().toEpochMilli()
        val returned = report(experienced, cardio = listOf(cardio(today)), previousEnd = beyondWindow)
        assertEquals(LoadAdjustment(AdjustmentKind.RESTART, -50.0), returned.cardio.adjustment)
        assertEquals(LoadAdjustment(AdjustmentKind.RESTART, -45.0), report(experienced.copy(breakDays = 45)).cardio.adjustment)
        assertEquals(AdjustmentKind.MAINTAIN, report(experienced).cardio.adjustment.kind)
    }
}
