package com.silverbp.android.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.settings.KvValue
import com.silverbp.android.sync.engine.SyncEntityType.BP_READING
import com.silverbp.android.sync.engine.SyncEntityType.CHAT_MESSAGE
import com.silverbp.android.sync.engine.SyncEntityType.MEDICATION_SCHEDULE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestorePreviewReadOnlyTest {
    @Test fun bothModesAndAbandonmentLeaveAllTablesAndClockUntouched() = runBlocking {
        val bytes = familyBackup()
        RestoreFixture().use { local ->
            local.seedLocal(extraRows = 510)
            val before = local.state()
            val plans = local.preview(bytes)
            assertEquals(513, plans.merge.localCounts[BP_READING])
            assertEquals(2, plans.merge.total(RestoreDecision.KeepNewerLocal))
            assertEquals(1, plans.merge.careGrantCount)
            assertTrue(plans.merge.memberMappings.single { it.isOwner }.remapped)
            assertTrue(plans.replace.chatLossWarning)
            assertEquals(511, plans.replace.removedByReplace[BP_READING])
            assertEquals(1, plans.replace.removedByReplace[CHAT_MESSAGE])
            assertEquals(1, plans.replace.removedByReplace[MEDICATION_SCHEDULE])
            assertEquals(1, plans.replace.settingsChanges)
            assertTrue(before == local.state())
        }
    }

    @Test fun wrongCodeAndTruncationCannotStartRestoreOrAffectAnyState() = runBlocking {
        val bytes = familyBackup()
        RestoreFixture().use { local ->
            local.seedLocal()
            val before = local.state()
            val wrong = runCatching { local.manager.preview(bytes.inputStream(), RecoveryCode.generate()) }
            assertTrue(wrong.exceptionOrNull() is InvalidRecoveryCodeException)
            assertTrue(runCatching { local.preview(bytes.copyOf(bytes.size - 1)) }.isFailure)
            assertTrue(before == local.state())
        }
    }

    @Test fun staleSourceLocalRowAndSettingsAreRejectedBeforeRevocation() = runBlocking {
        val bytes = familyBackup()
        RestoreFixture().use { local ->
            local.seedLocal()
            val plan = local.preview(bytes).replace
            suspend fun assertStale(source: ByteArray) {
                val before = local.state()
                val result = runCatching { local.restore(source, plan) }
                assertTrue(result.exceptionOrNull() is StaleRestorePreviewException)
                assertTrue(before == local.state())
            }
            assertStale(bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            local.settings["app_theme_mode"] = KvValue.T("system")
            assertStale(bytes)
            local.settings["app_theme_mode"] = KvValue.T("dark")
            // Even writes that leave the HLC and total counts unchanged invalidate a preview.
            local.db.openHelper.writableDatabase.execSQL("UPDATE bp_reading SET note = 'edit' WHERE id = 'newer'")
            assertStale(bytes)
        }
    }
}
