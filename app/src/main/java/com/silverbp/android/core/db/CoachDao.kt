package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Plan-week length in millis, the upper bound of the current-plan window.
 * `weekStart` is the local-midnight Monday instant (see
 * `CoachEngine.generateWeeklyPlan`), so a plan is "current" only while
 * `weekStart <= now < weekStart + 7d`. Without the upper bound the most
 * recent plan matched forever and a weeks-old plan kept rendering its
 * Sunday task as "today" instead of letting regeneration kick in.
 */
private const val PLAN_WEEK_MILLIS: Long = 7L * 24 * 60 * 60 * 1000

/**
 * Aggregate row used by [CoachPlanDao.adherenceForRange]. `total` and `done`
 * are SQL counts so we never store an Adherence entity.
 */
data class CoachAdherenceRow(
    val moduleRaw: String,
    val total: Int,
    val done: Int,
)

/**
 * Owning-member identity for a medication, resolved by [MedicationDoseDao.memberForMedication]
 * (v18). The reminder notification needs the member's [displayName] to address a
 * non-owner family member's medication by name; [isOwner] selects between the
 * owner's unchanged copy and the per-member copy. `displayName` may be blank
 * (the owner's UI fallback) — callers substitute the localized "Me" string.
 */
data class MedicationMemberRow(
    val displayName: String,
    val isOwner: Boolean,
)

@Dao
interface CoachPlanDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlan(plan: CoachPlanEntity)

    // Sync applies tasks independently. Only a full local plan save replaces them all.
    @Upsert
    suspend fun mergePlan(plan: CoachPlanEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTasks(tasks: List<CoachTaskEntity>)

    /**
     * Atomic plan-with-tasks insert. Tasks reference the plan via FK so we
     * insert the plan first; both rows fail or persist together.
     */
    @Transaction
    suspend fun insertPlanWithTasks(plan: CoachPlanEntity, tasks: List<CoachTaskEntity>) {
        insertPlan(plan)
        insertTasks(tasks)
    }

    /**
     * A safety hold may leave the plan without exercise rows. A concurrent sync
     * or worker may have filled them in since the initial check. Recheck inside
     * the transaction and upsert the header to preserve existing lifestyle rows.
     */
    @Transaction
    suspend fun appendExerciseTasks(updated: CoachPlanEntity, tasks: List<CoachTaskEntity>): Boolean {
        val current = findPlanById(updated.id) ?: return false
        if (current.generatedAt != updated.generatedAt || current.weekStart != updated.weekStart) return false
        if (tasksForPlan(updated.id).any { it.moduleRaw == "ex" }) return false
        require(tasks.isNotEmpty() && tasks.all { it.planId == updated.id && it.moduleRaw == "ex" })
        mergePlan(current.copy(goalsJson = updated.goalsJson, hlcUpdatedAt = updated.hlcUpdatedAt))
        insertTasks(tasks)
        return true
    }

    @Query(
        "SELECT * FROM coach_plan " +
            "WHERE weekStart <= :nowMillis AND :nowMillis < weekStart + $PLAN_WEEK_MILLIS " +
            "ORDER BY weekStart DESC, generatedAt DESC, id DESC LIMIT 1"
    )
    fun observeCurrentPlan(nowMillis: Long): Flow<CoachPlanEntity?>

    @Query(
        "SELECT * FROM coach_plan " +
            "WHERE weekStart <= :nowMillis AND :nowMillis < weekStart + $PLAN_WEEK_MILLIS " +
            "ORDER BY weekStart DESC, generatedAt DESC, id DESC LIMIT 1"
    )
    suspend fun currentPlan(nowMillis: Long): CoachPlanEntity?

    @Query("SELECT * FROM coach_plan ORDER BY weekStart DESC, generatedAt DESC, id DESC LIMIT :limit")
    suspend fun recentPlans(limit: Int): List<CoachPlanEntity>

    @Query("SELECT * FROM coach_task WHERE planId = :planId ORDER BY COALESCE(movedDayOffset, dayOffset), dayOffset, id")
    fun observeTasksForPlan(planId: String): Flow<List<CoachTaskEntity>>

    @Query("SELECT * FROM coach_task WHERE planId = :planId ORDER BY COALESCE(movedDayOffset, dayOffset), dayOffset, id")
    suspend fun tasksForPlan(planId: String): List<CoachTaskEntity>

    @Query("UPDATE coach_task SET completedAt = :ts WHERE id = :id")
    suspend fun setCompleted(id: String, ts: Long?)

    @Query("UPDATE coach_task SET movedDayOffset = :newDay, completedAt = NULL WHERE id = :id")
    suspend fun moveTask(id: String, newDay: Int?)

    @Query("UPDATE coach_task SET skipped = :skipped, completedAt = NULL WHERE id = :id")
    suspend fun markSkipped(id: String, skipped: Boolean)

    @Query(
        """
        SELECT moduleRaw AS moduleRaw,
               COUNT(*) AS total,
               SUM(CASE WHEN completedAt IS NOT NULL THEN 1 ELSE 0 END) AS done
          FROM coach_task
         WHERE planId = :planId AND skipped = 0 AND safetyHold = 0
           AND COALESCE(movedDayOffset, dayOffset) BETWEEN 0 AND 6
         GROUP BY moduleRaw
        """
    )
    suspend fun adherenceForPlan(planId: String): List<CoachAdherenceRow>

    /** Bulk reads used by cross-device sync. Plans first, then their tasks. */
    @Query("SELECT * FROM coach_plan ORDER BY weekStart ASC")
    suspend fun listAllPlans(): List<CoachPlanEntity>

    @Query("SELECT * FROM coach_task ORDER BY planId, dayOffset ASC")
    suspend fun listAllTasks(): List<CoachTaskEntity>

    @Query("SELECT * FROM coach_plan WHERE id = :id")
    suspend fun findPlanById(id: String): CoachPlanEntity?

    @Query("SELECT * FROM coach_task WHERE id = :id")
    suspend fun findTaskById(id: String): CoachTaskEntity?
}

