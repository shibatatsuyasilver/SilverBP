package com.silverbp.android.coach

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.silverbp.android.di.ServiceLocator
import kotlinx.coroutines.flow.first

/** Monday review. Never accept a draft or persist permission to start in the background. */
class WeeklyReportWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val s = runCatching { ServiceLocator.userSettings.flow.first() }.getOrNull()
        if (s?.enableCoach != true) return Result.success()

        return runCatching {
            ServiceLocator.coachEngine.ensureCurrentPlan()
            val personalized = (ServiceLocator.trainingRepository.savedProfile()?.assessmentVersion ?: 0) > 0
            if (personalized) ServiceLocator.weeklyTraining.load()
            CoachNotifier.postWeeklyReport(applicationContext, personalized)
            Result.success()
        }.getOrElse { t ->
            Log.w(TAG, "[CoachWeekly] worker failed; will retry")
            Result.retry()
        }
    }

    private companion object { const val TAG = "CoachWeeklyWorker" }
}
