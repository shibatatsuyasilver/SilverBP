package com.silverbp.android.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.settings.KvValue
import com.silverbp.android.sync.engine.SyncEntityType.BP_READING
import com.silverbp.android.sync.engine.SyncEntityType.READING_TAG
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreApplyConsistencyTest {
    @Test fun exportThenRestoreUsesFreshProgressAndDoesNotReinsertUnchangedRows() = runBlocking {
        RestoreFixture().use { local ->
            val bytes = local.exportFamily()
            assertTrue(local.manager.exportPhase.value is BackupManager.Phase.Success)
            val plan = local.preview(bytes).merge
            assertEquals(BackupManager.Phase.Idle, local.manager.exportPhase.value)
            val result = local.restore(bytes, plan)
            assertEquals(plan.counts, result.counts)
            assertEquals(0, result.total(RestoreDecision.Insert))
            assertEquals(0, (local.manager.importPhase.value as BackupManager.Phase.Success).recordCount)
        }
    }

    @Test fun mergeMatchesPreviewPreservesNewerDataAndRemapsF03GroupOnlyToSelf() = runBlocking {
        val bytes = familyBackup()
        RestoreFixture().use { local ->
            val grant = local.seedLocal()
            val db = local.db
            val plan = local.preview(bytes).merge
            assertTrue(requireNotNull(db.careGrantDao().find(grant)).accepted)
            val result = local.restore(bytes, plan)
            assertEquals(plan.counts, result.counts)
            assertEquals(1, result.careGrantCount)
            assertFalse(requireNotNull(db.careGrantDao().find(grant)).accepted)
            assertEquals(1, result.total(RestoreDecision.RemapOwner))
            assertEquals(2, result.total(RestoreDecision.KeepNewerLocal))
            assertEquals(1, result.total(RestoreDecision.Delete))
            assertEquals(mapOf(READING_TAG to 1), result.cascadeDeletes)
            assertEquals(plan.cascadeDeletes, result.cascadeDeletes)
            assertTrue(db.tagDao().tagsFor("removed").isEmpty())
            assertEquals(1, db.tagDao().tagsFor("updated").size)
            assertEquals(3, result.counts[BP_READING]?.get(RestoreDecision.Insert))
            assertEquals(1, result.counts[BP_READING]?.get(RestoreDecision.Update))
            assertEquals(stamp(30), db.bpDao().findById("newer")?.hlcUpdatedAt)
            assertEquals(stamp(20), db.bpDao().findById("updated")?.hlcUpdatedAt)
            assertNull(db.bpDao().findById("deleted-here"))
            assertNull(db.bpDao().findById("removed"))
            assertEquals(stamp(20), db.syncDao().tombstoneFor("bp_reading", "removed")?.hlc)
            assertEquals("relative", db.bpDao().findById("relative-bp")?.memberId)
            assertNull(db.memberDao().findById("source"))
            for (sequence in 1..2) {
                val row = requireNotNull(db.bpDao().findById("group-$sequence"))
                assertEquals("self", row.memberId)
                assertEquals("session", row.measurementSessionId)
                assertEquals(sequence, row.measurementSequence)
                assertEquals(2, row.sessionTargetCount)
                assertEquals(90, row.sessionIntervalSeconds)
                assertEquals(92_000L, row.sessionEndedAt)
            }
            val again = local.preview(bytes).merge
            val merged = local.restore(bytes, again)
            assertEquals(again.counts, merged.counts)
            assertEquals(0, merged.total(RestoreDecision.Insert))
            assertEquals(0, merged.total(RestoreDecision.Update))
            assertEquals(0, merged.careGrantCount)
            assertTrue(merged.total(RestoreDecision.Duplicate) > 0)
        }
    }

    @Test fun legacyOwnerIsOnlyCreatedAfterConfirmation() = runBlocking {
        RestoreFixture().use { local ->
            val bytes = local.legacyBackup()
            val before = local.state()
            val plan = local.preview(bytes).replace
            assertEquals(17, plan.schemaVersion)
            assertTrue(plan.memberMappings.single().legacy)
            assertTrue(before == local.state())
            assertNull(local.db.memberDao().getOwner())
            val result = local.restore(bytes, plan)
            assertEquals(plan.counts, result.counts)
            val owner = requireNotNull(local.db.memberDao().getOwner())
            val restored = requireNotNull(local.db.bpDao().findById("legacy"))
            assertEquals(owner.id, restored.memberId)
            assertNull(restored.measurementSessionId)
        }
    }

    @Test fun injectedSqlFailureRollsBackClearingGrantsAndWritesTogether() = runBlocking {
        val bytes = familyBackup()
        RestoreFixture().use { local ->
            local.seedLocal()
            val plan = local.preview(bytes).replace
            val before = local.state()
            local.db.openHelper.writableDatabase.execSQL(
                """CREATE TRIGGER reject_reading BEFORE INSERT ON bp_reading
                   BEGIN SELECT RAISE(ABORT, 'injected failure'); END""",
            )
            val failure = runCatching { local.restore(bytes, plan) }.exceptionOrNull()
            assertTrue(failure is android.database.SQLException)
            assertTrue(before == local.state())
        }
    }

    @Test fun replaceCommitsOnceAndSettingsRetryCannotReplayRoomOrOverwriteInterveningChanges() = runBlocking {
        val bytes = familyBackup()
        RestoreFixture().use { local ->
            local.seedLocal()
            assertEquals("self", local.members.ownerId())
            val plan = local.preview(bytes).replace
            local.failSettings = true
            val partial = local.restore(bytes, plan)
            assertTrue(partial.settingsRetryable)
            assertEquals(1, partial.total(RestoreDecision.Failed))
            assertEquals(0, partial.settingsChanges)
            assertEquals(1, partial.careGrantCount)
            assertEquals(plan.removedByReplace, partial.removedByReplace)
            assertEquals("source", local.members.ownerId())
            assertNull(local.db.chatDao().latestSession())
            assertEquals(1, local.db.syncDao().allDevices().size)
            assertEquals(listOf("alarm"), local.cancelled)
            assertEquals(KvValue.T("dark"), local.settings["app_theme_mode"])
            val committedClock = local.clock.lastSeen
            local.failSettings = false
            local.settings["app_theme_mode"] = KvValue.T("system")
            val conflict = local.manager.retrySettings(partial)
            assertTrue(conflict.settingsRetryable)
            assertEquals(KvValue.T("system"), local.settings["app_theme_mode"])
            local.settings["app_theme_mode"] = KvValue.T("dark")
            val result = local.manager.retrySettings(conflict)
            assertFalse(result.settingsRetryable)
            assertEquals(KvValue.T("light"), local.settings["app_theme_mode"])
            assertEquals(plan.counts, result.counts)
            assertEquals(committedClock, local.clock.lastSeen)
            assertEquals(listOf("alarm"), local.cancelled)
        }
    }
}
