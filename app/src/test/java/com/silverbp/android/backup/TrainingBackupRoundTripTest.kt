package com.silverbp.android.backup

import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.RestoreDecision.*
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.TrainingTaskSessionEntity
import com.silverbp.android.core.db.TrainingWeekEntity
import com.silverbp.android.settings.KvValue
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.TrainingCheckinSyncMapper
import com.silverbp.android.sync.TrainingFeedbackSyncMapper
import com.silverbp.android.sync.TrainingProfileSyncMapper
import com.silverbp.android.sync.TrainingSyncStore
import com.silverbp.android.sync.TrainingTaskDetailSyncMapper
import com.silverbp.android.sync.TrainingTaskSessionSyncMapper
import com.silverbp.android.sync.TrainingWeekSyncMapper
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class TrainingBackupRoundTripTest {
    private val hlc = Hlc.of(10, 0, 1)
    private val monday = "2026-06-01"
    private val profile = TrainingProfileEntity("source", assessmentVersion = 1, hlcUpdatedAt = hlc.packed)
    private val checkin = TrainingCheckinEntity(
        "source", monday, "Asia/Taipei", "ready", fatigueLevel = 2, hlcUpdatedAt = hlc.packed,
    )
    private val feedback = TrainingFeedbackEntity(
        "cardio", "session", ownerId = "source", sessionRpe = 3, hlcUpdatedAt = hlc.packed,
    )
    private val week = TrainingWeekEntity(
        "week", "source", "coach", monday, "Asia/Taipei", 1, statusRaw = "accepted",
        cardioTargetMinutes = 15, acceptedAt = 2, createdAt = 1, hlcUpdatedAt = hlc.packed,
    )
    private val task = TrainingTaskDetailEntity(
        "task", "week", "cardio", monday, targetMinutes = 15, statusRaw = "completed",
        updatedAt = 2, hlcUpdatedAt = hlc.packed,
    )
    private val match = TrainingTaskSessionEntity(
        "task", "cardio", "session", matchedMinutes = 15.0, matchSourceRaw = "auto",
        createdAt = 3, hlcUpdatedAt = hlc.packed,
    )
    private fun member(id: String) = SyncRecord(
        MEMBER, id, hlc, null, mapOf(1 to SyncValue.Text(id), 2 to SyncValue.Bool(true)),
    )
    private val session = SyncRecord(EXERCISE_SESSION, "session", hlc, null, mapOf(1 to SyncValue.Text("walking")))
    private val records = listOf(
        member("source"), session, TrainingProfileSyncMapper.encode(profile, hlc),
        TrainingCheckinSyncMapper.encode(checkin, hlc), TrainingFeedbackSyncMapper.encode(feedback, hlc),
        TrainingWeekSyncMapper.encode(week, hlc), TrainingTaskDetailSyncMapper.encode(task, hlc),
        TrainingTaskSessionSyncMapper.encode(match, hlc),
    )

    private suspend fun BackupInspection.planner(mode: ImportMode, local: List<SyncRecord>): RestorePlanBuilder {
        val settings = SettingsKvSyncMapper({ emptyMap() }) { _, _ -> error("Unexpected settings write") }
        val owner = local.singleOrNull { it.type == MEMBER }?.pk
        val versions = RestoreVersions()
        local.forEach { versions.simulate(it) }
        return RestorePlanBuilder(
            this, RestoreSnapshot(versions, owner, emptyMap(), 0, settings.planRestore(settings())), mode,
        )
    }

    /** Use a memory sink with the production decision and version index on the JVM.
     * The instrumented tests additionally cover the Room writer and native KDF. */
    private suspend fun BackupInspection.restore(
        mode: ImportMode,
        local: List<SyncRecord>,
        store: TrainingSyncStore = TrainingSyncStore("source"),
    ): List<SyncRecord> {
        val preview = planner(mode, local).preview()
        assertTrue(preview.canRestore)
        val writes = mutableListOf<SyncRecord>()
        val result = planner(mode, local).apply({ row, target ->
            val decision = target.decide(row)
            if (decision.writesData) {
                if (row.type in trainingTypes) store.mapper.apply(row, restoring = true)
                writes.add(row)
                target.accept(row, decision)
            }
            decision
        }, 0)
        preview.verifyRoomResult(result)
        return writes
    }

    @Test fun bothModesRestoreAllSixTypesInDependencyOrderAndRemapOnlyInMerge() = runTest {
        val backup = RestoreTestBackup(records.reversed(), schema = 28)
        backup.read().use { data ->
            for (mode in ImportMode.entries) {
                val local = listOf(member("local"))
                val owner = if (mode == ImportMode.Merge) "local" else "source"
                val preview = data.planner(mode, local).preview()
                for (type in trainingTypes) {
                    assertEquals(1, preview.recordCounts[type])
                    assertEquals(mapOf(Insert to 1), preview.counts[type])
                }
                val store = TrainingSyncStore(owner)
                data.restore(mode, local, store)
                assertEquals(profile.copy(ownerId = owner, id = owner), store.profiles[owner])
                assertEquals(checkin.copy(ownerId = owner, id = "$owner:$monday"), store.checkins["$owner:$monday"])
                assertEquals(feedback.copy(ownerId = owner), store.feedback[feedback.id])
                assertEquals(week.copy(ownerId = owner), store.weeks[week.id])
                assertEquals(task, store.tasks[task.taskId])
                assertEquals(match, store.matches[match.id])
                val restored = listOf(member(owner), session) + store.mapper.snapshot(HlcClock(1))
                assertTrue(data.restore(ImportMode.Merge, restored).isEmpty())
            }
        }
        assertEquals(Hlc.ZERO, backup.clock.lastSeen)
    }

    @Test fun preTrainingAndEarlyV28BackupsShowExactlyWhatReplacementWillRemove() = runTest {
        for (schema in listOf(27, 28)) {
            RestoreTestBackup(listOf(member("source"), session), schema = schema).read().use { data ->
                val replace = data.planner(ImportMode.Replace, records).preview()
                assertEquals(trainingTypes.associateWith { 1 }, replace.removedByReplace)
                assertEquals(6, replace.trainingRemovals)
                assertEquals(0, data.planner(ImportMode.Merge, records).preview().trainingRemovals)
                assertTrue(data.restore(ImportMode.Merge, records).isEmpty())
                assertEquals(listOf(member("source"), session), data.restore(ImportMode.Replace, records))
            }
        }
    }

    @Test fun olderV28ReaderSkipsUnknownTrainingFieldsAndFramesButKeepsSurroundingRows() = runTest {
        val rows = listOf(member("source")) + records.filter { it.type in trainingTypes } + session
        val manifest = BackupCodec.Manifest(2, "android", 28, "node", false, includesTrainingCheckins = true)
        val bytes = BackupCodec.encodePayload(manifest, rows)
        assertEquals(rows, BackupCodec.decodePayload(bytes).records)

        // Emulate a v28 reader without F12.3 registrations. Reassign only the new
        // keys to unknown numbers of equal CBOR width, preserving every frame.
        val input = ByteBuffer.wrap(bytes)
        val manifestEnd = 4 + input.int
        check(bytes[manifestEnd - 2] == 6.toByte())
        bytes[manifestEnd - 2] = 23
        input.position(manifestEnd)
        for (row in rows) {
            val length = input.int
            val start = input.position()
            if (row.type in trainingTypes) {
                check(bytes[start + 2] == 0x18.toByte() && bytes[start + 3].toInt() == row.type.tag)
                bytes[start + 3] = (row.type.tag + 100).toByte()
            }
            input.position(start + length)
        }
        RestoreTestBackup(rows, schema = 28, payloadOverride = bytes).read().use { data ->
            assertEquals(2, data.header.formatVersion)
            assertEquals(1, data.header.contentVersion)
            assertEquals(rows.size, data.header.recordCount)
            assertEquals(trainingTypes.associate { (it.tag + 100) to 1 }, data.unknownRecords)
            for (mode in ImportMode.entries) {
                val preview = data.planner(mode, emptyList()).preview()
                assertEquals(6, preview.total(SkipUnsupported))
                assertEquals(2, preview.total(Insert))
                assertEquals(listOf(member("source"), session), data.restore(mode, emptyList()))
            }
        }
    }

    @Test fun conflictingWeekRemainsHistoryAndPreservesLocalCreditsAndNewerFeedback() = runTest {
        val newer = Hlc.of(50, 0, 1)
        val local = listOf(
            member("source"), session,
            TrainingProfileSyncMapper.encode(profile, hlc),
            TrainingCheckinSyncMapper.encode(checkin, hlc),
            TrainingWeekSyncMapper.encode(week.copy(id = "local-week"), hlc),
            TrainingTaskDetailSyncMapper.encode(task.copy(trainingWeekId = "local-week", taskId = "local-task"), hlc),
            TrainingTaskSessionSyncMapper.encode(match.copy(taskId = "local-task"), Hlc.of(5, 0, 1)),
            TrainingFeedbackSyncMapper.encode(feedback.copy(sessionRpe = 6), newer),
        )
        RestoreTestBackup(records, schema = 28).read().use { data ->
            val preview = data.planner(ImportMode.Merge, local).preview()
            assertEquals(1, preview.trainingConflicts)
            assertEquals(2, preview.total(KeepNewerLocal))
            val writes = data.restore(ImportMode.Merge, local)
            assertEquals(listOf(TRAINING_WEEK, TRAINING_TASK_DETAIL), writes.map { it.type })
            assertEquals(week.copy(revision = 2, statusRaw = "superseded"), TrainingWeekSyncMapper.decode(writes.first()))
            assertTrue(data.restore(ImportMode.Merge, local + writes).isEmpty())
        }
    }

    @Test fun deletionMarkersCascadeAndDoNotResurrectFeedbackOrDoubleCredit() = runTest {
        val deletion = session.copy(hlc = Hlc.of(25, 0, 1), deletedAt = 25, payload = emptyMap())
        RestoreTestBackup(listOf(member("source"), deletion), schema = 28).read().use { data ->
            val preview = data.planner(ImportMode.Merge, records).preview()
            assertEquals(mapOf(TRAINING_FEEDBACK to 1, TRAINING_TASK_SESSION to 1), preview.cascadeDeletes)
            assertEquals(listOf(deletion), data.restore(ImportMode.Merge, records))
        }
        RestoreTestBackup(records, schema = 28).read().use { data ->
            val store = TrainingSyncStore("source")
            data.restore(ImportMode.Merge, listOf(member("source"), deletion), store)
            assertTrue(store.matches.isEmpty())
            assertTrue(store.feedback.isEmpty())
            assertEquals("planned", store.tasks.getValue(task.taskId).statusRaw)
            val local = records + deletion
            val preview = data.planner(ImportMode.Merge, local).preview()
            assertEquals(4, preview.total(KeepNewerLocal))
            assertEquals(mapOf(KeepNewerLocal to 1), preview.counts[TRAINING_TASK_DETAIL])
            assertTrue(data.restore(ImportMode.Merge, local).isEmpty())
        }
        val deletedWeek = deletion.copy(type = TRAINING_WEEK, pk = week.id)
        RestoreTestBackup(listOf(member("source"), deletedWeek), schema = 28).read().use { data ->
            val preview = data.planner(ImportMode.Merge, records).preview()
            assertEquals(mapOf(TRAINING_TASK_DETAIL to 1, TRAINING_TASK_SESSION to 1), preview.cascadeDeletes)
        }
    }

    @Test fun missingWorkoutWrongMemberAndInvalidProfileCannotBeAppliedAsOwnerHistory() = runTest {
        val other = member("relative").copy(payload = mapOf(2 to SyncValue.Bool(false)))
        val bad = records - session + other +
            TrainingProfileSyncMapper.encode(TrainingProfileEntity("relative"), hlc) +
            TrainingProfileSyncMapper.encode(profile.copy(availableMinutes = -1), hlc)
        RestoreTestBackup(bad, schema = 28).read().use { data ->
            assertFalse(data.planner(ImportMode.Replace, emptyList()).preview().canRestore)
            val preview = data.planner(ImportMode.Merge, emptyList()).preview()
            assertEquals(4, preview.total(SkipInvalid))
            assertEquals(1, preview.unmatchedTrainingLinks)
            val local = data.restore(ImportMode.Merge, emptyList())
            assertEquals("planned", TrainingTaskDetailSyncMapper.decode(local.single { it.type == TRAINING_TASK_DETAIL })?.statusRaw)
            val retry = data.restore(ImportMode.Merge, local + session)
            assertEquals(listOf(TRAINING_FEEDBACK, TRAINING_TASK_SESSION), retry.map { it.type })
        }
    }

    @Test fun recoveryDeletionRemapsItsCompositeKeyAndPreventsReplay() = runTest {
        val local = listOf(
            member("local"),
            TrainingCheckinSyncMapper.encode(checkin.copy(ownerId = "local", id = "local:$monday"), hlc),
        )
        val marker = SyncRecord(TRAINING_CHECKIN, checkin.id, Hlc.of(30, 0, 1), 30, emptyMap())
        RestoreTestBackup(listOf(member("source"), marker), schema = 28).read().use { data ->
            val store = TrainingSyncStore("local")
            val writes = data.restore(ImportMode.Merge, local, store)
            assertEquals(marker.copy(pk = "local:$monday"), writes.single())
            assertEquals(writes.single().hlc.packed,
                store.tombstones.getValue(TRAINING_CHECKIN.tableName to "local:$monday").hlc)
            val replay = data.planner(ImportMode.Merge, local + writes).preview()
            assertEquals(mapOf(Duplicate to 1), replay.counts[TRAINING_CHECKIN])
        }
    }

    @Test fun cloudConsentCannotLeaveTheDeviceOrBeEnabledByAForgedSetting() = runTest {
        val key = "training_cloud_consent"
        val mapper = SettingsKvSyncMapper({ mapOf(key to KvValue.B(true)) }) { _, _ -> error("Unexpected write") }
        assertTrue(mapper.snapshotRecords(HlcClock(1)).isEmpty())
        val forged = SyncRecord(SETTINGS_KV, key, hlc, null, mapOf(1 to SyncValue.Int64(0), 2 to SyncValue.Bool(true)))
        RestoreTestBackup(listOf(forged), schema = 28).read().use { data ->
            val plan = mapper.planRestore(data.settings())
            assertEquals(mapOf(SkipUnsupported to 1), plan.counts)
            assertTrue(plan.changes.isEmpty())
            mapper.applyRestore(plan)
            mapper.apply(forged)
        }
    }

    @Test fun optionalCheckinMetadataDefaultsToUnknownAndAnExplicitExclusionIsEnforced() {
        val old = BackupCodec.Manifest(2, "android", 28, "node", false)
        assertNull(BackupCodec.decodeManifest(BackupCodec.encodeManifest(old)).includesTrainingCheckins)
        val excluded = old.copy(includesTrainingCheckins = false)
        assertEquals(excluded, BackupCodec.decodeManifest(BackupCodec.encodeManifest(excluded)))
        assertThrows(IllegalArgumentException::class.java) {
            BackupCodec.decodePayload(BackupCodec.encodePayload(excluded, records))
        }
    }
}
