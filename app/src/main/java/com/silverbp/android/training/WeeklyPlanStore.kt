package com.silverbp.android.training

import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.sync.LocalSyncWriter
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class WeekDecision(
    val cardio: LoadAdjustment,
    val strength: LoadAdjustment,
    val preference: AdjustmentKind?,
    val previousMinutes: Int,
    val previousSets: Int,
    /** Confirmed day and duration constraints apply to later edits of this week only. */
    val limits: TrainingIntent? = null,
)

private val weekJson = Json { ignoreUnknownKeys = true }

internal fun TrainingWeekEntity.decision(): WeekDecision? = try {
    weekJson.decodeFromString<WeekDecision>(baselineSummaryJson)
} catch (_: IllegalArgumentException) {
    null
}

internal fun TrainingWeekEntity.plan(tasks: List<TrainingTaskDetailEntity>): WeeklyPlan {
    val decision = decision()
    val reasons = try {
        weekJson.decodeFromString<List<String>>(reasonCodesJson)
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
    val maintain = LoadAdjustment(AdjustmentKind.MAINTAIN)
    return WeeklyPlan(this, tasks, reasons, decision?.cardio ?: maintain, decision?.strength ?: maintain)
}

internal data class WeekRevisions(
    val monday: LocalDate,
    val revision: Int,
    val active: WeeklyPlan?,
    val draft: WeeklyPlan?,
) {
    fun fixed(today: LocalDate) = active?.tasks.orEmpty().filter {
        it.manualLocked || it.effectiveDate < today.toString() || it.statusRaw in setOf("completed", "partial", "skipped", "safety_hold")
    }

    /** Only the current draft may change status in place. All other edits are new revisions. */
    fun permits(owner: String, plan: WeeklyPlan): Boolean {
        val week = plan.week
        if (week.ownerId != owner || week.weekStartLocalDate != monday.toString() ||
            week.id == active?.week?.id || week.statusRaw !in setOf("accepted", "draft") ||
            plan.tasks.any { it.trainingWeekId != week.id }
        ) return false
        if (draft != null && week.id == draft.week.id) {
            return plan.accepted && week.acceptedAt != null &&
                plan == draft.copy(week = draft.week.copy(statusRaw = "accepted", acceptedAt = week.acceptedAt))
        }
        return week.revision == revision + 1
    }

    fun create(
        snapshot: TrainingSnapshot,
        schedule: WeeklySchedule,
        preference: AdjustmentKind?,
        coachPlanId: String,
        now: Long,
        accepted: Boolean,
        limits: TrainingIntent? = null,
    ): WeeklyPlan {
        val id = UUID.randomUUID().toString()
        val tasks = schedule.tasks.mapIndexed { index, task ->
            task.copy(taskId = "$id:$index", trainingWeekId = id, updatedAt = now)
        }
        val scheduled = tasks.filter { it.statusRaw !in setOf("skipped", "cancelled", "safety_hold") }
        val previous = snapshot.report.weeks.find { it.weekStart == monday.minusWeeks(1) }
        val decision = WeekDecision(
            schedule.cardio, schedule.strength, preference,
            previous?.cardioMinutes?.toInt() ?: 0, previous?.effectiveSets ?: 0, limits,
        )
        return TrainingWeekEntity(
            id = id,
            ownerId = snapshot.profile.ownerId,
            coachPlanId = coachPlanId,
            weekStartLocalDate = monday.toString(),
            zoneId = snapshot.zone.id,
            revision = revision + 1,
            statusRaw = if (accepted) "accepted" else "draft",
            trainingStateRaw = when {
                !snapshot.safety.canProgress -> "recovery"
                schedule.adjustment == AdjustmentKind.RESTART -> "returning"
                schedule.adjustment == AdjustmentKind.DELOAD -> "deload"
                else -> "normal"
            },
            adjustmentRaw = schedule.adjustment.name.lowercase(),
            safetyStateRaw = snapshot.safety.name.lowercase(),
            cardioTargetMinutes = scheduled.filter { it.trainingTypeRaw == "cardio" }.sumOf { it.targetMinutes ?: 0 },
            strengthTargetSets = scheduled.sumOf { it.targetSets ?: 0 },
            targetLoadAu = scheduled.takeIf { it.isNotEmpty() && it.all { task -> task.targetLoadAu != null } }
                ?.sumOf { checkNotNull(it.targetLoadAu) },
            baselineSummaryJson = weekJson.encodeToString(decision),
            reasonCodesJson = weekJson.encodeToString(schedule.reasons),
            ruleVersion = 2,
            acceptedAt = now.takeIf { accepted },
            createdAt = now,
        ).plan(tasks)
    }
}

/** Ignore only revision-local identity and write timestamps when comparing snapshots. */
internal fun TrainingTaskDetailEntity.content() =
    copy(taskId = "", trainingWeekId = "", updatedAt = 0, hlcUpdatedAt = "0")

internal fun WeeklyPlan.sameProposal(fresh: WeeklySchedule): Boolean =
    cardio == fresh.cardio && strength == fresh.strength &&
        tasks.groupingBy { it.content() }.eachCount() == fresh.tasks.groupingBy { it.content() }.eachCount()

/**
 * A revision owns a distinct task graph. The historical status/snapshot stays intact,
 * while the unique session links follow credited tasks into the new official revision.
 */
internal fun WeeklyPlan.transfersTo(replacement: WeeklyPlan): Map<String, String>? {
    val available = replacement.tasks.toMutableList()
    val transfers = mutableMapOf<String, String>()
    for (task in tasks.filter { it.statusRaw == "completed" || it.statusRaw == "partial" }) {
        val index = available.indexOfFirst { it.content() == task.content() }
        if (index < 0) return null
        transfers[task.taskId] = available.removeAt(index).taskId
    }
    return transfers
}

internal class WeeklyPlanStore(private val db: SilverBpDatabase, private val localSync: LocalSyncWriter?) {
    private val dao = db.trainingDao()

    suspend fun read(owner: String, monday: LocalDate) = db.withGatedTransaction { revisions(owner, monday) }

    private suspend fun revisions(owner: String, monday: LocalDate): WeekRevisions {
        val rows = dao.revisions(owner, monday.toString())
        suspend fun find(status: String) = rows.firstOrNull { it.statusRaw == status }?.let {
            it.plan(dao.tasks(owner, it.id))
        }
        return WeekRevisions(monday, rows.firstOrNull()?.revision ?: 0, find("accepted"), find("draft"))
    }

    /** Reject stale previews, including completion changes that do not increment the revision. */
    suspend fun publish(
        before: WeekRevisions,
        profile: TrainingProfileEntity,
        plan: WeeklyPlan,
    ): Boolean = db.withGatedTransaction {
        val owner = profile.ownerId
        val latest = dao.profile(owner) ?: return@withGatedTransaction false
        val sameProfile = latest.copy(updatedAt = profile.updatedAt, hlcUpdatedAt = profile.hlcUpdatedAt) == profile
        if (!before.permits(owner, plan) || !sameProfile ||
            revisions(owner, before.monday) != before
        ) {
            return@withGatedTransaction false
        }
        persist(before, plan)
    }

    /** Keep the original v28 import/write API subject to the same credit-preservation rules. */
    suspend fun append(plan: WeeklyPlan) = db.withGatedTransaction {
        val before = revisions(plan.week.ownerId, LocalDate.parse(plan.week.weekStartLocalDate))
        require(plan.week.revision > before.revision && plan.week.id != before.draft?.week?.id)
        require(persist(before, plan))
    }

    private suspend fun persist(before: WeekRevisions, plan: WeeklyPlan): Boolean {
        val owner = plan.week.ownerId
        val date = before.monday.toString()
        val accepting = plan.week.id == before.draft?.week?.id
        val transfers = if (plan.accepted && before.active != null) {
            before.active.transfersTo(plan) ?: return false
        } else emptyMap()
        // One HLC group keeps the revision, its snapshots and transferred
        // workout credits together across incremental batch boundaries.
        val hlc = localSync?.nextHlc() ?: "0"
        val week = plan.week.copy(hlcUpdatedAt = hlc)
        val tasks = plan.tasks.map { it.copy(hlcUpdatedAt = hlc) }
        if (plan.accepted) dao.supersedeActive(owner, date, hlc)
        if (accepting) {
            dao.updateWeek(week)
            // Include the snapshots even when this peer never saw the draft.
            dao.updateTasks(tasks)
        } else {
            if (plan.accepted || plan.week.statusRaw == "draft") dao.supersedeDrafts(owner, date, hlc)
            dao.saveWeek(week)
            dao.saveTasks(tasks)
        }
        for ((from, to) in transfers) dao.transferAllocations(from, to, hlc)
        return true
    }
}
