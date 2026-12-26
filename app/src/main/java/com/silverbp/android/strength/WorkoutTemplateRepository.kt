package com.silverbp.android.strength

import com.silverbp.android.core.db.WorkoutTemplateDao
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class WorkoutTemplateRepository(
    private val dao: WorkoutTemplateDao,
    private val workouts: StrengthWorkoutRepository,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun observeAll(): Flow<List<WorkoutTemplate>> =
        dao.observeAll().map { rows -> rows.map { it.template.toDomain(it.items) } }

    suspend fun get(id: String): WorkoutTemplate? =
        dao.get(id)?.let { it.template.toDomain(it.items) }

    suspend fun save(template: WorkoutTemplate): WorkoutTemplate {
        require(template.isValid())
        val items = template.orderedExercises.mapIndexed { index, exercise ->
            exercise.copy(templateId = template.id, orderIndex = index).toEntity()
        }
        val header = template.copy(name = template.name.trim(), updatedAt = now()).toEntity()
        return dao.save(header, items).toDomain(items)
    }

    suspend fun duplicate(id: String, name: String): WorkoutTemplate? {
        val source = get(id) ?: return null
        return save(
            source.copy(
                id = UUID.randomUUID().toString(),
                name = name,
                exercises = source.exercises.map { it.copy(id = UUID.randomUUID().toString()) },
                createdAt = now(),
                lastUsedAt = null,
            ),
        )
    }

    suspend fun delete(id: String) = dao.delete(id)

    /** Change suggestions on the editor draft only. Keep the user's ordering, sets and rests. */
    suspend fun applyLastWorkout(template: WorkoutTemplate): WorkoutTemplate {
        if (template.exercises.isEmpty()) return template
        val last = workouts.lastCompletedSets(template.id, template.exercises.map { it.exerciseId })
        return template.copy(exercises = template.exercises.map { plan ->
            last[plan.exerciseId]?.let { plan.withValues(it) } ?: plan
        })
    }

    /** Build a fresh, unsaved plan from actual completed sets, independent of template edits. */
    suspend fun repeatLastWorkout(): WorkoutTemplate? {
        val session = workouts.latestCompleted() ?: return null
        val plans = PlannedWorkoutSnapshot.decode(session.plannedSnapshotJson).associateBy { it.exerciseId }
        val draft = WorkoutTemplate(name = session.templateNameSnapshot.orEmpty(), createdAt = now())
        val exercises = session.items.mapNotNull { (item, sets) ->
            val completed = sets.filter { it.isCompleted && !it.skipped }
            val last = completed.lastOrNull() ?: return@mapNotNull null
            WorkoutTemplateExercise(
                templateId = draft.id,
                exerciseId = item.id,
                plannedSets = completed.size.coerceAtMost(20),
                restSeconds = plans[item.id]?.restSeconds,
            ).withValues(last)
        }
        if (exercises.isEmpty()) return null
        return draft.copy(exercises = exercises.mapIndexed { index, item -> item.copy(orderIndex = index) })
    }

    private fun WorkoutTemplateExercise.withValues(set: SetLog) = copy(
        plannedReps = set.reps.coerceIn(1, 100),
        plannedWeightKg = set.weightKg?.takeIf { it in 0.0..1000.0 },
    )

    /** One batch for the list and all its detail dialogs, even with many saved routines. */
    fun observeHistory(): Flow<Map<String, TemplateHistory>> =
        workouts.observeTemplateHistory().map { sessions ->
            sessions.groupBy { requireNotNull(it.templateId) }
                .mapValues { TemplateAdherenceCalculator.history(it.value) }
        }.flowOn(Dispatchers.Default)

    suspend fun history(templateId: String): TemplateHistory =
        TemplateAdherenceCalculator.history(workouts.observeTemplateHistory(templateId).first())
}
