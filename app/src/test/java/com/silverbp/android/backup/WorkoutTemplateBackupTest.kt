package com.silverbp.android.backup

import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.RestoreDecision.*
import com.silverbp.android.core.db.StrengthWorkoutSessionEntity
import com.silverbp.android.core.db.WorkoutTemplateEntity
import com.silverbp.android.core.db.WorkoutTemplateItemEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.strength.FakeWorkoutTemplateDao
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.strength.StrengthWorkoutRepositoryTest.FakeStrengthDao
import com.silverbp.android.sync.LwwGateIntegrationTest.FakeSyncDao
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.StrengthWorkoutSessionSyncMapper
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class WorkoutTemplateBackupTest {
    private val template = WorkoutTemplateEntity("plan", "A", "note", 60, 10, 20, 30)
    private val first = WorkoutTemplateItemEntity("row-a", "plan", "a", 0, 2, 8, null, null, "detail")
    private val second = WorkoutTemplateItemEntity("row-b", "plan", "b", 1, 3, 5, 12.5, 45, null)
    private val group = WorkoutTemplateBackup(template, listOf(first, second))
    private val sessions = FakeStrengthDao()
    private val mapper = StrengthWorkoutSessionSyncMapper(sessions, FakeSyncDao())

    private suspend fun BackupInspection.preview(mode: ImportMode, versions: RestoreVersions) =
        RestorePlanBuilder(
            this,
            RestoreSnapshot(versions, null, emptyMap(), 0, SettingsKvSyncMapper({ emptyMap() }) { _, _ ->
                error("Preview must be read-only")
            }.planRestore(settings())),
            mode,
        ).preview()

    @Test fun encryptedPayloadRoundTripsBothTablesAndCountsEveryBlock() = runTest {
        val source = FakeWorkoutTemplateDao()
        source.replace(template, group.items.reversed())
        val hlc = Hlc.of(31, 0, 1)
        val session = StrengthWorkoutSessionEntity(
            "s", 22, 30, "", "just_right", 31, 31, hlc.packed, template.id, template.name, 5, 2,
            PlannedWorkoutSnapshot.encode(template.toDomain(group.items).exercises),
        )
        val backup = RestoreTestBackup(WorkoutTemplateBackup.snapshot(source) + mapper.encode(session, hlc), schema = 27)
        backup.read().use { data ->
            assertEquals(group, data.templates().single())
            mapper.apply(data.roomRecords().single())
            assertEquals(session, sessions.sessionById(session.id))
            for (mode in ImportMode.entries) {
                val preview = data.preview(mode, RestoreVersions())
                assertEquals(mapOf(Insert to 1), preview.counts[STRENGTH_WORKOUT_TEMPLATE])
                assertEquals(mapOf(Insert to 2), preview.counts[STRENGTH_WORKOUT_TEMPLATE_ITEM])
                assertEquals(mapOf(Insert to 1), preview.counts[STRENGTH_WORKOUT_SESSION])
                assertEquals(4, preview.recordCounts.values.sum())
                assertTrue(preview.canRestore)
            }
        }
        assertEquals(Hlc.ZERO, backup.clock.lastSeen)
    }

    @Test fun schema26HasNoPlansAndReportsLocalLossOnlyOnReplace() = runTest {
        val legacy = SyncRecord(STRENGTH_WORKOUT_SESSION, "id", Hlc.of(1, 0, 1), null, mapOf(
            1 to SyncValue.Int64(1), 2 to SyncValue.Int64(2), 3 to SyncValue.Text(""),
            4 to SyncValue.Null, 5 to SyncValue.Int64(1), 6 to SyncValue.Int64(2),
        ))
        val local = RestoreVersions()
        local.restoreTemplate(group, {}, { _, _ -> })
        RestoreTestBackup(listOf(legacy), schema = 26).read().use { data ->
            assertTrue(data.templates().none())
            mapper.apply(data.roomRecords().single())
            assertEquals(StrengthWorkoutSessionEntity("id", 1, 2, "", null, 1, 2, legacy.hlc.packed),
                sessions.sessionById(legacy.pk))
            val replace = data.preview(ImportMode.Replace, local)
            assertTrue(replace.canRestore)
            assertEquals(1, replace.removedByReplace[STRENGTH_WORKOUT_TEMPLATE])
            assertEquals(2, replace.removedByReplace[STRENGTH_WORKOUT_TEMPLATE_ITEM])
            val merge = data.preview(ImportMode.Merge, local)
            assertTrue(merge.removedByReplace.isEmpty())
            assertEquals(mapOf(Insert to 1), merge.counts[STRENGTH_WORKOUT_SESSION])
        }
    }

    @Test fun newerListReplacesDeletedRowsTogetherAndPreservesRecentUse() = runTest {
        val local = RestoreVersions()
        val saved = mutableListOf<WorkoutTemplateBackup>()
        suspend fun apply(incoming: WorkoutTemplateBackup): List<RestoreDecision> {
            val decisions = mutableListOf<RestoreDecision>()
            local.restoreTemplate(incoming, { saved += it }, { _, decision -> decisions += decision })
            return decisions
        }
        assertEquals(List(3) { Insert }, apply(group))
        assertEquals(List(3) { Duplicate }, apply(group))
        val edit = WorkoutTemplateBackup(template.copy(updatedAt = 25, lastUsedAt = null), listOf(
            second.copy(orderIndex = 0), first.copy(id = "row-c", exerciseId = "c", orderIndex = 1),
        ))
        assertEquals(listOf(Update, Update, Insert), apply(edit))
        assertEquals(1, local.cascadeDeletes[STRENGTH_WORKOUT_TEMPLATE_ITEM])
        assertEquals(setOf("row-b", "row-c"), local.ids(STRENGTH_WORKOUT_TEMPLATE_ITEM))
        assertEquals(template.lastUsedAt, saved.last().template.lastUsedAt)
        assertEquals(List(3) { KeepNewerLocal }, apply(group))
        assertEquals(2, saved.size)
    }

    @Test fun invalidOrTruncatedPlanCannotPartiallyReplaceAnExistingOne() = runTest {
        val invalid = group.copy(items = listOf(first, second.copy(orderIndex = first.orderIndex)))
        RestoreTestBackup(invalid.records(), schema = 27).read().use { data ->
            val preview = data.preview(ImportMode.Replace, RestoreVersions())
            assertFalse(preview.canRestore)
            assertEquals(3, preview.total(SkipInvalid))
        }
        assertThrows(IllegalArgumentException::class.java) {
            WorkoutTemplateBackup.decode(group.records().dropLast(1).asSequence()).toList()
        }
    }
}
