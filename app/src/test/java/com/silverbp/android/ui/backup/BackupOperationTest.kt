package com.silverbp.android.ui.backup

import com.silverbp.android.backup.BackupManager.Phase
import com.silverbp.android.backup.RestorePreview
import com.silverbp.android.backup.RestorePreviews
import com.silverbp.android.backup.RestoreResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupOperationTest {
    @Test fun exportThenImportNeverReusesTerminalExportStatus() {
        val success = Phase.Success(420, 12)
        val exported = BackupOperation.Exported(success)
        assertEquals(success, exported.exportProgress(Phase.Writing))
        val preview = RestorePreview()
        val reviewing = BackupOperation.Review(RestorePreviews(preview, preview))
        listOf(
            BackupOperation.Checking,
            BackupOperation.Error(0),
            reviewing,
            BackupOperation.Restoring,
            BackupOperation.Complete(RestoreResult()),
            BackupOperation.Idle,
        ).forEach {
            assertNull(it.exportProgress(success))
            assertNull(it.exportProgress(Phase.Failure(IllegalArgumentException())))
        }
        assertFalse(reviewing.busy)
        assertTrue(BackupOperation.Checking.busy)
        assertTrue(BackupOperation.Restoring.busy)
    }

    @Test fun secondExportStartsWithItsOwnProgressAndIgnoresWorkerCompletion() {
        val exporting = BackupOperation.Exporting
        assertEquals(Phase.Collecting(0), exporting.exportProgress(Phase.Success(20, 1)))
        assertEquals(Phase.Collecting(0), exporting.exportProgress(Phase.Failure(IllegalStateException())))
        assertEquals(Phase.Encrypting, exporting.exportProgress(Phase.Encrypting))
        assertTrue(exporting.busy)
    }
}
