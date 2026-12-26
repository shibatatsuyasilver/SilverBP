package com.silverbp.android.coach

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator

/**
 * Fires once per scheduled (day-of-week × time) instant. After posting the
 * notification, re-enqueues itself for the next matching instant via
 * [MedicationReminderScheduler.scheduleOne] — this is the canonical "alarm
 * style" pattern with WorkManager.
 *
 * Medication reminders are independent of the Coach master toggle — they fire
 * whenever an enabled schedule exists, even with Coach turned off (a BP app's
 * core feature). Deleted or disabled schedules and discontinued medications
 * return `success` without notifying or re-enqueuing.
 */
class MedicationReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getString(MedicationReminderScheduler.KEY_SCHEDULE_ID)
            ?: return Result.success()

        return runCatching {
            val db = ServiceLocator.database
            val schedule = db.medicationScheduleDao().findById(scheduleId)
            val med = schedule?.let { db.medicationDao().findById(it.medicationId) }
            if (schedule == null || med == null || !MedicationReminderScheduler.canRemind(schedule, med)) {
                CoachNotifier.cancelMedicationReminder(applicationContext, scheduleId)
                return@runCatching Result.success()
            }

            // Resolve the owning member so a non-owner family member's medication
            // is addressed by name (v18). A missing member row falls back to the
            // owner's unchanged copy; a blank displayName uses the "Me" string.
            val memberRow = db.medicationDoseDao()
                .memberForMedication(med.id)
            val ownerMedication = memberRow?.isOwner ?: true
            val memberName = memberRow?.displayName
                ?.ifBlank { applicationContext.getString(R.string.member_me) }
                .orEmpty()

            if (isStopped) return@runCatching Result.success()
            CoachNotifier.postMedicationReminder(
                applicationContext,
                med,
                schedule,
                ownerMedication = ownerMedication,
                memberName = memberName,
            )

            // Self-reschedule for the next matching instant. If this throws,
            // the cold-start sweep in SilverBpApplication.reconcileCoach will
            // re-enqueue on the next launch.
            MedicationReminderScheduler.scheduleOne(applicationContext, scheduleId)
            Result.success()
        }.getOrElse { t ->
            Log.w(TAG, "[MedReminder] worker failed; will retry")
            Result.retry()
        }
    }

    private companion object { const val TAG = "MedReminderWorker" }
}
