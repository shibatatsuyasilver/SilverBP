package com.silverbp.android.sync

import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingTaskSessionEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.settings.ExperienceLevel
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

// Owner-only wire fields. Keep tags stable and explicit so adding a Room column never
// implicitly adds it to backups. Neither coach consent nor AI requests belong here.
private fun String?.wire() = this?.let { SyncValue.Text(it) } ?: SyncValue.Null
private fun Long?.wire() = this?.let { SyncValue.Int64(it) } ?: SyncValue.Null
private fun Int?.wire() = this?.toLong().wire()
private fun Double?.wire() = this?.let { SyncValue.Double(it) } ?: SyncValue.Null
private fun Boolean.wire() = SyncValue.Bool(this)

/** Shared by F04 preview and application. Optional means absent or null, never the wrong type. */
private class Fields(val row: SyncRecord) {
    private fun value(tag: Int) = row.payload[tag]?.takeUnless { it === SyncValue.Null }
    private inline fun <reified T : SyncValue> optional(tag: Int) =
        value(tag)?.let { requireNotNull(it as? T) }
    fun textOrNull(tag: Int) = optional<SyncValue.Text>(tag)?.value
    fun text(tag: Int) = requireNotNull(textOrNull(tag))
    fun id(tag: Int) = text(tag).also { require(it.isNotBlank()) }
    fun longOrNull(tag: Int) = optional<SyncValue.Int64>(tag)?.value
    fun long(tag: Int) = requireNotNull(longOrNull(tag))
    fun intOrNull(tag: Int) = longOrNull(tag)?.let {
        require(it in Int.MIN_VALUE..Int.MAX_VALUE)
        it.toInt()
    }
    fun int(tag: Int) = requireNotNull(intOrNull(tag))
    fun rating(tag: Int) = intOrNull(tag)?.also { require(it in 0..10) }
    fun amount(tag: Int) = optional<SyncValue.Double>(tag)?.value?.also { require(it.isFinite() && it >= 0) }
    fun bool(tag: Int) = requireNotNull(optional<SyncValue.Bool>(tag)).value
    fun date(tag: Int) = text(tag).also { LocalDate.parse(it) }
    fun zone(tag: Int) = text(tag).also { ZoneId.of(it) }
    fun sessionType() = text(2).also {
        require(it == "cardio" || it == "strength")
        require(row.pk == "$it:${id(3)}")
    }
}

private inline fun <T> SyncRecord.read(type: SyncEntityType, decode: Fields.() -> T): T? {
    if (this.type != type || isTombstone || pk.isBlank()) return null
    return try {
        Fields(this).decode()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: DateTimeException) {
        null
    }
}

internal object TrainingProfileSyncMapper {
    fun encode(entity: TrainingProfileEntity, hlc: Hlc) = with(entity) {
        SyncRecord(TRAINING_PROFILE, id, hlc, null, mapOf(
            1 to ownerId.wire(), 2 to cardioLevel.wire(), 3 to strengthLevel.wire(),
            4 to cardioExperienceMonths.wire(), 5 to strengthExperienceMonths.wire(),
            6 to cardioSelfLevel.wire(), 7 to strengthSelfLevel.wire(),
            8 to cardioEstimatedLevel.wire(), 9 to strengthEstimatedLevel.wire(),
            10 to cardioOverrideLevel.wire(), 11 to strengthOverrideLevel.wire(),
            12 to pendingCardioLevel.wire(), 13 to pendingStrengthLevel.wire(),
            14 to dismissedCardioLevel.wire(), 15 to dismissedStrengthLevel.wire(),
            16 to levelChangedAt.wire(), 17 to recentDaysPerWeek.wire(),
            18 to breakDays.wire(), 19 to breakReportedAt.wire(),
            20 to goalRaw.wire(), 21 to trainingStyleRaw.wire(),
            22 to availableDaysMask.wire(), 23 to availableMinutes.wire(),
            24 to dailyTimeLimitsJson.wire(), 25 to preferredActivitiesJson.wire(),
            26 to equipmentJson.wire(), 27 to excludedExerciseIdsJson.wire(),
            28 to gentleMode.wire(), 29 to autoProgressionEnabled.wire(),
            30 to restrictionsRaw.wire(), 31 to assessmentVersion.wire(),
            32 to createdAt.wire(), 33 to updatedAt.wire(),
        ))
    }

