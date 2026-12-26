package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.settings.ExperienceLevel.Advanced
import com.silverbp.android.settings.ExperienceLevel.Beginner
import com.silverbp.android.settings.ExperienceLevel.Intermediate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrainingProfileResolverTest {
    @Test fun questionnaireRetainsExperienceEvenAfterTimeAway() {
        assertEquals(Beginner, TrainingProfileResolver.initialLevel(2, 7))
        assertEquals(Intermediate, TrainingProfileResolver.initialLevel(3, 2))
        assertEquals(Intermediate, TrainingProfileResolver.initialLevel(11, 5))
        assertEquals(Advanced, TrainingProfileResolver.initialLevel(12, 0))
        assertEquals(Beginner, TrainingProfileResolver.initialLevel(24, -1))
    }

    @Test fun historyAndConfidenceAreIndependentForEachModality() = with(TrainingFixtures) {
        val workouts = dates.filterIndexed { index, _ -> index % 3 != 2 }.map { strength(it) }
        val ratings = workouts.map { TrainingFeedbackEntity("strength", it.id, sessionRpe = 4) }
        val analysis = report(
            cardio = walks, strength = workouts, feedback = responses + ratings, cardioAdherence = adherence,
        )
        assertEquals(Advanced, analysis.cardio.estimatedLevel)
        assertEquals(Intermediate, analysis.strength.estimatedLevel)
        assertEquals(TrainingConfidence.LONG_TERM, analysis.cardio.confidence)
        assertEquals(TrainingConfidence.LONG_TERM, analysis.strength.confidence)
        val sparse = report(cardio = walks, feedback = responses, cardioAdherence = adherence)
        assertEquals(Beginner, sparse.strength.estimatedLevel)
        assertEquals(TrainingConfidence.LOW, sparse.strength.confidence)
        assertEquals(TrainingConfidence.MEDIUM, report(cardio = walks.takeLast(6)).cardio.confidence)
        assertEquals(TrainingConfidence.HIGH, report(cardio = walks.takeLast(12), feedback = responses).cardio.confidence)
        assertEquals(Beginner, regular(adherenceRates = emptyMap()).cardio.estimatedLevel)
    }

    @Test fun newUsersCanReceiveTheFirstSuggestionAfterEightStableWeeksWithoutEditingTheQuestionnaire() =
        with(TrainingFixtures) {
            val original = profile.copy(cardioExperienceMonths = 0)
            fun after(weeks: Int) = report(
                settings = original, cardio = walks.takeLast(weeks * 3), feedback = responses, cardioAdherence = adherence,
            ).cardio
            assertNull(after(7).suggestedLevel)
            assertEquals(Intermediate, after(8).suggestedLevel)
            assertEquals(Beginner, after(8).level)
        }

    @Test fun oneLevelAtATimeOnlyAfterConfirmationAndNoImmediateVolumeIncrease() = with(TrainingFixtures) {
        val analysis = regular()
        assertEquals(Beginner, analysis.cardio.level)
        assertEquals(Intermediate, analysis.cardio.suggestedLevel)
        val pending = TrainingProfileResolver.withSuggestions(profile, analysis)
        assertEquals(Beginner.raw, pending.cardioLevel)
        assertEquals(Intermediate.raw, pending.pendingCardioLevel)
        val now = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val accepted = TrainingProfileResolver.respond(pending, cardio = true, accept = true, nowMillis = now)
        assertNull(accepted.pendingCardioLevel)
        assertEquals(Intermediate.raw, accepted.cardioLevel)
        assertEquals(Beginner.raw, accepted.strengthLevel)
        assertEquals(AdjustmentKind.MAINTAIN, regular(accepted).cardio.adjustment.kind)
        assertNull(regular(accepted).cardio.suggestedLevel)
        assertEquals(Advanced, regular(accepted.copy(levelChangedAt = now - 7 * 86_400_000L)).cardio.suggestedLevel)
        val declined = TrainingProfileResolver.respond(pending, cardio = true, accept = false, nowMillis = now)
        assertEquals(Beginner.raw, declined.cardioLevel)
        assertNull(regular(declined).cardio.suggestedLevel)
        assertEquals(profile, TrainingProfileResolver.respond(profile, true, true, now))
    }

    @Test fun manualLevelsCannotTurnOffSafetyOrReplaceMissingHistory() = with(TrainingFixtures) {
        val cardio = TrainingProfileResolver.adjust(profile, true, Advanced, 1)
        val both = TrainingProfileResolver.adjust(cardio, false, Advanced, 1)
        assertEquals(Advanced.raw, both.strengthOverrideLevel)
        val report = report(both)
        assertEquals(Advanced, report.strength.level)
        assertEquals(Advanced, report.cardio.level)
        assertEquals(10, report.cardio.segmentMinutes)
        assertEquals(2..4, report.cardio.targetRpe)
        assertEquals(AdjustmentKind.MAINTAIN, report.cardio.adjustment.kind)
        val unsafe = regular(both, safetyClear = false)
        assertEquals(AdjustmentKind.SAFETY_HOLD, unsafe.cardio.adjustment.kind)
        assertEquals(AdjustmentKind.SAFETY_HOLD, unsafe.strength.adjustment.kind)
        assertNull(unsafe.cardio.segmentMinutes)
        assertNull(unsafe.cardio.suggestedLevel)
    }

    @Test fun difficultyTriggersDeloadBeforeReassessmentAndMissingWeeksDoNotCountAgainstUser() = with(TrainingFixtures) {
        val trained = profile.copy(cardioLevel = Intermediate.raw)
        fun lowWeeks(count: Int) = regular(trained, adherenceRates = weeks.takeLast(count).associateWith { 0.59 })
        assertEquals(AdjustmentKind.DELOAD, lowWeeks(3).cardio.adjustment.kind)
        assertNull(lowWeeks(3).cardio.suggestedLevel)
        assertEquals(Intermediate, lowWeeks(4).cardio.level)
        assertEquals(Beginner, lowWeeks(4).cardio.suggestedLevel)
        assertNull(regular(trained, adherenceRates = emptyMap()).cardio.suggestedLevel)
        assertNull(regular(trained, adherenceRates = weeks.associateWith { 0.1 }, safetyClear = false).cardio.suggestedLevel)
    }
}
