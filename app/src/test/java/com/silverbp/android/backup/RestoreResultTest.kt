package com.silverbp.android.backup

import com.silverbp.android.backup.RestoreDecision.*
import com.silverbp.android.settings.KvValue
import com.silverbp.android.sync.SettingsRestorePlan
import com.silverbp.android.sync.engine.SyncEntityType.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RestoreResultTest {
    private val room = RestoreResult(
        counts = mapOf(BP_READING to mapOf(Insert to 2, KeepNewerLocal to 3), BLOB_META to mapOf(SkipUnsupported to 1)),
        unknownRecords = mapOf(99 to 2, 100 to 1),
        careGrantCount = 2,
    )
    private val settings = SettingsRestorePlan(
        localFingerprint = "initial",
        counts = mapOf(Insert to 1, Update to 1, SkipInvalid to 1, Duplicate to 2),
        changes = mapOf("glucose_unit" to KvValue.T("mgdl"), "weight_unit" to KvValue.T("kg")),
        expectedFingerprint = "edited keys",
    )

    @Test fun unknownAndKnownUnsupportedRecordsAreCountedOnce() {
        assertEquals(4, room.total(SkipUnsupported))
        assertEquals(2, room.total(Insert))
        assertEquals(3, room.total(KeepNewerLocal))
        assertEquals(9, RestoreDecision.entries.sumOf { room.total(it) })
    }

    @Test fun retryOnlyAppliesPendingSettingsAndCorrectsFailedCounts() = runTest {
        val partial = room.finishSettings(settings) { throw IOException() }
        assertTrue(partial.settingsRetryable)
        assertEquals(2, partial.total(Failed))
        assertEquals(1, partial.total(SkipInvalid))
        assertEquals(2, partial.total(Duplicate))
        assertEquals(0, partial.settingsChanges)
        assertEquals(2, partial.total(Insert))
        assertEquals(2, partial.careGrantCount)
        var writes = 0
        val result = partial.finishSettings(requireNotNull(partial.retry).plan) { batch ->
            assertSame(settings, batch)
            writes++
        }
        assertEquals(1, writes)
        assertFalse(result.settingsRetryable)
        assertEquals(0, result.total(Failed))
        assertEquals(2, result.settingsChanges)
        assertEquals(settings.counts, result.counts[SETTINGS_KV])
        assertEquals(room.counts[BP_READING], result.counts[BP_READING])
        assertEquals(room.careGrantCount, result.careGrantCount)
    }

    @Test fun verificationChecksRoomImpactsBeforeSettingsAreWritten() {
        val preview = RestorePreview(
            counts = room.counts + (SETTINGS_KV to settings.counts),
            careGrantCount = room.careGrantCount,
            unknownRecords = room.unknownRecords,
        )
        preview.verifyRoomResult(room)
        for (unexpected in listOf(
            room.copy(careGrantCount = 1),
            room.copy(counts = room.counts - BP_READING),
            room.copy(cascadeDeletes = mapOf(READING_TAG to 1)),
            room.copy(removedByReplace = mapOf(CHAT_SESSION to 1)),
        )) assertThrows(StaleRestorePreviewException::class.java) { preview.verifyRoomResult(unexpected) }
    }

    @Test fun noOpSettingsNeedNoDataStoreEdit() = runTest {
        val duplicates = SettingsRestorePlan("", mapOf(Duplicate to 1), emptyMap(), "")
        val result = room.finishSettings(duplicates) { error("Nothing to write") }
        assertFalse(result.settingsRetryable)
        assertEquals(1, result.total(Duplicate))
        assertEquals(0, result.settingsChanges)
    }
}