    fun decode(record: SyncRecord) = record.read(TRAINING_PROFILE) {
        require(id(1) == row.pk)
        require(int(22) in 1..127 && int(23) in 1..1440 && int(17) in 0..7)
        require(int(4) >= 0 && int(5) >= 0 && int(18) >= 0 && int(31) >= 0)
        require(ExperienceLevel.fromRaw(text(2)) != null && ExperienceLevel.fromRaw(text(3)) != null)
        TrainingProfileEntity(
            ownerId = id(1), cardioLevel = text(2), strengthLevel = text(3),
            cardioExperienceMonths = int(4), strengthExperienceMonths = int(5),
            cardioSelfLevel = text(6), strengthSelfLevel = text(7),
            cardioEstimatedLevel = textOrNull(8), strengthEstimatedLevel = textOrNull(9),
            cardioOverrideLevel = textOrNull(10), strengthOverrideLevel = textOrNull(11),
            pendingCardioLevel = textOrNull(12), pendingStrengthLevel = textOrNull(13),
            dismissedCardioLevel = textOrNull(14), dismissedStrengthLevel = textOrNull(15),
            levelChangedAt = longOrNull(16), recentDaysPerWeek = int(17),
            breakDays = int(18), breakReportedAt = longOrNull(19),
            goalRaw = text(20), trainingStyleRaw = text(21),
            availableDaysMask = int(22), availableMinutes = int(23),
            dailyTimeLimitsJson = text(24), preferredActivitiesJson = text(25),
            equipmentJson = text(26), excludedExerciseIdsJson = text(27),
            gentleMode = bool(28), autoProgressionEnabled = bool(29),
            restrictionsRaw = textOrNull(30), assessmentVersion = int(31),
            createdAt = long(32), updatedAt = long(33), hlcUpdatedAt = row.hlc.packed,
        )
    }
}

internal object TrainingFeedbackSyncMapper {
    fun encode(entity: TrainingFeedbackEntity, hlc: Hlc) = with(entity) {
        SyncRecord(TRAINING_FEEDBACK, id, hlc, null, mapOf(
            1 to ownerId.wire(), 2 to sessionType.wire(), 3 to sessionId.wire(),
            4 to sessionRpe.wire(), 5 to difficultyRaw.wire(), 6 to fatigueLevel.wire(),
            7 to sorenessLevel.wire(), 8 to discomfortReported.wire(), 9 to painNotes.wire(),
            10 to durationUsedMillis.wire(), 11 to durationSourceRaw.wire(),
            12 to feedbackAt.wire(), 13 to updatedAt.wire(),
        ))
    }

    fun decode(record: SyncRecord) = record.read(TRAINING_FEEDBACK) {
        TrainingFeedbackEntity(
            ownerId = id(1), sessionType = sessionType(), sessionId = id(3),
            sessionRpe = rating(4), difficultyRaw = textOrNull(5), fatigueLevel = rating(6),
            sorenessLevel = rating(7), discomfortReported = bool(8), painNotes = textOrNull(9),
            durationUsedMillis = longOrNull(10)?.also { require(it >= 0) }, durationSourceRaw = text(11),
            feedbackAt = long(12), updatedAt = long(13), hlcUpdatedAt = row.hlc.packed,
        )
    }
}

internal object TrainingWeekSyncMapper {
    fun encode(entity: TrainingWeekEntity, hlc: Hlc) = with(entity) {
        SyncRecord(TRAINING_WEEK, id, hlc, null, mapOf(
            1 to ownerId.wire(), 2 to coachPlanId.wire(), 3 to weekStartLocalDate.wire(),
            4 to zoneId.wire(), 5 to revision.wire(), 6 to statusRaw.wire(),
            7 to trainingStateRaw.wire(), 8 to adjustmentRaw.wire(), 9 to safetyStateRaw.wire(),
            10 to cardioTargetMinutes.wire(), 11 to strengthTargetSets.wire(), 12 to targetLoadAu.wire(),
            13 to baselineSummaryJson.wire(), 14 to reasonCodesJson.wire(), 15 to ruleVersion.wire(),
            16 to acceptedAt.wire(), 17 to createdAt.wire(),
        ))
    }

    fun decode(record: SyncRecord) = record.read(TRAINING_WEEK) {
        require(LocalDate.parse(text(3)).dayOfWeek == DayOfWeek.MONDAY)
        require(int(5) in 1 until Int.MAX_VALUE && int(10) >= 0 && int(11) >= 0)
        require(text(6) in setOf("draft", "accepted", "superseded", "completed"))
        TrainingWeekEntity(
            id = row.pk, ownerId = id(1), coachPlanId = text(2), weekStartLocalDate = text(3),
            zoneId = zone(4), revision = int(5), statusRaw = text(6),
            trainingStateRaw = text(7), adjustmentRaw = text(8), safetyStateRaw = text(9),
            cardioTargetMinutes = int(10), strengthTargetSets = int(11), targetLoadAu = amount(12),
            baselineSummaryJson = text(13), reasonCodesJson = text(14), ruleVersion = int(15),
            acceptedAt = longOrNull(16), createdAt = long(17), hlcUpdatedAt = row.hlc.packed,
        )
    }
}

