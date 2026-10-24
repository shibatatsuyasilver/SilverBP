package com.silverbp.android.backup

import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BackupRestoreValidationTest {
    @Test fun futureClockAnywhereInBackupPreventsAllRestoreMutations() = runTest {
        val now = 1_700_000_000_000L
        var persisted = 0
        val clock = HlcClock(nodeId = 1, now = { now }, persist = { persisted++ })
        val valid = record(now)
        val poisoned = record(now + HlcClock.MAX_REMOTE_FUTURE_SKEW_MS + 1)
        for (records in listOf(listOf(poisoned, valid), listOf(valid, poisoned))) {
            var restored = false
            val failure = runCatching {
                BackupManager.withValidatedRestoreRecords(records, clock) {
                    restored = true
                }
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertFalse(restored)
            assertEquals(Hlc.ZERO, clock.lastSeen)
            assertEquals(0, persisted)
        }
    }

    @Test fun pastAndBoundaryClocksRemainRestorableWithoutAdvancingTheClockDuringValidation() = runTest {
        val now = 1_700_000_000_000L
        val clock = HlcClock(nodeId = 1, now = { now })
        val result = BackupManager.withValidatedRestoreRecords(
            listOf(record(0), record(now + HlcClock.MAX_REMOTE_FUTURE_SKEW_MS)), clock,
        ) { "restored" }
        assertEquals("restored", result)
        assertEquals(Hlc.ZERO, clock.lastSeen)
    }

    private fun record(physicalMs: Long) = SyncRecord(
        type = SyncEntityType.BP_READING,
        pk = "reading",
        hlc = Hlc.of(physicalMs, 0, 2),
        deletedAt = null,
        payload = emptyMap(),
    )
}
