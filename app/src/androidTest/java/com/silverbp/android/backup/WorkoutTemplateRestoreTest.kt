package com.silverbp.android.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.core.db.SetLogEntity
import com.silverbp.android.core.db.StrengthWorkoutSessionEntity
import com.silverbp.android.core.db.WorkoutTemplateEntity
import com.silverbp.android.core.db.WorkoutTemplateItemEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.sync.engine.SyncEntityType.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkoutTemplateRestoreTest {
    @Test fun encryptedTemplateAndSessionRoundTripWithIndependentHistory() = runBlocking {
        val plan = WorkoutTemplateEntity("plan", "A", null, 60, 1, 4, 20)
        val items = listOf(
            WorkoutTemplateItemEntity("first", "plan", "a", 0, 3, 10, 8.5, 90, "detail"),
            WorkoutTemplateItemEntity("next", "plan", "b", 1, 1, 5, null, null, null),
        )
        val session = StrengthWorkoutSessionEntity(
            id = "s", startedAt = 10, endedAt = 20, note = "", difficultyRaw = "just_right",
            createdAt = 21, updatedAt = 21, hlcUpdatedAt = stamp(21),
            templateId = plan.id, templateNameSnapshot = plan.name, plannedSetsTotal = 4, plannedExercisesCount = 2,
            plannedSnapshotJson = PlannedWorkoutSnapshot.encode(plan.toDomain(items).exercises),
        )
        val set = SetLogEntity("set", session.id, "a", 1, 10, 8.5, true, false, "", 21, stamp(22))
        val bytes = RestoreFixture().use { source ->
            source.members.ownerId()
            source.db.workoutTemplateDao().replace(plan, items)
            source.db.strengthWorkoutDao().insertSessionWithSets(session, listOf(set))
            source.exportData()
        }
        RestoreFixture().use { target ->
            val templates = target.db.workoutTemplateDao()
            val workouts = target.db.strengthWorkoutDao()
            val before = target.state()
            val replace = target.preview(bytes).replace
            assertTrue(before == target.state())
            assertEquals(mapOf(RestoreDecision.Insert to 1), replace.counts[STRENGTH_WORKOUT_TEMPLATE])
            assertEquals(mapOf(RestoreDecision.Insert to 2), replace.counts[STRENGTH_WORKOUT_TEMPLATE_ITEM])
            assertEquals(replace.counts, target.restore(bytes, replace).counts)
            assertEquals(listOf(plan), templates.allTemplates())
            assertEquals(items, templates.allItems())
            assertEquals(session, workouts.sessionById(session.id))
            assertEquals(listOf(set), workouts.setsForSession(session.id))

            val merge = target.preview(bytes).merge
            assertEquals(mapOf(RestoreDecision.Duplicate to 2), merge.counts[STRENGTH_WORKOUT_TEMPLATE_ITEM])
            templates.replace(plan, listOf(items.first().copy(plannedReps = 7)))
            val stale = runCatching { target.restore(bytes, merge) }.exceptionOrNull()
            assertTrue(stale is StaleRestorePreviewException)
            templates.delete(plan.id)
            assertEquals(session, workouts.sessionById(session.id))
            assertEquals(listOf(set), workouts.setsForSession(session.id))
        }
    }
}