@Dao
interface SleepDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SleepLogEntity)

    @Query("SELECT * FROM sleep_log WHERE dayStart = :dayStart")
    suspend fun forDay(dayStart: Long): SleepLogEntity?

    @Query("SELECT * FROM sleep_log WHERE dayStart >= :from AND dayStart < :to ORDER BY dayStart ASC")
    fun observeRange(from: Long, to: Long): Flow<List<SleepLogEntity>>

    @Query("SELECT * FROM sleep_log WHERE dayStart >= :from AND dayStart < :to ORDER BY dayStart ASC")
    suspend fun range(from: Long, to: Long): List<SleepLogEntity>

    @Query("SELECT * FROM sleep_log ORDER BY dayStart ASC")
    suspend fun listAll(): List<SleepLogEntity>
}

@Dao
interface DietDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: DietCheckEntity)

    @Query("DELETE FROM diet_check WHERE dayStart = :dayStart AND sourceRaw = 'food'")
    suspend fun deleteFoodForDay(dayStart: Long)

    @Upsert
    suspend fun upsertTombstone(tombstone: TombstoneEntity)

    /** A food deletion may arrive at a peer before the old rollup itself. */
    @Transaction
    suspend fun clearFoodRollup(dayStart: Long, tombstone: TombstoneEntity?) {
        val existing = forDay(dayStart)
        if (existing != null && existing.sourceRaw != "food") return
        deleteFoodForDay(dayStart)
        if (tombstone != null) upsertTombstone(tombstone)
    }

    /** A peer's automatic rollup cannot replace an explicit diet entry. */
    @Transaction
    suspend fun upsertFoodRollup(entry: DietCheckEntity) {
        if (forDay(entry.dayStart)?.sourceRaw != "manual") upsert(entry)
    }

    @Query("SELECT * FROM diet_check WHERE dayStart = :dayStart")
    suspend fun forDay(dayStart: Long): DietCheckEntity?

    @Query("SELECT * FROM diet_check WHERE dayStart >= :from AND dayStart < :to ORDER BY dayStart ASC")
    fun observeRange(from: Long, to: Long): Flow<List<DietCheckEntity>>

    @Query("SELECT * FROM diet_check WHERE dayStart >= :from AND dayStart < :to ORDER BY dayStart ASC")
    suspend fun range(from: Long, to: Long): List<DietCheckEntity>

    @Query("SELECT * FROM diet_check ORDER BY dayStart ASC")
    suspend fun listAll(): List<DietCheckEntity>
}

