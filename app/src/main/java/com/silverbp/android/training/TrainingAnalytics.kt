package com.silverbp.android.training

import com.silverbp.android.coach.cardioCredits
import com.silverbp.android.coach.effectiveDayOffset
import com.silverbp.android.coach.startDate
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.exercise.trainingMillis
import com.silverbp.android.exercise.uniqueTrainingSessions
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

data class TrainingSnapshot(
    val today: LocalDate,
    val zone: ZoneId,
    val profile: TrainingProfileEntity,
    val safety: TrainingSafety,
    val report: TrainingReport,
    val checkin: TrainingCheckinEntity?,
    val sessions: List<FeedbackSession>,
    val currentPlan: WeeklyPlan? = null,
)

data class FeedbackSession(
    val startedAt: Long,
    val duration: Long,
    val feedback: TrainingFeedbackEntity,
    val rated: Boolean,
)

/** Input boundary for the screen. Authorization to start always goes through WorkoutStartCoordinator. */
interface TrainingData {
    fun changes(): Flow<Unit>
    suspend fun load(): TrainingSnapshot
    suspend fun saveProfile(profile: TrainingProfileEntity)
    suspend fun saveCheckin(checkin: TrainingCheckinEntity)
    suspend fun saveFeedback(feedback: TrainingFeedbackEntity)
    suspend fun deleteFeedback(type: String, id: String)
}