internal object TrainingTaskDetailSyncMapper {
    fun encode(entity: TrainingTaskDetailEntity, hlc: Hlc) = with(entity) {
        SyncRecord(TRAINING_TASK_DETAIL, taskId, hlc, null, mapOf(
            1 to trainingWeekId.wire(), 2 to trainingTypeRaw.wire(), 3 to effectiveDate.wire(),
            4 to statusRaw.wire(), 5 to activityKindRaw.wire(), 6 to workoutTemplateId.wire(),
            7 to exercisePlanJson.wire(), 8 to targetMinutes.wire(), 9 to targetSets.wire(),
            10 to targetRpeMin.wire(), 11 to targetRpeMax.wire(), 12 to targetLoadAu.wire(),
            13 to intensityRaw.wire(), 14 to completionPolicyRaw.wire(), 15 to manualLocked.wire(),
            16 to safetyReasonRaw?.takeUnless { it.startsWith("hold:") }.wire(),
            17 to adjustmentReasonJson.wire(), 18 to updatedAt.wire(),
        ))
    }

    fun decode(record: SyncRecord) = record.read(TRAINING_TASK_DETAIL) {
        require((intOrNull(8) ?: 0) in 0..1440 && (intOrNull(9) ?: 0) >= 0)
        require((rating(10) ?: 0) <= (rating(11) ?: 6) && (rating(11) ?: 0) <= 6)
        TrainingTaskDetailEntity(
            taskId = row.pk, trainingWeekId = id(1), trainingTypeRaw = id(2), effectiveDate = date(3),
            statusRaw = text(4), activityKindRaw = textOrNull(5), workoutTemplateId = textOrNull(6),
            exercisePlanJson = textOrNull(7), targetMinutes = intOrNull(8), targetSets = intOrNull(9),
            targetRpeMin = rating(10), targetRpeMax = rating(11), targetLoadAu = amount(12),
            intensityRaw = text(13), completionPolicyRaw = text(14), manualLocked = bool(15),
            safetyReasonRaw = textOrNull(16)?.takeUnless { it.startsWith("hold:") },
            adjustmentReasonJson = text(17), updatedAt = long(18), hlcUpdatedAt = row.hlc.packed,
        )
    }
}

internal object TrainingTaskSessionSyncMapper {
    fun encode(entity: TrainingTaskSessionEntity, hlc: Hlc) = with(entity) {
        SyncRecord(TRAINING_TASK_SESSION, id, hlc, null, mapOf(
            1 to taskId.wire(), 2 to sessionType.wire(), 3 to sessionId.wire(),
            4 to matchedMinutes.wire(), 5 to matchedSets.wire(),
            6 to matchSourceRaw.wire(), 7 to createdAt.wire(),
        ))
    }

    fun decode(record: SyncRecord) = record.read(TRAINING_TASK_SESSION) {
        TrainingTaskSessionEntity(
            taskId = id(1), sessionType = sessionType(), sessionId = id(3),
            matchedMinutes = amount(4), matchedSets = intOrNull(5)?.also { require(it >= 0) },
            matchSourceRaw = text(6), createdAt = long(7), hlcUpdatedAt = row.hlc.packed,
        )
    }
}

internal object TrainingCheckinSyncMapper {
    fun encode(entity: TrainingCheckinEntity, hlc: Hlc) = with(entity) {
        SyncRecord(TRAINING_CHECKIN, id, hlc, null, mapOf(
            1 to ownerId.wire(), 2 to localDate.wire(), 3 to zoneId.wire(), 4 to readinessRaw.wire(),
            5 to fatigueLevel.wire(), 6 to sorenessLevel.wire(), 7 to sleepQualityRaw.wire(), 8 to updatedAt.wire(),
        ))
    }

    fun decode(record: SyncRecord) = record.read(TRAINING_CHECKIN) {
        require(row.pk == "${id(1)}:${date(2)}")
        require(text(4) in setOf("ready", "tired", "rest", "pain", "emergency"))
        TrainingCheckinEntity(
            ownerId = id(1), localDate = date(2), zoneId = zone(3), readinessRaw = text(4),
            fatigueLevel = rating(5), sorenessLevel = rating(6), sleepQualityRaw = textOrNull(7),
            updatedAt = long(8), hlcUpdatedAt = row.hlc.packed,
        )
    }
}
