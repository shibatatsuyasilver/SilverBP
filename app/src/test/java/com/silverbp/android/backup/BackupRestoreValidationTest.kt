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

    @Test fun encryptedInputRequiresMatchingCodeAndUnchangedSource() = runTest {
        val backup = RestoreTestBackup(listOf(record(10)))
        val fingerprint = backup.read(recovery = RecoveryCode.formatGrouped(backup.code)).use {
            assertEquals(record(10), it.roomRecords().single())
            it.fingerprint
        }
        for (badCode in listOf(null, "invalid", RecoveryCode.generate())) {
            val failure = runCatching { backup.read(recovery = badCode).close() }.exceptionOrNull()
            assertTrue(failure is InvalidRecoveryCodeException)
        }
        val changed = RestoreTestBackup(listOf(record(10)))
        val failure = runCatching { changed.read(expected = fingerprint).close() }.exceptionOrNull()
        assertTrue(failure is StaleRestorePreviewException)
        assertEquals(Hlc.ZERO, backup.clock.lastSeen)
    }

    @Test fun malformedOrIncompleteBackupCannotBePreviewed() = runTest {
        val backup = RestoreTestBackup(listOf(record(1)))
        val bytes = backup.bytes
        for (invalid in listOf(
            bytes.copyOf(bytes.size - 1),
            bytes + byteArrayOf(0),
            bytes.copyOf().apply { this[lastIndex] = (last() + 1).toByte() },
            bytes.copyOf().apply { this[0] = 0 },
        )) assertTrue(runCatching { backup.read(input = invalid).close() }.isFailure)
        for (invalid in listOf(
            RestoreTestBackup(listOf(record(1)), declaredCount = 0),
            RestoreTestBackup(listOf(record(1)), declaredCount = 2),
            RestoreTestBackup(listOf(record(1)), manifestChat = true),
            RestoreTestBackup(listOf(record(1).copy(type = SyncEntityType.CHAT_MESSAGE))),
            RestoreTestBackup(listOf(record(1), record(2_000_000))),
        )) {
            assertTrue(runCatching { invalid.read().close() }.isFailure)
            assertEquals(Hlc.ZERO, invalid.clock.lastSeen)
        }
    }

    @Test fun preMemberBackupRetainsMissingFieldsAndVersion() = runTest {
        RestoreTestBackup(listOf(record(1)), version = 1).read().use {
            assertEquals(1, it.header.formatVersion)
            assertEquals(17, it.header.schemaVersion)
            assertTrue(it.members().none())
            assertNull(it.roomRecords().single().payload[17])
        }
    }

    private fun record(physicalMs: Long) = SyncRecord(
        type = SyncEntityType.BP_READING,
        pk = "reading",
        hlc = Hlc.of(physicalMs, 0, 2),
        deletedAt = null,
        payload = emptyMap(),
    )
}
