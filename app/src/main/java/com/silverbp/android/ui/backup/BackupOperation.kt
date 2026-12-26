package com.silverbp.android.ui.backup

import androidx.annotation.StringRes
import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.BackupManager.Phase
import com.silverbp.android.backup.RestorePreviews
import com.silverbp.android.backup.RestoreResult

/** Per-screen operation, independent of the process-wide auto-backup worker and its last outcome. */
internal sealed interface BackupOperation {
    data object Idle : BackupOperation
    data object Exporting : BackupOperation
    data class Exported(val phase: Phase) : BackupOperation
    data object Checking : BackupOperation
    data class Review(
        val previews: RestorePreviews,
        val mode: ImportMode = ImportMode.Merge,
        val backupSucceeded: Boolean? = null,
    ) : BackupOperation
    data object Restoring : BackupOperation
    data class Error(@param:StringRes @get:StringRes val message: Int) : BackupOperation
    data class Complete(
        val result: RestoreResult,
        val retrying: Boolean = false,
        val retryFailed: Boolean = false,
    ) : BackupOperation

    val busy: Boolean
        get() = this == Exporting || this == Checking || this == Restoring || (this is Complete && retrying)

    /** Never reuse a previous export's terminal status when starting a new operation. */
    fun exportProgress(latest: Phase): Phase? = when (this) {
        Exporting -> when (latest) {
            Phase.Idle, is Phase.Success, is Phase.Failure -> Phase.Collecting(0)
            else -> latest
        }
        is Exported -> phase
        else -> null
    }
}