@Dao
interface MedicationDoseDao {
    /** Import may restore logs for schedules that have ended or been removed. */
    @Upsert
    suspend fun upsert(dose: MedicationDoseEntity)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM medication_schedule s JOIN medication m ON m.id = s.medicationId " +
            "WHERE s.id = :scheduleId AND m.id = :medicationId AND s.enabled = 1 AND s.endedAt IS NULL " +
            "AND m.discontinuedAt IS NULL AND m.pausedAt IS NULL)"
    )
    suspend fun isScheduled(medicationId: String, scheduleId: String): Boolean

    /** Ignore a stale UI toggle or notification tap, even if it races with removal. */
    @Transaction
    suspend fun upsertIfScheduled(dose: MedicationDoseEntity) {
        val scheduleId = dose.scheduleId ?: return
        if (isScheduled(dose.medicationId, scheduleId)) upsert(dose)
    }

    @Query("SELECT * FROM medication_dose WHERE dayStart = :dayStart ORDER BY scheduledHour ASC, scheduledMinute ASC")
    fun observeForDay(dayStart: Long): Flow<List<MedicationDoseEntity>>

    @Query("SELECT * FROM medication_dose WHERE dayStart = :dayStart ORDER BY scheduledHour ASC, scheduledMinute ASC")
    suspend fun forDay(dayStart: Long): List<MedicationDoseEntity>

    @Query("SELECT * FROM medication_dose WHERE dayStart >= :from AND dayStart < :to ORDER BY dayStart ASC")
    fun observeForRange(from: Long, to: Long): Flow<List<MedicationDoseEntity>>

    @Query(
        """
        SELECT COUNT(*) FROM medication_dose d JOIN medication m ON m.id = d.medicationId
         WHERE m.memberId = :memberId AND d.dayStart >= :from AND d.dayStart < :to AND d.taken = 1
        """
    )
    suspend fun countTakenInRange(memberId: String, from: Long, to: Long): Int

    /**
     * Bulk read used by the cross-device sync source. Ordered by dayStart so
     * paginated peers see deterministic ordering.
     */
    @Query("SELECT * FROM medication_dose ORDER BY dayStart ASC, scheduledHour ASC, scheduledMinute ASC")
    suspend fun all(): List<MedicationDoseEntity>

    @Query("SELECT COUNT(*) FROM medication_dose")
    suspend fun count(): Int

    @Query("SELECT * FROM medication_dose WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): MedicationDoseEntity?

    /** Preferred sync dedup lookup once scheduleId is present on the payload. */
    @Query(
        "SELECT * FROM medication_dose " +
            "WHERE dayStart = :dayStart AND medicationId = :medicationId AND scheduleId = :scheduleId " +
            "LIMIT 1"
    )
    suspend fun findBySchedule(
        dayStart: Long,
        medicationId: String,
        scheduleId: String,
    ): MedicationDoseEntity?

    /** Content-key dedup lookup for pre-scheduleId peers. */
    @Query(
        "SELECT * FROM medication_dose " +
            "WHERE dayStart = :dayStart AND medicationId = :medicationId " +
            "AND scheduledHour = :scheduledHour AND scheduledMinute = :scheduledMinute " +
            "LIMIT 1"
    )
    suspend fun findByContent(
        dayStart: Long,
        medicationId: String,
        scheduledHour: Int,
        scheduledMinute: Int,
    ): MedicationDoseEntity?

    /**
     * Resolve a medication to its owning member's display identity (v18) so the
     * reminder notification can address a family member's medication by name.
     * Returns null only if the medication or its member row is missing; callers
     * then fall back to the owner's unchanged copy.
     */
    @Query(
        "SELECT m.displayName AS displayName, m.isOwner AS isOwner " +
            "FROM medication med JOIN member m ON m.id = med.memberId " +
            "WHERE med.id = :medicationId LIMIT 1"
    )
    suspend fun memberForMedication(medicationId: String): MedicationMemberRow?
}
