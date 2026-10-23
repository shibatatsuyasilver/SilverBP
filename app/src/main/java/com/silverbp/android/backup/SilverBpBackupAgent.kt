package com.silverbp.android.backup

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File
import java.io.FileInputStream

/**
 * System backup and restore are disabled for every app-controlled file.
 * The only supported transfer path is explicit authenticated `.sbpbk` import.
 * A no-op agent supplements the XML exclusions for old/OEM backup datasets.
 */
class SilverBpBackupAgent : BackupAgent() {

    override fun onFullBackup(data: FullBackupDataOutput) {
        Log.i(TAG, "System backup skipped; use SilverBP encrypted Drive backup for health data.")
    }

    /** Consume each legacy restore entry without creating or overwriting files. */
    override fun onRestoreFile(
        data: ParcelFileDescriptor,
        size: Long,
        destination: File,
        type: Int,
        mode: Long,
        mtime: Long,
    ) {
        // Older/OEM datasets may include files absent from today's exclusion
        // list (photos, temporary preferences, future tables). System restore
        // has no supported payload: consume every entry without writing it.
        discardRestoreStream(data, size)
    }

    /**
     * 把這個 restore entry 的 [size] bytes 從串流讀掉但不落地任何檔案. 等同
     * super(`FullBackup.restoreFile`)的讀取行為,只是丟棄而非寫回 ——
     * 維持後續 tar entry 的框架不錯位. 不關閉 fd(由 framework 擁有/關閉).
     */
    private fun discardRestoreStream(data: ParcelFileDescriptor, size: Long) {
        if (size <= 0L) return
        val input = FileInputStream(data.fileDescriptor)
        val buffer = ByteArray(32 * 1024)
        var remaining = size
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read < 0) break
            remaining -= read.toLong()
        }
    }

    // Key-Value backup 路徑沒在用 — 但 BackupAgent 必須實作這兩個方法. 留空.
    override fun onBackup(
        oldState: ParcelFileDescriptor?,
        data: BackupDataOutput,
        newState: ParcelFileDescriptor,
    ) {
        // 走 Full Backup;K/V 路徑不使用.
    }

    override fun onRestore(
        data: BackupDataInput,
        appVersionCode: Int,
        newState: ParcelFileDescriptor,
    ) {
        // 走 Full Backup 還原.
    }

    companion object {
        private const val TAG = "SilverBpBackupAgent"
    }
}