/** Every snapshot uses the same local calendar for task dates, sessions and check-ins. */
class TrainingAnalytics(
    private val repository: TrainingRepository,
    private val coordinator: WorkoutStartCoordinator,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneId: () -> ZoneId = ZoneId::systemDefault,
) : TrainingData {
    override fun changes() = repository.changes()
    override suspend fun saveProfile(profile: TrainingProfileEntity) { repository.saveProfile(profile) }
    override suspend fun saveCheckin(checkin: TrainingCheckinEntity) { repository.saveCheckin(checkin) }
    override suspend fun saveFeedback(feedback: TrainingFeedbackEntity) { repository.saveFeedback(feedback) }
    override suspend fun deleteFeedback(type: String, id: String) { repository.deleteFeedback(type, id) }

    override suspend fun load(): TrainingSnapshot = review().first

    internal suspend fun review(): Pair<TrainingSnapshot, TrainingHistory> = withContext(Dispatchers.Default) {
        val zone = zoneId()
        val now = clock.instant()
        val today = now.atZone(zone).toLocalDate()
        val from = today.with(DayOfWeek.MONDAY).minusWeeks(12).atStartOfDay(zone).toInstant()
        val profile = repository.profile()
        val safety = coordinator.current()
        val history = repository.history(from.toEpochMilli(), now.toEpochMilli() + 1, zone, safety)
        val result = analyze(history, profile, safety, today, zone)
        val proposed = TrainingProfileResolver.withSuggestions(profile, result.report)
        repository.saveSuggestions(profile, proposed)
        result.copy(profile = proposed) to history
    }

    internal companion object {
        fun analyze(
            history: TrainingHistory,
            profile: TrainingProfileEntity,
            safety: TrainingSafety,
            today: LocalDate,
            zone: ZoneId,
        ): TrainingSnapshot {
            val cardioAdherence = mutableMapOf<LocalDate, Double>()
            val strengthAdherence = mutableMapOf<LocalDate, Double>()
            val workouts = history.cardio.uniqueTrainingSessions()
            val byWeek = workouts.groupBy { it.startedAt.atZone(zone).toLocalDate().with(DayOfWeek.MONDAY) }
            val details = history.taskDetails.associateBy { it.taskId }
            // UI and Worker may both have created an older plan for a week. Match the DAO's current revision.
            val plans = history.plans.sortedWith(compareByDescending<com.silverbp.android.coach.CoachPlan> {
                it.generatedAtMillis
            }.thenByDescending { it.id }).distinctBy { it.startDate(zone) }
            for (plan in plans) {
                val start = plan.startDate(zone)
                val due = plan.tasks.distinctBy { it.id }.filter { task ->
                    val detail = details[task.id]
                    // A Coach move overrides the original date in the saved week snapshot.
                    task.effectiveDayOffset in 0..6 && start.plusDays(task.effectiveDayOffset.toLong()) <= today &&
                        !task.safetyHold && !task.skipped &&
                        detail?.statusRaw !in setOf("skipped", "cancelled", "safety_hold")
                }
                val cardio = plan.copy(tasks = due.filter { details[it.id]?.trainingTypeRaw != "strength" })
                val credits = cardio.cardioCredits(byWeek[start].orEmpty(), today, zone)
                if (credits.isNotEmpty()) {
                    cardioAdherence[start] = credits.count { it.completed }.toDouble() / credits.size
                }
                val strength = due.filter { details[it.id]?.trainingTypeRaw == "strength" }
                if (strength.isNotEmpty()) {
                    strengthAdherence[start] = strength.count {
                        it.completedAtMillis != null || details[it.id]?.statusRaw == "completed"
                    }.toDouble() / strength.size
                }
            }
            // Accepted F12 revisions replace the legacy walk schedule for the whole
            // week. Do not turn a rest day or a future task into an adherence failure.
            val byRevision = history.taskDetails.groupBy { it.trainingWeekId }
            for (week in history.officialWeeks.distinctBy { it.weekStartLocalDate }) {
                val monday = LocalDate.parse(week.weekStartLocalDate)
                val due = byRevision[week.id].orEmpty().filter { it.effectiveDate <= today.toString() }
                cardioAdherence.remove(monday)
                strengthAdherence.remove(monday)
                due.filter { it.trainingTypeRaw == "cardio" }.adherence()?.let { cardioAdherence[monday] = it }
                due.filter { it.trainingTypeRaw == "strength" }.adherence()?.let { strengthAdherence[monday] = it }
            }
            val report = TrainingLoadCalculator.analyze(
                today, zone, profile, workouts, history.strength, history.feedback, history.checkins,
                safety, cardioAdherence, strengthAdherence,
                previousCardioEnd = history.previousCardioEnd, previousStrengthEnd = history.previousStrengthEnd,
                officialWeeks = history.officialWeeks.map { LocalDate.parse(it.weekStartLocalDate) }.toSet(),
                tasks = history.officialWeeks.filter { it.ownerId == profile.ownerId }
                    .distinctBy { it.weekStartLocalDate }.flatMap { byRevision[it.id].orEmpty() },
                recentSafetyFlag = history.recentBpFlag || history.taskDetails.any {
                    it.effectiveDate in today.with(DayOfWeek.MONDAY).minusWeeks(2).toString()..today.toString() &&
                        (it.statusRaw == "safety_hold" || it.safetyReasonRaw?.startsWith("hold:") == true)
                },
            )
            val feedback = history.feedback.associateBy { it.sessionType to it.sessionId }
            fun session(type: String, id: String, start: Long, duration: Long, difficulty: String? = null): FeedbackSession {
                val existing = feedback[type to id]
                return FeedbackSession(
                    start, duration,
                    existing ?: TrainingFeedbackEntity(type, id, difficultyRaw = difficulty),
                    existing != null,
                )
            }
            val sessions = workouts.map {
                session("cardio", it.id.toString(), it.startedAt.toEpochMilli(), it.trainingMillis)
            } + history.strength.map {
                session("strength", it.id, it.startedAt, (it.endedAt - it.startedAt).coerceAtLeast(0), it.difficulty?.raw)
            }
            return TrainingSnapshot(
                today, zone, profile, safety, report,
                history.checkins.firstOrNull { it.localDate == today.toString() },
                sessions.sortedByDescending { it.startedAt },
                history.officialWeeks.firstOrNull {
                    it.ownerId == profile.ownerId && it.weekStartLocalDate == today.with(DayOfWeek.MONDAY).toString()
                }?.let { it.plan(byRevision[it.id].orEmpty()) },
            )
        }
    }
}
