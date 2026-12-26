package com.silverbp.android.training

import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/** UI and the Monday worker use the same owner-scoped, offline review and draft path. */
class WeeklyTrainingCoordinator(
    db: SilverBpDatabase,
    private val repository: TrainingRepository,
    private val analytics: TrainingAnalytics,
    private val safety: WorkoutStartCoordinator,
    private val routines: suspend (TrainingHistory) -> TrainingRoutines,
    private val coachPlanId: suspend (LocalDate, TrainingSnapshot) -> String,
    private val clock: Clock = Clock.systemUTC(),
) : WeeklyTrainingData {
    private val plans = WeeklyPlanStore(db)

    override fun changes(): Flow<Unit> = combine(repository.changes(), flow {
        while (true) {
            emit(Unit)
            delay(60_000)
        }
    }) { _, _ -> Unit }

    private inner class Review(val snapshot: TrainingSnapshot, val history: TrainingHistory) {
        val monday = snapshot.today.with(DayOfWeek.MONDAY)
        val owner = snapshot.profile.ownerId
        val enabled = snapshot.profile.assessmentVersion > 0
        val canSchedule = snapshot.canSchedule

        suspend fun generator(date: LocalDate, preference: AdjustmentKind? = null) =
            WeeklyScheduleGenerator(snapshot.withPreference(preference), date, history, routines(history))

        suspend fun publish(before: WeekRevisions, plan: WeeklyPlan): Boolean {
            // Do not commit a calculation made while safety, owner or local day was changing.
            if (clock.instant().atZone(snapshot.zone).toLocalDate() != snapshot.today ||
                safety.current() != snapshot.safety || repository.savedProfile()?.ownerId != owner
            ) return false
            return plans.publish(before, snapshot.profile, plan)
        }

        suspend fun draft(before: WeekRevisions, preference: AdjustmentKind?): Boolean {
            if (!canSchedule) return false
            val proposal = generator(before.monday, preference).generate(before.fixed(snapshot.today))
            if (proposal.adjustment == AdjustmentKind.SAFETY_HOLD) return false
            val lifestyle = before.active?.week?.coachPlanId ?: before.draft?.week?.coachPlanId
                ?: coachPlanId(before.monday, snapshot)
            val plan = before.create(snapshot, proposal, preference, lifestyle, clock.millis(), accepted = false)
            return publish(before, plan)
        }
    }

    private suspend fun review(): Review {
        val (snapshot, history) = analytics.review()
        return Review(snapshot, history)
    }

    override suspend fun load(): WeeklyOverview = withContext(Dispatchers.Default) {
        val review = review()
        with(review) {
            if (!enabled) return@withContext WeeklyOverview(snapshot)
            var current = plans.read(owner, monday)
            val needsReview = current.active?.let { plan -> plan.tasks.any { plan.needsReduction(snapshot, it) } } ?: true
            if (canSchedule && needsReview && current.draft == null) {
                draft(current, null)
                current = plans.read(owner, monday)
            }
            val next = plans.read(owner, monday.plusWeeks(1))
            val previous = plans.read(owner, monday.minusWeeks(1))
            val alternatives = current.active?.let { active ->
                val generator = generator(monday)
                active.tasks.associate { it.taskId to generator.alternatives(active.tasks, it.taskId) }
            }.orEmpty()
            WeeklyOverview(snapshot, current.active, current.draft, next.draft ?: next.active, previous.active, alternatives)
        }
    }

    override suspend fun generate(nextWeek: Boolean, preference: AdjustmentKind?): Boolean = withContext(Dispatchers.Default) {
        if (preference != null && preference != AdjustmentKind.MAINTAIN && preference != AdjustmentKind.DELOAD) {
            return@withContext false
        }
        with(review()) {
            draft(plans.read(owner, if (nextWeek) monday.plusWeeks(1) else monday), preference)
        }
    }

    override suspend fun accept(weekId: String): Boolean = withContext(Dispatchers.Default) {
        with(review()) {
            if (!canSchedule) return@withContext false
            val current = plans.read(owner, monday)
            val before = if (current.draft?.week?.id == weekId) current else plans.read(owner, monday.plusWeeks(1))
            val draft = before.draft?.takeIf { it.week.id == weekId && it.tasks.isNotEmpty() }
                ?: return@withContext false
            // Never silently substitute a different dose, date or routine at confirmation.
            val generator = generator(before.monday, draft.week.decision()?.preference)
            val fresh = generator.generate(before.fixed(snapshot.today))
            if (!draft.sameProposal(fresh) || !generator.feasible(draft.tasks)) return@withContext false
            publish(before, draft.copy(week = draft.week.copy(statusRaw = "accepted", acceptedAt = clock.millis())))
        }
    }

    override suspend fun revise(
        taskId: String,
        action: ScheduleAction,
        expected: TrainingTaskDetailEntity?,
    ): Boolean = withContext(Dispatchers.Default) {
        with(review()) {
            if (!enabled || (!canSchedule && action != ScheduleAction.SKIP)) return@withContext false
            val before = plans.read(owner, monday)
            val active = before.active ?: return@withContext false
            val revised = generator(monday).revise(active.tasks, taskId, action) ?: return@withContext false
            if (expected != null && revised.single { it.taskId == taskId } != expected) return@withContext false
            val schedule = WeeklySchedule(revised, (active.reasons + "revised").distinct(), active.cardio, active.strength)
            publish(before, before.create(snapshot, schedule, null, active.week.coachPlanId, clock.millis(), accepted = true))
        }
    }

    override suspend fun respond(cardio: Boolean, accept: Boolean, expected: String?): Boolean {
        val latest = analytics.load()
        if (!latest.safety.canProgress || latest.report.safetyHold) return false
        val pending = if (cardio) latest.profile.pendingCardioLevel else latest.profile.pendingStrengthLevel
        if (pending == null || pending != expected) return false
        val changed = TrainingProfileResolver.respond(latest.profile, cardio, accept, clock.millis())
        if (changed == latest.profile || !safety.current().canProgress) return false
        repository.saveProfile(changed)
        return true
    }

    /** Called immediately before WorkoutStartCoordinator.authorize. This cannot grant clearance. */
    suspend fun startableTask(taskId: String): TrainingTaskDetailEntity? = withContext(Dispatchers.Default) {
        with(review()) {
            if (!canSchedule) return@withContext null
            val active = plans.read(owner, monday).active ?: return@withContext null
            val task = active.tasks.singleOrNull { it.taskId == taskId } ?: return@withContext null
            if (task.effectiveDate != snapshot.today.toString() || !task.permittedBy(snapshot.safety) ||
                task.statusRaw != "planned" && !(task.statusRaw == "partial" && task.trainingTypeRaw == "cardio")
            ) return@withContext null
            if (active.needsReduction(snapshot, task) || !generator(monday).compatible(task)) return@withContext null
            val remaining = TrainingCalendar(snapshot, monday, history).Remaining(active.tasks - task)
            if (task.statusRaw == "planned") {
                if (!remaining.fits(task, snapshot.today)) return@withContext null
            } else {
                val credited = repository.matches(taskId).sumOf { it.matchedMinutes ?: 0.0 }
                val minutes = task.targetMinutes ?: return@withContext null
                if (credited <= 0 || credited >= minutes * 0.8 ||
                    minutes - kotlin.math.ceil(credited) > remaining.free.getValue(snapshot.today)
                ) return@withContext null
            }
            if (task.trainingTypeRaw == "strength") {
                // Dates alone cannot guarantee 48 elapsed hours after a late workout.
                val cutoff = clock.instant().minus(48, ChronoUnit.HOURS).toEpochMilli()
                if (history.strength.any { workout ->
                        workout.endedAt > cutoff && workout.items.any { it.second.any(StrengthVolumeCalculator::effective) }
                    }
                ) return@withContext null
            }
            task
        }
    }
}

/** A user may decline an increase or ask for less, never override a stricter decision. */
internal fun TrainingSnapshot.withPreference(preference: AdjustmentKind?): TrainingSnapshot {
    fun ModalityReport.adjusted(): ModalityReport {
        val requested = when {
            preference == AdjustmentKind.DELOAD && adjustment.kind !in
                setOf(AdjustmentKind.SAFETY_HOLD, AdjustmentKind.RESTART) ->
                LoadAdjustment(AdjustmentKind.DELOAD, -30.0).takeIf { it.percent < adjustment.percent }
            preference == AdjustmentKind.MAINTAIN && adjustment.kind == AdjustmentKind.PROGRESS ->
                LoadAdjustment(AdjustmentKind.MAINTAIN)
            else -> null
        }
        return requested?.let { copy(adjustment = it) } ?: this
    }
    return copy(report = report.copy(cardio = report.cardio.adjusted(), strength = report.strength.adjusted()))
}
