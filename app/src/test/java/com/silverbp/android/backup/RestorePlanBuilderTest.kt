package com.silverbp.android.backup

import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.RestoreDecision.*
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.SettingsKvSyncMapper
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
