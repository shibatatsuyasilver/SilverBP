package com.silverbp.android.backup

import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.RestoreDecision.*
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.toSyncRecord
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class RestorePlanBuilderTest {
    private fun member(id: String, owner: Boolean = true) = SyncRecord(
        MEMBER, id, Hlc.of(1, 0, 1), null, mapOf(1 to SyncValue.Text(id), 2 to SyncValue.Bool(owner)),
    )

    private fun reading(id: String, at: Long, member: String = "backup") = SyncRecord(
        BP_READING, id, Hlc.of(at, 0, 1), null,
        mapOf(1 to SyncValue.Int64(120), 2 to SyncValue.Int64(80), 17 to SyncValue.Text(member)),
    )

    private val medication = SyncRecord(MEDICATION, "med", Hlc.of(5, 0, 1), null, mapOf(
        1 to SyncValue.Text("Example"), 2 to SyncValue.Text("current"), 4 to SyncValue.Text("backup"),
    ))
    private val revision = SyncRecord(MEDICATION_REVISION, "rx", Hlc.of(5, 0, 1), null, mapOf(
        1 to SyncValue.Text("med"), 2 to SyncValue.Text("Example"), 3 to SyncValue.Text("earlier"),
        4 to SyncValue.Text("medication"), 5 to SyncValue.Text("[]"), 6 to SyncValue.Int64(1),
        8 to SyncValue.Text("ACTIVE"), 9 to SyncValue.Text("START"),
        11 to SyncValue.Int64(1), 12 to SyncValue.Int64(5),
    ))
    private val dose = SyncRecord(MEDICATION_DOSE, "entry", Hlc.of(6, 0, 1), null, mapOf(
        1 to SyncValue.Int64(1), 2 to SyncValue.Text("med"), 3 to SyncValue.Int64(8),
        4 to SyncValue.Bool(true), 5 to SyncValue.Int64(6), 8 to SyncValue.Text("rx"),
    ))

    private suspend fun plan(
        backup: RestoreTestBackup,
        local: List<SyncRecord> = emptyList(),
    ): RestorePreviews = backup.read().use { data ->
        val settings = SettingsKvSyncMapper({ emptyMap() }) { _, _ -> error("Preview wrote settings") }
        val versions = RestoreVersions()
        local.forEach { versions.simulate(it) }
        val owners = local.filter { it.type == MEMBER }
        val snapshot = RestoreSnapshot(
            versions, owners.firstOrNull()?.pk, owners.associate { it.pk to it.pk },
            careGrantCount = 2, settings = settings.planRestore(data.settings()),
        )
        val replace = RestorePlanBuilder(data, snapshot, ImportMode.Replace).preview()
        val merge = RestorePlanBuilder(data, snapshot, ImportMode.Merge).preview()
        RestorePreviews(merge, replace)
    }

    @Test fun ownerRemapLocalVersionsAndReplaceLossHaveSeparateCounts() = runTest {
        val local = listOf(
            member("local"), reading("newer", 20), reading("older", 1), reading("same", 5),
            reading("absent", 1), reading("deleted", 5),
            SyncRecord(CHAT_SESSION, "chat", Hlc.ZERO, null, mapOf(1 to SyncValue.Text("title"))),
        )
        val data = RestoreTestBackup(listOf(
            member("backup"), member("relative", false),
            reading("newer", 5), reading("older", 5), reading("same", 5), reading("added", 5, "relative"),
            reading("deleted", 10).copy(deletedAt = 10, payload = emptyMap()),
            reading("other", 5).copy(type = BLOB_META),
        ))
        val previews = plan(data, local)
        val merge = previews.merge
        assertEquals(2, merge.memberMappings.size)
        assertEquals(MemberMapping("backup", "local", true, true), merge.memberMappings.first())
        assertEquals(1, merge.total(RemapOwner))
        assertEquals(mapOf(KeepNewerLocal to 1, Update to 1, Duplicate to 1, Insert to 1, Delete to 1), merge.counts[BP_READING])
        assertEquals(1, merge.total(SkipUnsupported))
        assertEquals(2, merge.careGrantCount)
        assertFalse(merge.chatLossWarning)
        assertTrue(merge.removedByReplace.isEmpty())
        val replace = previews.replace
        assertTrue(replace.chatLossWarning)
        assertTrue(replace.memberMappings.first().replacesOwner)
        assertEquals(0, replace.total(RemapOwner))
        assertEquals(mapOf(MEMBER to 1, BP_READING to 2, CHAT_SESSION to 1), replace.removedByReplace)
        assertEquals(1, replace.total(RecordTombstone))
        assertEquals(6, replace.total(Insert))
        assertEquals(0, replace.total(KeepNewerLocal))
        assertEquals(Hlc.ZERO, data.clock.lastSeen)
    }

    @Test fun prescriptionSnapshotsAreOrderedBeforeLinkedDosesAndVerifiedInBothModes() = runTest {
        val data = RestoreTestBackup(listOf(dose, revision, medication, member("backup")), schema = 26)
        val previews = plan(data)
        for (mode in ImportMode.entries) {
            val summary = previews.forMode(mode)
            assertEquals(26, summary.schemaVersion)
            assertTrue(summary.canRestore)
            assertEquals(1, summary.recordCounts[MEDICATION_REVISION])
            assertEquals(mapOf(Insert to 1), summary.counts[MEDICATION_REVISION])
            assertEquals(mapOf(Insert to 1), summary.counts[MEDICATION_DOSE])
            val result = RestoreResult(
                mode = mode, counts = summary.counts, memberMappings = summary.memberMappings, careGrantCount = 2,
            )
            summary.verifyRoomResult(result)
            assertThrows(StaleRestorePreviewException::class.java) {
                summary.verifyRoomResult(result.copy(counts = result.counts - MEDICATION_REVISION))
            }
        }
        val repeat = plan(data, listOf(member("backup"), medication, revision, dose))
        assertEquals(mapOf(Duplicate to 1), repeat.merge.counts[MEDICATION_REVISION])
        assertEquals(mapOf(Duplicate to 1), repeat.merge.counts[MEDICATION_DOSE])
        val invalid = revision.copy(payload = revision.payload + (5 to SyncValue.Text("bad schedule")))
        val invalidPlan = plan(RestoreTestBackup(listOf(member("backup"), medication, invalid, dose), schema = 26))
        assertEquals(2, invalidPlan.merge.total(SkipInvalid))
        assertFalse(invalidPlan.replace.canRestore)
    }

    @Test fun schema25KeepsLegacyDosesAndWarnsOfSnapshotLossOnlyForReplacement() = runTest {
        val old = RestoreTestBackup(listOf(member("backup"), medication, dose.copy(payload = dose.payload - 8)))
        val previews = plan(old, listOf(member("backup"), medication, revision))
        assertTrue(previews.replace.canRestore)
        assertEquals(25, previews.replace.schemaVersion)
        assertEquals(1, previews.replace.removedByReplace[MEDICATION_REVISION])
        assertEquals(mapOf(Insert to 1), previews.replace.counts[MEDICATION_DOSE])
        assertTrue(previews.merge.removedByReplace.isEmpty())
        assertEquals(mapOf(Insert to 1), previews.merge.counts[MEDICATION_DOSE])
        assertFalse(MEDICATION_REVISION in previews.merge.counts)
    }

    @Test fun explicitErasureCountsCascadesAndBlocksStaleChildRecords() = runTest {
        val schedule = SyncRecord(MEDICATION_SCHEDULE, "slot", medication.hlc, null, mapOf(1 to SyncValue.Text("med")))
        val marker = requireNotNull(TombstoneEntity(
            "medication", "med", Hlc.of(10, 0, 1).packed, 10, permanentDelete = true,
        ).toSyncRecord())
        val data = RestoreTestBackup(listOf(member("backup"), marker, dose, revision, schedule), schema = 26)
        val previews = plan(data, listOf(member("backup"), medication, schedule, revision, dose))
        assertEquals(mapOf(Delete to 1), previews.merge.counts[MEDICATION])
        assertEquals(mapOf(MEDICATION_DOSE to 1, MEDICATION_REVISION to 1, MEDICATION_SCHEDULE to 1),
            previews.merge.cascadeDeletes)
        assertEquals(3, previews.merge.total(KeepNewerLocal))
        assertEquals(1, previews.replace.total(RecordTombstone))
        assertTrue(previews.replace.canRestore)
        val legacy = RestoreTestBackup(listOf(member("backup"), marker.copy(payload = emptyMap())), schema = 23)
        val legacyMerge = plan(legacy, listOf(member("backup"), medication, schedule, revision, dose)).merge
        assertEquals(mapOf(Update to 1), legacyMerge.counts[MEDICATION])
        assertTrue(legacyMerge.cascadeDeletes.isEmpty())
    }

    @Test fun preMemberBackupNeedsNoSyntheticOwnerDuringPreview() = runTest {
        val row = reading("old", 1).let { it.copy(payload = it.payload - 17 + (9 to SyncValue.Text("old.jpg"))) }
        val data = RestoreTestBackup(listOf(row), version = 1)
        val merge = plan(data).merge
        assertTrue(merge.memberMappings.single().legacy)
        assertEquals(1, merge.total(Insert))
        assertEquals(1, merge.photoReferences)
        assertEquals(123L, merge.createdAt)
        assertEquals(1, merge.backupVersion)
        assertEquals(Hlc.ZERO, data.clock.lastSeen)
    }

    @Test fun inconsistentOwnershipCannotSilentlyReassignHistory() = runTest {
        val mixed = RestoreTestBackup(listOf(member("backup"), reading("missing", 1, "missing")))
        val previews = plan(mixed)
        assertEquals(1, previews.merge.total(SkipInvalid))
        assertFalse(previews.replace.canRestore)
        val invalid = RestoreTestBackup(listOf(member("one"), member("two")))
        assertTrue(runCatching { plan(invalid) }.isFailure)
    }

    @Test fun memberIdCollisionCannotDemoteLocalOwnerOrMixRelativeReadingsIntoSelf() = runTest {
        val data = RestoreTestBackup(listOf(
            member("backup"), member("local", owner = false), reading("relative", 1, "local"),
        ))
        val previews = plan(data, listOf(member("local")))
        assertTrue(previews.merge.memberMappings.last().skipped)
        assertEquals(2, previews.merge.total(SkipInvalid))
        assertEquals(0, previews.merge.total(Insert))
        assertEquals(3, previews.replace.total(Insert))
    }

    @Test fun settingsAndRepeatedIdsCountEachBlockOnce() = runTest {
        val preference = SyncRecord(SETTINGS_KV, "weight_unit", Hlc.of(1, 0, 1), null,
            mapOf(1 to SyncValue.Int64(4), 2 to SyncValue.Text("kg")))
        val row = reading("same", 1)
        val data = RestoreTestBackup(listOf(member("backup"), row, row, preference, preference))
        val merge = plan(data, listOf(member("backup"), row)).merge
        assertEquals(0, merge.counts[BP_READING]?.get(Insert) ?: 0)
        assertEquals(1, merge.settingsChanges)
        assertEquals(setOf("weight_unit"), merge.changedSettingKeys)
        assertEquals(4, merge.total(Duplicate))
        assertEquals(5, RestoreDecision.entries.sumOf { merge.total(it) })
    }

    @Test fun maximumSizedRecordIndexCanPlanBothModesWithoutRetainingHealthModels() = runTest {
        val row = reading("repeat", 10)
        val records = List(BackupCodec.MAX_RECORDS) { if (it == 0) member("backup") else row }
        val data = RestoreTestBackup(records)
        val previews = plan(data)
        for (mode in ImportMode.entries) {
            val summary = previews.forMode(mode)
            assertEquals(BackupCodec.MAX_RECORDS - 2, summary.total(Duplicate))
            assertEquals(2, summary.total(Insert))
            assertEquals(2, summary.counts.size)
            assertEquals(BackupCodec.MAX_RECORDS, summary.recordCounts.values.sum())
        }
        assertEquals(Hlc.ZERO, data.clock.lastSeen)
    }

    @Test fun changedContentOrExpiredPreviewRequiresReinspection() {
        val p = RestorePreview(sourceFingerprint = "source", localFingerprint = "local", checkedAtNanos = 10)
        p.verify("source", "local", 11)
        assertThrows(StaleRestorePreviewException::class.java) { p.verify("changed", "local", 11) }
        assertThrows(StaleRestorePreviewException::class.java) { p.verify("source", "changed", 11) }
        assertThrows(StaleRestorePreviewException::class.java) { p.verify("source", "local", TimeUnit.MINUTES.toNanos(16)) }
    }
}
