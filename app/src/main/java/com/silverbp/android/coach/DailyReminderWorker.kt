package com.silverbp.android.coach

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.silverbp.android.di.ServiceLocator
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZoneId

/**
 * Fires once per day (~06:30 local). Surfaces today's primary task as a
 * notification. If no plan exists for the current week (e.g. user opened the
 * app once last month), [CoachEngine.generateWeeklyPlan] runs synchronously
 * before posting so the notification body is real.
 *
 * Failure mode: when the user disabled coach in Settings or denied
 * POST_NOTIFICATIONS, we silently no-op.
 */
class DailyReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val s = runCatching { ServiceLocator.userSettings.flow.first() }.getOrNull()
        if (s?.enableCoach != true) return Result.success()
        // Honor the user's reminder prefs: master toggle + weekday mask. The
        // worker runs daily but skips notifying on excluded days. (Re-scheduling
        // moves the next-fire instant; this guard covers same-period edits and
        // the periodic 24h drift onto a now-excluded day.)
        if (!s.reminderEnabled) return Result.success()
        val todayDow = LocalDate.now(ZoneId.systemDefault()).dayOfWeek
        if (!DayOfWeekMask.contains(s.reminderDaysMask, todayDow)) return Result.success()

        return runCatching {
            val plan = ServiceLocator.coachEngine.ensureCurrentPlan()
            if ((ServiceLocator.trainingRepository.savedProfile()?.assessmentVersion ?: 0) > 0) {
                val review = ServiceLocator.weeklyTraining.load()
                val today = review.snapshot.today.toString()
                if (review.draft != null || review.active?.tasks?.any {
                        it.effectiveDate == today && it.statusRaw in setOf("planned", "partial")
                    } == true
                ) {
                    // A notification is not a launch surface. Recheck on the Coach tab.
                    CoachNotifier.postDailyReminder(applicationContext, body = null)
                    return@runCatching Result.success()
                }
            }
            val today = todayTaskOf(plan) ?: run {
                CoachNotifier.postDailyReminder(applicationContext, body = null)
                return@runCatching Result.success()
            }
            val safetyReason = ServiceLocator.workoutStartCoordinator.current().reasonRes
            val body = when {
                today.safetyHold -> applicationContext.getString(com.silverbp.android.R.string.coach_safety_hold_body)
                today.module == LifestyleModule.Exercise && safetyReason != null ->
                    applicationContext.getString(safetyReason)
                else -> today.title
            }
            CoachNotifier.postDailyReminder(applicationContext, body = body)
            Result.success()
        }.getOrElse { t ->
            Log.w(TAG, "[CoachDaily] worker failed; will retry")
            Result.retry()
        }
    }

    private suspend fun todayTaskOf(plan: CoachPlan): CoachTask? {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val sameDay = plan.tasksOn(today, zone)
        if (sameDay.none { it.module == LifestyleModule.Exercise }) return sameDay.firstOrNull()
        val sessions = ServiceLocator.exerciseRepository.observeRange(
            today.atStartOfDay(zone).toInstant(), today.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1),
        ).first()
        return plan.exerciseForDay(today, zone, plan.cardioCredits(sessions, today, zone))
    }

    private companion object { const val TAG = "CoachDailyWorker" }
}
