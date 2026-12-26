package com.silverbp.android.coach

import com.silverbp.android.core.db.CoachPlanDao
import com.silverbp.android.core.db.CoachPlanEntity
import com.silverbp.android.core.db.CoachTaskEntity
import com.silverbp.android.core.db.DietCheckEntity
import com.silverbp.android.core.db.DietDao
import com.silverbp.android.core.db.MedicationDao
import com.silverbp.android.core.db.MedicationDoseDao
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationRevisionDao
import com.silverbp.android.core.db.MedicationScheduleDao
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.SleepDao
import com.silverbp.android.core.db.SleepLogEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toPlanEntity
import com.silverbp.android.core.db.toTaskEntity
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Façade over the four Coach DAOs. Lives in the coach package so callers
 * never reach directly into Room types — keeps domain code free of `*Entity`.
 *
 * (v1.0) Plans/tasks/sleep/diet are owner-only by design per roadmap section
 * 3-2 — they operate on the device owner's own sensor / Health Connect /
 * coaching data and are intentionally NOT member-scoped (no memberId). Do not
 * member-scope without a product decision. Medication (doses/schedules) IS
 * member-scoped and is handled separately.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CoachRepository(
    private val plans: CoachPlanDao,
    private val sleeps: SleepDao,
    private val diets: DietDao,
    private val doses: MedicationDoseDao,
    private val medicationSchedules: MedicationScheduleDao,
    private val medications: MedicationDao,
    private val localSync: LocalSyncWriter? = null,
    private val medicationHistory: MedicationHistoryRepository? = null,
    private val revisions: MedicationRevisionDao? = null,
    internal val personalized: Flow<Boolean> = flowOf(false),
) {

    suspend fun savePlan(plan: CoachPlan) {
        val hlc = localSync?.nextHlc()
        val planEntity: CoachPlanEntity = plan.toPlanEntity().let { entity ->
            if (hlc == null) entity else entity.copy(hlcUpdatedAt = hlc)
        }
        val taskEntities: List<CoachTaskEntity> = plan.tasks.map { task ->
            task.toTaskEntity().let { entity ->
                if (hlc == null) entity else entity.copy(hlcUpdatedAt = hlc)
            }
        }
        plans.insertPlanWithTasks(planEntity, taskEntities)
    }

    internal suspend fun appendExerciseTasks(plan: CoachPlan, tasks: List<CoachTask>): CoachPlan {
        if (tasks.isEmpty()) return plan
        val minutes = tasks.sumOf { it.targetValue ?: 0.0 }
        val updated = plan.copy(
            goals = plan.goals.map {
                if (it.module == LifestyleModule.Exercise) it.copy(targetValue = minutes) else it
            },
            tasks = plan.tasks + tasks,
        )
        val hlc = localSync?.nextHlc() ?: "0"
        val applied = plans.appendExerciseTasks(
            updated.toPlanEntity().copy(hlcUpdatedAt = hlc),
            tasks.map { it.toTaskEntity().copy(hlcUpdatedAt = hlc) },
        )
        return if (applied) updated else plan
    }

    suspend fun currentPlan(nowMillis: Long): CoachPlan? {
        val plan = plans.currentPlan(nowMillis) ?: return null
        val tasks = plans.tasksForPlan(plan.id)
        return plan.toDomain(tasks).lifestyleOnlyIfPersonalized(personalized.first())
    }

    // F12 owns exercise prescriptions once the user confirms the assessment. Retain the
    // original walk tasks for history and sync, but do not surface a competing plan.
    private fun CoachPlan.lifestyleOnlyIfPersonalized(enabled: Boolean): CoachPlan {
        return if (enabled) copy(tasks = tasks.filter { it.module != LifestyleModule.Exercise }) else this
    }

    suspend fun recentPlans(limit: Int): List<CoachPlan> {
        val planEntities = plans.recentPlans(limit)
        return planEntities.map { entity ->
            entity.toDomain(plans.tasksForPlan(entity.id))
        }
    }

    /**
     * Streams the current plan plus its tasks. Emits null until a plan exists.
     * The combined flow is the canonical observable used by [CoachViewModel].
     */
    fun observeCurrentPlan(nowMillis: Long): Flow<CoachPlan?> {
        return plans.observeCurrentPlan(nowMillis).flatMapLatest { plan ->
            if (plan == null) flowOf(null)
            else combine(plans.observeTasksForPlan(plan.id), personalized) { tasks, enabled ->
                plan.toDomain(tasks).lifestyleOnlyIfPersonalized(enabled)
            }
        }
    }

    suspend fun setTaskCompleted(taskId: String, completedAtMillis: Long?) {
        plans.setCompleted(taskId, completedAtMillis)
        // Bump the HLC so the completion propagates over incremental sync (QA #3).
        localSync?.stamp(SyncEntityType.COACH_TASK, taskId)
    }

    /** Move a task to a different day-of-week. Pass null to clear the override. */
    suspend fun moveTask(taskId: String, newDayOffset: Int?) {
        require(newDayOffset == null || newDayOffset in 0..6)
        plans.moveTask(taskId, newDayOffset)
        localSync?.stamp(SyncEntityType.COACH_TASK, taskId)
    }

    /** Mark a task skipped/un-skipped. Skipped tasks are excluded from the adherence denominator. */
    suspend fun markSkipped(taskId: String, skipped: Boolean) {
        plans.markSkipped(taskId, skipped)
        localSync?.stamp(SyncEntityType.COACH_TASK, taskId)
    }

    suspend fun adherenceForCurrentPlan(nowMillis: Long): List<Adherence> {
        val plan = plans.currentPlan(nowMillis) ?: return emptyList()
        return adherenceForPlan(plan.id)
    }

    suspend fun adherenceForPlan(planId: String): List<Adherence> {
        return plans.adherenceForPlan(planId).map { row ->
            Adherence(
                module = LifestyleModule.fromRaw(row.moduleRaw),
                completed = row.done,
                scheduled = row.total,
            )
        }
    }

    // ----- Sleep -----
    suspend fun upsertSleep(entry: SleepLogEntity) =
        sleeps.upsert(entry.copy(hlcUpdatedAt = localSync?.nextHlc() ?: entry.hlcUpdatedAt))
    suspend fun sleepForDay(dayStart: Long): SleepLogEntity? = sleeps.forDay(dayStart)
    suspend fun sleepRange(from: Long, to: Long): List<SleepLogEntity> = sleeps.range(from, to)
    fun observeSleepRange(from: Long, to: Long): Flow<List<SleepLogEntity>> = sleeps.observeRange(from, to)

    // ----- Diet -----
    suspend fun upsertDiet(entry: DietCheckEntity) =
        diets.upsert(entry.copy(hlcUpdatedAt = localSync?.nextHlc() ?: entry.hlcUpdatedAt))
    suspend fun dietForDay(dayStart: Long): DietCheckEntity? = diets.forDay(dayStart)
    suspend fun dietRange(from: Long, to: Long): List<DietCheckEntity> = diets.range(from, to)
    fun observeDietRange(from: Long, to: Long): Flow<List<DietCheckEntity>> = diets.observeRange(from, to)

    // ----- Medication doses -----
    suspend fun upsertDose(dose: MedicationDoseEntity) =
        medicationHistory?.recordDose(dose)
            ?: doses.upsertIfScheduled(dose.copy(hlcUpdatedAt = localSync?.nextHlc() ?: dose.hlcUpdatedAt))
    suspend fun dosesForDay(dayStart: Long): List<MedicationDoseEntity> = doses.forDay(dayStart)
    fun observeDosesForDay(dayStart: Long): Flow<List<MedicationDoseEntity>> = doses.observeForDay(dayStart)

    /**
     * Taken doses over the member's scheduled doses for the seven local dates
     * ending just before [until]. An unlogged dose still counts toward the
     * target. A discontinued schedule counts only until its last active time.
     */
    suspend fun medicationAdherence(memberId: String, until: Instant, zone: ZoneId): Float =
        medicationProgress(memberId, until, zone).ratio

    /** Share only aggregate counts with AI. No prescription names, reasons or dose text. */
    internal suspend fun medicationProgress(memberId: String, until: Instant, zone: ZoneId): MedicationProgress {
        val firstDay = until.minusMillis(1).atZone(zone).toLocalDate().minusDays(6)
        val from = firstDay.atStartOfDay(zone).toInstant().toEpochMilli()
        val rows = medicationSchedules.forAdherence(memberId, from)
        val history = revisions?.observeForMember(memberId)?.first().orEmpty()
        val targets = weeklyMedicationTargets(firstDay, zone, rows, history, until.toEpochMilli())
        if (targets.isEmpty()) return MedicationProgress(0, 0)
        val taken = if (history.isEmpty()) doses.countTakenInRange(memberId, from, until.toEpochMilli())
        else targets.takenCount(doses.observeForRange(from, until.toEpochMilli()).first())
        return MedicationProgress(taken.coerceAtMost(targets.size), targets.size)
    }

    /**
     * Per-medication weekly progress for the Coach module list. Each result
     * row carries `(medicationName, taken, scheduled)` so the Coach screen
     * can render one ModuleCard per active medication instead of one
     * aggregated "Medication X/Y" card.
     *
     * Scheduled times use the active prescription on each day of the week,
     * including previous times that were subsequently changed or removed.
     *
     * Medications with `scheduled = 0` (no firings this week) are filtered
     * out — listing them would only produce 0/0 noise. Users can still see
     * them in the manage screen.
     *
     * Scoped to [memberId] — the Coach home summary shows only the currently
     * selected member's medications, matching the medication manage/log screens
     * ([MedicationDao.observeForMember]). Using the household-wide
     * [MedicationDao.observeAll] here would surface another member's (or an
     * imported foreign-member) medication as an extra tile that the member-scoped
     * manage screen can neither show nor delete.
     *
     * Reactive: observes [MedicationDao.observeForMember] +
     * [MedicationScheduleDao.observeForMember] + [MedicationDoseDao.observeForRange]
     * so the Coach screen refreshes the moment the user toggles a Switch or
     * taps the notification "Mark as taken" action.
     */
    fun observeMedicationWeeklyProgressPerMed(
        weekStartDate: LocalDate,
        zone: ZoneId,
        memberId: String,
    ): Flow<List<MedicationPerMedProgress>> {
        val weekStartMillis = weekStartDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val weekEndMillis = weekStartDate.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
        return combine(
            medications.observeForMember(memberId),
            medicationSchedules.observeForMember(memberId),
            doses.observeForRange(weekStartMillis, weekEndMillis),
            revisions?.observeForMember(memberId) ?: flowOf(emptyList()),
        ) { meds, scheduleRows, doseRows, history ->
            val byMed = weeklyMedicationTargets(weekStartDate, zone, scheduleRows, history)
                .groupBy { it.slot.medicationId }
            val byMedLogs = doseRows.groupBy { it.medicationId }
            meds.map { med ->
                val targets = byMed[med.id].orEmpty()
                MedicationPerMedProgress(
                    medicationId = med.id,
                    medicationName = med.name,
                    taken = targets.takenCount(byMedLogs[med.id].orEmpty()),
                    scheduled = targets.size,
                )
            }.filter { it.scheduled > 0 }
        }
    }

    /**
     * Live weekly logging rows for the three non-Exercise module rings, in one
     * flow so the Coach screen's `combine` stays at five arms. Diet/Sleep
     * completion is *derived from the logged rows themselves* (like Exercise is
     * derived from sessions and Medication from doses) — the `coach_task`
     * `completedAtMillis` column is never set for Diet/Sleep, so deriving rings
     * from it left them permanently stuck at 0.
     *
     * Reactive: re-emits the instant the user logs diet/sleep or marks a dose,
     * because [observeMedicationWeeklyProgressPerMed], [DietDao.observeRange]
     * and [SleepDao.observeRange] are all Room-observed.
     */
    fun observeWeeklyLifestyleLogs(
        weekStartDate: LocalDate,
        zone: ZoneId,
        memberId: String,
    ): Flow<WeeklyLifestyleLogs> {
        val weekStartMillis = weekStartDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val weekEndMillis = weekStartDate.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
        return combine(
            observeMedicationWeeklyProgressPerMed(weekStartDate, zone, memberId),
            diets.observeRange(weekStartMillis, weekEndMillis),
            sleeps.observeRange(weekStartMillis, weekEndMillis),
        ) { perMed, dietRows, sleepRows ->
            WeeklyLifestyleLogs(perMed = perMed, dietDays = dietRows, sleepDays = sleepRows)
        }
    }

    companion object {
        /** Active schedules cover the week. Ended schedules retain their earlier targets. */
        fun countScheduledInWeek(
            schedules: List<MedicationScheduleEntity>,
            weekStartDate: LocalDate,
            zone: ZoneId = ZoneId.systemDefault(),
        ): Int = weeklyMedicationTargets(weekStartDate, zone, schedules, emptyList()).size

        /**
         * Pure ratio core of [medicationAdherence]: taken doses over the
         * schedule-derived weekly target, clamped to [0, 1]. 0f when nothing
         * is scheduled. Companion-level so it is unit-testable next to
         * [countScheduledInWeek].
         */
        fun medicationAdherenceRatio(taken: Int, scheduled: Int): Float =
            if (scheduled == 0) 0f else (taken.toFloat() / scheduled).coerceIn(0f, 1f)
    }
}

internal data class MedicationProgress(val taken: Int, val scheduled: Int) {
    val ratio: Float get() = CoachRepository.medicationAdherenceRatio(taken, scheduled)
}

data class MedicationPerMedProgress(
    val medicationId: String,
    val medicationName: String,
    val taken: Int,
    val scheduled: Int,
)

/**
 * Raw weekly logging rows for the non-Exercise module rings. Completion is
 * computed by the caller from these rows (Diet: a day counts when sodium isn't
 * "high"; Sleep: a day counts when duration ≥ the plan's sleep target).
 */
data class WeeklyLifestyleLogs(
    val perMed: List<MedicationPerMedProgress>,
    val dietDays: List<DietCheckEntity>,
    val sleepDays: List<SleepLogEntity>,
)
