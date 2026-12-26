package com.silverbp.android.sync

import com.silverbp.android.core.db.LocalSyncMutationDao
import com.silverbp.android.core.db.SyncDao
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingDao
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingMatchForSync
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingTaskSessionEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.OrphanRecordException
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.transport.SyncRecordCodec
import java.lang.reflect.Proxy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TrainingSyncMappersTest {
    private val hlc = Hlc.of(123, 1, 45)
    private val profile = TrainingProfileEntity(
        "owner", cardioLevel = "intermediate", strengthLevel = "advanced",
        cardioExperienceMonths = 7, strengthExperienceMonths = 13, availableDaysMask = 42,
        availableMinutes = 30, dailyTimeLimitsJson = """{"2":20}""", gentleMode = true,
        pendingCardioLevel = "advanced", dismissedStrengthLevel = "beginner", levelChangedAt = 101,
        goalRaw = "strength", restrictionsRaw = "review", assessmentVersion = 1, hlcUpdatedAt = hlc.packed,
    )
    private val feedback = TrainingFeedbackEntity(
        "strength", "s", ownerId = "owner", sessionRpe = null, difficultyRaw = "too_hard",
        fatigueLevel = 4, sorenessLevel = 7, discomfortReported = true, painNotes = "膝蓋",
        durationUsedMillis = 456L, feedbackAt = 1, updatedAt = 3, hlcUpdatedAt = hlc.packed,
    )
    private val week = TrainingWeekEntity(
        "w", "owner", "coach", "2026-04-27", "Asia/Taipei", 1, "accepted",
        cardioTargetMinutes = 60, strengthTargetSets = 4, targetLoadAu = 121.25,
        acceptedAt = 12L, createdAt = 11L, hlcUpdatedAt = hlc.packed,
    )
    private val task = TrainingTaskDetailEntity(
        "t", "w", "strength", week.weekStartLocalDate, "completed",
        workoutTemplateId = "deleted", exercisePlanJson = """[{"exerciseId":"e"}]""",
        targetMinutes = 20, targetSets = 4, targetRpeMin = 2, targetRpeMax = 4, targetLoadAu = 80.0,
        manualLocked = true, adjustmentReasonJson = """["fixed"]""", updatedAt = 23L, hlcUpdatedAt = hlc.packed,
    )
    private val match = TrainingTaskSessionEntity(
        "t", "strength", "s", matchedSets = 4, matchSourceRaw = "auto", createdAt = 23L, hlcUpdatedAt = hlc.packed,
    )
    private val checkin = TrainingCheckinEntity(
        "owner", week.weekStartLocalDate, week.zoneId, "tired", fatigueLevel = 5, sorenessLevel = 0,
        sleepQualityRaw = "good", updatedAt = 34L, hlcUpdatedAt = hlc.packed,
    )

    @Test fun ownerSnapshotRoundTripsAllRowsThroughCborAndPreservesUnknownRpe() = runTest {
        val clock = HlcClock(1)
        val source = TrainingSyncStore()
        source.profiles[profile.id] = profile
        source.feedback[feedback.id] = feedback
        source.weeks[week.id] = week
        source.tasks[task.taskId] = task
        source.matches[match.id] = match
        source.checkins[checkin.id] = checkin
        val rows = source.mapper.snapshot(clock)
        assertEquals(listOf(
            TRAINING_PROFILE, TRAINING_FEEDBACK, TRAINING_WEEK, TRAINING_TASK_DETAIL,
            TRAINING_TASK_SESSION, TRAINING_CHECKIN,
        ), rows.map { it.type })
        val destination = TrainingSyncStore()
        destination.workouts += feedback.id
        for (row in rows) {
            val decoded = SyncRecordCodec.decode(SyncRecordCodec.encode(row))
            destination.mapper.apply(decoded, restoring = false)
            val pk = if (row.type == TRAINING_TASK_DETAIL) "taskId" else "id"
            assertEquals(row.type.tableName to pk, LwwTables.pkColumnFor(row.type))
            assertEquals(pk, LwwTables.restoreKey(row.type))
        }
        assertEquals(source.profiles, destination.profiles)
        assertEquals(source.feedback, destination.feedback)
        assertNull(destination.feedback.getValue(feedback.id).sessionRpe)
        assertEquals(source.weeks, destination.weeks)
        assertEquals(source.tasks, destination.tasks)
        assertEquals(source.matches, destination.matches)
        assertEquals(source.checkins, destination.checkins)
        assertEquals(rows, destination.mapper.snapshot(clock))
    }

    @Test fun missingParentDefersAndDifferentOwnerIsRejected() = runTest {
        val store = TrainingSyncStore()
        for (row in listOf(
            TrainingTaskDetailSyncMapper.encode(task, hlc), TrainingTaskSessionSyncMapper.encode(match, hlc),
            TrainingFeedbackSyncMapper.encode(feedback, hlc),
        )) {
            assertTrue(runCatching { store.mapper.apply(row, false) }.exceptionOrNull() is OrphanRecordException)
        }
        val other = TrainingProfileSyncMapper.encode(TrainingProfileEntity("relative"), hlc)
        assertTrue(runCatching { store.mapper.apply(other, false) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(store.mapper.snapshot(HlcClock(1)).isEmpty())
    }

    @Test fun repeatedSnapshotRepairsZeroVersionOnlyOnceAndOmitsTransientHold() = runTest {
        val store = TrainingSyncStore()
        store.profiles[profile.id] = profile.copy(hlcUpdatedAt = "0")
        store.tasks[task.taskId] = task.copy(safetyReasonRaw = "hold:Block")
        val clock = HlcClock(1)
        val rows = store.mapper.snapshot(clock)
        assertTrue(rows.first().hlc > Hlc.ZERO)
        assertEquals(rows, store.mapper.snapshot(clock))
        assertNull(TrainingTaskDetailSyncMapper.decode(rows.last())!!.safetyReasonRaw)
    }

    @Test fun invalidKeysOutOfRangeNumbersAndWrongFieldTypesDoNotProduceHealthRows() {
        val row = TrainingFeedbackSyncMapper.encode(feedback, hlc)
        assertNull(TrainingFeedbackSyncMapper.decode(row.copy(pk = "cardio:s")))
        assertNull(TrainingFeedbackSyncMapper.decode(row.copy(deletedAt = 100)))
        for (bad in listOf(SyncValue.Text("3"), SyncValue.Int64(11), SyncValue.Int64(Long.MAX_VALUE))) {
            assertNull(TrainingFeedbackSyncMapper.decode(row.copy(payload = row.payload + (4 to bad))))
        }
        val badDate = TrainingCheckinSyncMapper.encode(checkin.copy(localDate = "not a date"), hlc)
        assertNull(TrainingCheckinSyncMapper.decode(badDate))
        assertNull(TrainingTaskDetailSyncMapper.decode(TrainingTaskDetailSyncMapper.encode(task.copy(targetRpeMax = 10), hlc)))
        assertNull(TrainingTaskSessionSyncMapper.decode(TrainingTaskSessionSyncMapper.encode(
            match.copy(matchedMinutes = Double.NaN), hlc,
        )))
        assertNull(TrainingWeekSyncMapper.decode(TrainingWeekSyncMapper.encode(week.copy(revision = 0), hlc)))
        // Unknown optional fields from a later writer do not change the decoded record.
        assertEquals(feedback, TrainingFeedbackSyncMapper.decode(row.copy(payload = row.payload + (100 to SyncValue.Bool(true)))))
    }

    @Test fun conflictingRevisionKeepsBothSnapshotsAndOneActiveWeek() = runTest {
        val store = TrainingSyncStore()
        store.weeks[week.id] = week
        val incoming = TrainingWeekSyncMapper.encode(week.copy(id = "remote"), hlc)
        store.mapper.apply(incoming, false)
        store.mapper.apply(incoming, false)
        assertEquals(week, store.weeks.getValue("w"))
        assertEquals(week.copy(id = "remote", revision = 2, statusRaw = "superseded"), store.weeks["remote"])
    }

    @Test fun batchNeverSplitsARevisionAndAppliesPriorRetirementBeforeAcceptance() = runTest {
        val store = TrainingSyncStore()
        store.weeks["z"] = week.copy(id = "z")
        val retire = TrainingWeekSyncMapper.encode(week.copy(id = "z", statusRaw = "superseded"), hlc)
        val activate = TrainingWeekSyncMapper.encode(week.copy(id = "a", revision = 2), hlc)
        val detail = TrainingTaskDetailSyncMapper.encode(task.copy(trainingWeekId = "a"), hlc)
        val prior = TrainingProfileSyncMapper.encode(profile, Hlc.of(120, 0, 1))
        val candidates = listOf(detail, activate, retire, prior).map(::trainingCandidate)
        assertEquals(listOf(prior), selectRecordsSince(candidates, Hlc.ZERO, limit = 3))
        val batch = selectRecordsSince(candidates, prior.hlc, limit = 3)
        assertEquals(listOf(retire, activate, detail), batch)
        batch.forEach { store.mapper.apply(it, false) }
        assertEquals("a", store.weeks.values.single { it.statusRaw == "accepted" }.id)
        assertEquals("a", store.tasks.getValue(task.taskId).trainingWeekId)
    }

    @Test fun snapshotDropsLegacyOrphanCreditWithoutChangingManuallyCompletedTasks() = runTest {
        val store = TrainingSyncStore()
        store.weeks[week.id] = week
        store.tasks[task.taskId] = task
        store.tasks["manual"] = task.copy(taskId = "manual")
        store.matches[match.id] = match
        store.orphans += match.id
        val rows = store.mapper.snapshot(HlcClock(1))
        assertFalse(rows.any { it.type == TRAINING_TASK_SESSION })
        val tasks = rows.mapNotNull(TrainingTaskDetailSyncMapper::decode).associateBy { it.taskId }
        assertEquals("planned", tasks.getValue("t").statusRaw)
        assertEquals("completed", tasks.getValue("manual").statusRaw)
    }

    @Test fun deleteMarkersKeepTheirTypeAndPreventStaleFeedbackResurrection() = runTest {
        val store = TrainingSyncStore()
        store.feedback[feedback.id] = feedback
        val deletion = Hlc.of(124, 0, 45)
        val marker = SyncRecord(TRAINING_FEEDBACK, feedback.id, deletion, 124L, emptyMap())
        store.mapper.apply(marker, restoring = false)
        assertTrue(store.feedback.isEmpty())
        val local = store.tombstones.getValue("training_feedback" to feedback.id)
        assertEquals(marker, local.toSyncRecord())
        assertTrue(LwwTables.resolveLocalHlc(null, local.hlc)!! > hlc)
    }
}

/** In-memory DAO boundary shared with the encrypted backup round-trip tests. */
internal class TrainingSyncStore(val owner: String = "owner") {
    val profiles = mutableMapOf<String, TrainingProfileEntity>()
    val feedback = mutableMapOf<String, TrainingFeedbackEntity>()
    val weeks = mutableMapOf<String, TrainingWeekEntity>()
    val tasks = mutableMapOf<String, TrainingTaskDetailEntity>()
    val matches = mutableMapOf<String, TrainingTaskSessionEntity>()
    val checkins = mutableMapOf<String, TrainingCheckinEntity>()
    val workouts = mutableSetOf<String>()
    val orphans = mutableSetOf<String>()
    val tombstones = mutableMapOf<Pair<String, String>, TombstoneEntity>()

    private inline fun <reified T> fake(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, method, args ->
        when (method.name) {
            "profile" -> profiles[args[0]]
            "feedbackInRange" -> feedback.values.toList()
            "allWeeks", "revisions" -> weeks.values.toList()
            "allTasks" -> tasks.values.toList()
            "allMatches" -> matches.values.map { TrainingMatchForSync(it, it.id !in orphans) }
            "allCheckins" -> checkins.values.toList()
            "week" -> weeks[args[1]]
            "task" -> tasks[args[1]]
            "hasWorkout" -> "${args[0]}:${args[1]}" in workouts
            "saveProfile" -> (args[0] as TrainingProfileEntity).let { profiles[it.id] = it }
            "saveCheckin" -> (args[0] as TrainingCheckinEntity).let { checkins[it.id] = it }
            "saveFeedback" -> (args[0] as TrainingFeedbackEntity).let { feedback[it.id] = it }
            "upsertWeek" -> (args[0] as TrainingWeekEntity).let { weeks[it.id] = it }
            "upsertTask" -> (args[0] as TrainingTaskDetailEntity).let { tasks[it.taskId] = it }
            "saveAllocations" -> (args[0] as List<*>).filterIsInstance<TrainingTaskSessionEntity>()
                .forEach { matches[it.id] = it }
            "stampTrainingProfile" -> {
                val id = args[0] as String
                profiles[id] = profiles.getValue(id).copy(hlcUpdatedAt = args[1] as String)
            }
            "deleteTrainingWithTombstone" -> {
                val type = args[0] as SyncEntityType
                val id = args[1] as String
                when (type) {
                    TRAINING_PROFILE -> profiles.remove(id)
                    TRAINING_FEEDBACK -> feedback.remove(id)
                    TRAINING_WEEK -> weeks.remove(id)
                    TRAINING_TASK_DETAIL -> tasks.remove(id)
                    TRAINING_TASK_SESSION -> matches.remove(id)
                    TRAINING_CHECKIN -> checkins.remove(id)
                    else -> error("Unexpected type")
                }
                tombstones[type.tableName to id] = TombstoneEntity(type.tableName, id, args[2] as String, args[3] as Long)
            }
            else -> error("Unexpected DAO call ${method.name}")
        }
    } as T

    val mapper = TrainingSyncMappers(fake<TrainingDao>(), fake<LocalSyncMutationDao>(), fake<SyncDao>(), { owner })
}
