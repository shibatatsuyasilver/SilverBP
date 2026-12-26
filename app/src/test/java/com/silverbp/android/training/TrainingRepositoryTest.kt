package com.silverbp.android.training

import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.settings.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TrainingRepositoryTest {
    @Test
    fun prefillUsesLegacyPreferencesWithoutConfirmingExperienceOrEnablingProgression() {
        val settings = UserSettings(
            primaryGoal = "hypertrophy", experienceLevel = "advanced",
            weeklyAvailabilityDays = 5, trainingStyle = "strength_focus",
        )
        val draft = TrainingProfileEntity("owner").prefill(settings)
        assertEquals("hypertrophy", draft.goalRaw)
        assertEquals("strength_focus", draft.trainingStyleRaw)
        assertEquals(5, draft.availableDaysMask.countOneBits())
        assertEquals("advanced", draft.cardioSelfLevel)
        assertEquals("advanced", draft.strengthSelfLevel)
        assertEquals("beginner", draft.cardioLevel)
        assertEquals("beginner", draft.strengthLevel)
        assertEquals(0, draft.assessmentVersion)
        assertFalse(draft.autoProgressionEnabled)
        assertEquals(draft, draft.prefill(settings))
    }

    @Test
    fun unknownSettingsKeepAConservativeDraft() {
        val settings = UserSettings(
            primaryGoal = "?", experienceLevel = "?", weeklyAvailabilityDays = -1, trainingStyle = "?",
        )
        val draft = TrainingProfileEntity("owner")
        assertEquals(draft, draft.prefill(settings))
    }

    @Test
    fun feedbackIdentityIncludesModalityAndEditsCannotInflateDuration() {
        val input = TrainingFeedbackEntity("cardio", "shared", difficultyRaw = "too_easy")
        val saved = input.forStorage(previous = null, duration = 120_000, now = 1)
        val strength = input.copy(sessionType = "strength").forStorage(null, 180_000, 1)
        assertNotEquals(saved.id, strength.id)
        assertEquals("workout", strength.durationSourceRaw)
        assertNull(strength.sessionRpe)
        val edited = input.copy(sessionRpe = 0, durationUsedMillis = 300_000).forStorage(saved, 120_000, 2)
        assertEquals("active", edited.durationSourceRaw)
        assertEquals(120_000L, edited.durationUsedMillis)
        assertEquals(0, edited.sessionRpe)
        assertEquals(1L, edited.feedbackAt)
        assertEquals(2L, edited.updatedAt)
        assertEquals(saved.id, edited.id)
    }

    @Test
    fun absentRatingsRemainUnknownAndInvalidValuesAreRejected() {
        val input = TrainingFeedbackEntity("cardio", "workout")
        assertNull(input.forStorage(null, 0, 1).sessionRpe)
        assertNull(input.forStorage(null, 0, 1).durationUsedMillis)
        for (invalid in listOf(input.copy(sessionRpe = -1), input.copy(sessionRpe = 11),
            input.copy(fatigueLevel = 15), input.copy(sorenessLevel = -1), input.copy(sessionType = "other"))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.forStorage(null, 1, 2) }
        }
    }
}
