package com.silverbp.android.ui.backup

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.silverbp.android.R
import com.silverbp.android.backup.BackupLimitException
import com.silverbp.android.backup.BackupManager
import com.silverbp.android.backup.RecoveryCode
import com.silverbp.android.backup.RecoveryCodeStore
import com.silverbp.android.backup.InvalidRecoveryCodeException
import com.silverbp.android.backup.StaleRestorePreviewException
import com.silverbp.android.backup.auto.AutoBackupFrequency
import com.silverbp.android.backup.auto.AutoBackupWorker
import com.silverbp.android.backup.auto.GoogleAuthClient
import com.silverbp.android.backup.auto.GoogleDriveBackupClient
import com.silverbp.android.di.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/**
 * Backs the expanded BackupScreen — handles both the existing manual
 * SAF export/import flows and the new Google Drive auto-backup feature.
 *
 * Auto-backup flow:
 *  - UI calls [startGoogleConnect]; ViewModel either finishes silently or
 *    surfaces an [IntentSender] in [pendingConsentIntent] for the UI to
 *    launch through `rememberLauncherForActivityResult(StartIntentSenderForResult)`.
 *  - Once the launcher returns, UI calls [completeGoogleConsent] with the
 *    Intent and the ViewModel finalises by hitting Drive's `/about` to
 *    record the linked email + permission id.
 *  - [setFrequency] persists the cadence and reschedules WorkManager.
 *  - [backupNow] kicks an immediate one-shot upload through the same worker.
 *  - [refreshDriveListings] / [previewDrive] back the new Drive restore
 *    sub-flow that's required because `drive.appdata` is invisible in the
 *    user's regular Drive UI.
 */
class BackupViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx get() = getApplication<Application>()
    private val backupManager: BackupManager = ServiceLocator.backupManager
    private val recoveryStore: RecoveryCodeStore by lazy { RecoveryCodeStore.create(ctx) }

    private val auth = ServiceLocator.googleAuthClient
    private val drive = ServiceLocator.googleDriveBackupClient
    private val scheduler = ServiceLocator.autoBackupScheduler
    private val settings = ServiceLocator.userSettings

    val exportPhase: StateFlow<BackupManager.Phase> get() = backupManager.exportPhase

    private val _pendingRecoveryCode = MutableStateFlow<String?>(null)
    /**
     * 首次匯出時剛生成、尚未經使用者驗證 retype 的恢復碼(52 字元正規化形式).
     * Verify 通過後寫入 [RecoveryCodeStore] 並清掉這個 state.
     */
    val pendingRecoveryCode: StateFlow<String?> = _pendingRecoveryCode.asStateFlow()

    // ============================================================
    // Recovery code helpers (reused by both manual export and the
    // auto-backup recovery-code gate)
    // ============================================================

    /** 已存在的恢復碼(若存在). Null 表示首次匯出,需先生成. */
    fun storedRecoveryCode(): String? = recoveryStore.get()

    fun grouped(code: String): String = RecoveryCode.formatGrouped(code)

    fun generateRecoveryCode() {
        _pendingRecoveryCode.value = RecoveryCode.generate()
    }

    fun verifyGroupMatches(groupIndex: Int, userInput: String): Boolean {
        val pending = _pendingRecoveryCode.value ?: return false
        val expected = RecoveryCode.groupAt(pending, groupIndex)
        return RecoveryCode.canonicalize(userInput).equals(expected, ignoreCase = true)
    }

    fun commitRecoveryCode() {
        val code = _pendingRecoveryCode.value ?: return
        recoveryStore.set(code)
        _pendingRecoveryCode.value = null
    }

    fun rotateRecoveryCode() {
        recoveryStore.clear()
        _pendingRecoveryCode.value = RecoveryCode.generate()
    }

    /**
     * Copy a recovery code to the system clipboard with the
     * `EXTRA_IS_SENSITIVE` flag so Android 13+ doesn't render the value in
     * the floating clipboard preview that pops over the keyboard.
     */
    fun copyRecoveryCodeToClipboard(code: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("SilverBP recovery code", grouped(code))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
    }

    // ============================================================
    // One manual operation at a time. No recovery code, URI or decoded record goes
    // into saved state, a navigation argument, or a worker request.
    private val _operation = MutableStateFlow<BackupOperation>(BackupOperation.Idle)
    internal val operation = _operation.asStateFlow()
    private var inspection: Job? = null
    private var restoreSource: RestoreSource? = null
    private var restoreCode: String? = null

    private sealed interface RestoreSource {
        class Local(val uri: Uri) : RestoreSource
        class Drive(val fileId: String) : RestoreSource
    }

    private class DriveLinkRequired : IOException()

    fun export(
        uri: Uri,
        passphrase: String,
        options: BackupManager.ExportOptions = BackupManager.ExportOptions(),
    ) {
        val current = _operation.value
        if (current.busy) return
        val review = current as? BackupOperation.Review
        _operation.value = BackupOperation.Exporting
        viewModelScope.launch {
            val phase = try {
                withContext(Dispatchers.IO) {
                    check(uri != (restoreSource as? RestoreSource.Local)?.uri)
                    val out = ctx.contentResolver.openOutputStream(uri) ?: throw IOException()
                    out.use { backupManager.export(it, passphrase, options) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                BackupManager.Phase.Failure(IOException(ctx.getString(R.string.restore_export_failed)))
            }
            // Backup first never implies permission to replace. A second explicit
            // confirmation is required, and restore will still check for changes.
            _operation.value = review?.copy(backupSucceeded = phase is BackupManager.Phase.Success)
                ?: BackupOperation.Exported(phase)
        }
    }

    fun previewFile(uri: Uri, passphrase: String?) = checkBackup(RestoreSource.Local(uri), passphrase)

    fun previewDrive(fileId: String, passphrase: String?) = checkBackup(RestoreSource.Drive(fileId), passphrase)

    fun recheckBackup(passphrase: String?) {
        restoreSource?.let { checkBackup(it, passphrase) }
    }

    private fun checkBackup(source: RestoreSource, passphrase: String?) {
        if (_operation.value.busy) return
        restoreSource = source
        restoreCode = null
        _operation.value = BackupOperation.Checking
        inspection = viewModelScope.launch {
            try {
                val previews = readBackup(source) { backupManager.preview(it, passphrase) }
                restoreCode = passphrase
                _operation.value = BackupOperation.Review(previews)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _operation.value = restoreError(e, R.string.restore_check_failed)
            }
        }
    }

    fun chooseMode(mode: BackupManager.ImportMode) {
        val review = _operation.value as? BackupOperation.Review ?: return
        _operation.value = review.copy(mode = mode)
    }

    fun confirmRestore() {
        val review = _operation.value as? BackupOperation.Review ?: return
        val source = restoreSource ?: return
        val preview = review.previews.forMode(review.mode)
        if (!preview.canRestore) return
        val code = restoreCode
        restoreCode = null
        _operation.value = BackupOperation.Restoring
        // The confirmed transaction must finish even if the view disappears.
        ServiceLocator.applicationScope.launch {
            try {
                val result = readBackup(source) {
                    backupManager.restore(it, code, preview)
                }
                _operation.value = BackupOperation.Complete(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _operation.value = restoreError(e, R.string.restore_apply_failed)
            }
        }
    }

    fun retrySettings() {
        val complete = _operation.value as? BackupOperation.Complete ?: return
        if (complete.retrying || !complete.result.settingsRetryable) return
        _operation.value = complete.copy(retrying = true, retryFailed = false)
        viewModelScope.launch {
            _operation.value = try {
                val result = withContext(Dispatchers.IO) { backupManager.retrySettings(complete.result) }
                BackupOperation.Complete(result, retryFailed = result.settingsRetryable)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                complete.copy(retryFailed = true)
            }
        }
    }

    fun closeRestore(): Boolean {
        val state = _operation.value
        if (state.busy && state != BackupOperation.Checking) return false
        inspection?.cancel()
        inspection = null
        restoreSource = null
        restoreCode = null
        _operation.value = BackupOperation.Idle
        return true
    }

    private fun restoreError(error: Exception, @StringRes fallback: Int) = BackupOperation.Error(
        when (error) {
            is BackupLimitException -> R.string.restore_limit
            is InvalidRecoveryCodeException -> R.string.backup_err_unwrap_key
            is StaleRestorePreviewException -> R.string.restore_stale
            is DriveLinkRequired -> R.string.backup_need_relink
            else -> fallback
        },
    )

    /** Always reopen the selected file or download a fresh response, including at confirmation. */
    private suspend fun <T> readBackup(source: RestoreSource, read: suspend (InputStream) -> T): T =
        withContext(Dispatchers.IO) {
            when (source) {
                is RestoreSource.Local -> {
                    val input = ctx.contentResolver.openInputStream(source.uri) ?: throw IOException()
                    try {
                        read(input)
                    } finally {
                        // A failing provider close must not turn a committed restore into a failure.
                        try { input.close() } catch (_: IOException) { }
                    }
                }
                is RestoreSource.Drive -> {
                    val email = settings.flow.first().googleAccountEmail
                    if (email.isBlank()) throw DriveLinkRequired()
                    val grant = auth.requestDriveToken(email) as? GoogleAuthClient.TokenResult.Granted
                        ?: throw DriveLinkRequired()
                    drive.withBackupStream(source.fileId, grant.accessToken, read)
                }
            }
        }

    // ============================================================
    // Auto-backup state
    // ============================================================

    /**
     * Whether an AutoBackupWorker is currently running.
     *
     * Discrimination matters because **periodic workers sit in ENQUEUED between
     * runs** — that's their idle state, not "in progress". One-shot workers,
     * by contrast, are ENQUEUED only briefly before transitioning to RUNNING,
     * so we treat their ENQUEUED as "about to run".
     */
    val autoBackupRunning: StateFlow<Boolean> = run {
        val wm = WorkManager.getInstance(ctx)
        val periodic = wm.getWorkInfosForUniqueWorkFlow(AutoBackupWorker.UNIQUE_NAME)
        val once = wm.getWorkInfosForUniqueWorkFlow("${AutoBackupWorker.UNIQUE_NAME}.once")
        combine(periodic, once) { a, b ->
            val periodicRunning = a.any { it.state == WorkInfo.State.RUNNING }
            val onceActive = b.any {
                it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
            }
            periodicRunning || onceActive
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    }

    private val _pendingConsentIntent = MutableStateFlow<IntentSender?>(null)
    val pendingConsentIntent: StateFlow<IntentSender?> = _pendingConsentIntent.asStateFlow()

    private val _autoBackupErrors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val autoBackupErrors: SharedFlow<String> = _autoBackupErrors.asSharedFlow()

    /**
     * Start linking a Google account. Either resolves silently (rare —
     * implies the system already had this scope granted to this app) or
     * publishes an [IntentSender] on [pendingConsentIntent] for the UI to
     * launch via ActivityResultLauncher.
     */
    fun startGoogleConnect() {
        viewModelScope.launch {
            try {
                when (val r = auth.requestDriveToken(null)) {
                    is GoogleAuthClient.TokenResult.Granted -> finishConnect(r.accessToken)
                    is GoogleAuthClient.TokenResult.NeedsConsent ->
                        _pendingConsentIntent.value = r.intentSender
                    GoogleAuthClient.TokenResult.Cancelled -> emitError(ctx.getString(R.string.backup_link_cancelled))
                }
            } catch (t: Throwable) {
                emitError(t.localizedMessage ?: ctx.getString(R.string.backup_link_failed))
            }
        }
    }

    /** Called by the UI from the ActivityResultLauncher callback. */
    fun completeGoogleConsent(data: Intent?) {
        _pendingConsentIntent.value = null
        viewModelScope.launch {
            try {
                when (val r = auth.parseConsentResult(data)) {
                    is GoogleAuthClient.TokenResult.Granted -> finishConnect(r.accessToken)
                    is GoogleAuthClient.TokenResult.NeedsConsent,
                    GoogleAuthClient.TokenResult.Cancelled -> emitError(ctx.getString(R.string.backup_consent_incomplete))
                }
            } catch (t: Throwable) {
                emitError(t.localizedMessage ?: ctx.getString(R.string.backup_auth_failed))
            }
        }
    }

    private suspend fun finishConnect(token: String) {
        val user = withContext(Dispatchers.IO) { drive.whoAmI(token) }
        settings.setGoogleAccount(user.email, user.permissionId)
    }

    /**
     * 解除 Google 連結. [deleteCloudBackups] = true(UI 預設勾選)時先盡力
     * 刪掉 appDataFolder 內所有備份檔再解除. 跑在 applicationScope —
     * 雲端刪除 + 清帳號必須跑完,不能因離開畫面被取消.
     */
    fun disconnectGoogle(deleteCloudBackups: Boolean = false) {
        ServiceLocator.applicationScope.launch {
            if (deleteCloudBackups) {
                deleteAllCloudBackups()
            }
            scheduler.cancel()
            settings.setAutoBackupFrequency(AutoBackupFrequency.Off)
            settings.clearGoogleAccount()
            // Mark the link as skipped so clearing the account here doesn't
            // re-trigger the first-launch sign-in gate and eject the user.
            settings.setSkippedGoogleLink(true)
        }
    }

    /**
     * Best-effort 刪除雲端所有備份檔. 拿不到 token(例如離線)或任一檔刪除
     * 失敗時提示使用者備份仍留在 Drive,但不阻止後續解除連結.
     */
    private suspend fun deleteAllCloudBackups() {
        val allDeleted = runCatching {
            val email = settings.flow.first().googleAccountEmail
            if (email.isBlank()) return
            val token = when (val r = auth.requestDriveToken(email)) {
                is GoogleAuthClient.TokenResult.Granted -> r.accessToken
                else -> error(ctx.getString(R.string.backup_need_relink))
            }
            // 逐檔 runCatching — 單檔失敗不擋下一檔,盡量刪乾淨.
            withContext(Dispatchers.IO) {
                // Only delete backups THIS app created (carrying our tag). A
                // cross-platform backup (e.g. the user's iPhone backup, untagged)
                // now also appears in listBackups but must be left untouched on
                // disconnect — so filter to our own before deleting.
                drive.listBackups(token)
                    .filter { drive.isDeletableBackup(it) }
                    .map { file -> runCatching { drive.deleteBackup(file, token) }.isSuccess }
                    .all { it }
            }
        }.getOrDefault(false)
        if (!allDeleted) {
            emitError(ctx.getString(R.string.backup_auto_delete_cloud_failed))
        }
    }

    fun setFrequency(freq: AutoBackupFrequency) {
        viewModelScope.launch {
            settings.setAutoBackupFrequency(freq)
            scheduler.enqueue(freq) // Off cancels internally
        }
    }

    fun backupNow() {
        scheduler.runNow()
    }

    // ============================================================
    // Drive restore (required since drive.appdata is invisible in the
    // user's regular Drive UI — they can only see backups through us).
    // ============================================================

    sealed class DriveListingState {
        object Idle : DriveListingState()
        object Loading : DriveListingState()
        data class Loaded(val files: List<GoogleDriveBackupClient.DriveBackupFile>) : DriveListingState()
        data class Failed(val message: String) : DriveListingState()
    }

    private val _driveListings = MutableStateFlow<DriveListingState>(DriveListingState.Idle)
    val driveListings: StateFlow<DriveListingState> = _driveListings.asStateFlow()

    fun refreshDriveListings() {
        viewModelScope.launch {
            _driveListings.value = DriveListingState.Loading
            try {
                val email = settings.flow.first().googleAccountEmail
                if (email.isBlank()) {
                    _driveListings.value = DriveListingState.Failed(ctx.getString(R.string.backup_not_linked))
                    return@launch
                }
                val token = when (val r = auth.requestDriveToken(email)) {
                    is GoogleAuthClient.TokenResult.Granted -> r.accessToken
                    else -> {
                        _driveListings.value = DriveListingState.Failed(ctx.getString(R.string.backup_need_relink))
                        return@launch
                    }
                }
                val list = withContext(Dispatchers.IO) { drive.listBackups(token) }
                _driveListings.value = DriveListingState.Loaded(list)
            } catch (t: Throwable) {
                _driveListings.value = DriveListingState.Failed(t.localizedMessage ?: ctx.getString(R.string.backup_read_failed))
            }
        }
    }

    fun resetDriveListings() {
        _driveListings.value = DriveListingState.Idle
    }

    private fun emitError(msg: String) {
        viewModelScope.launch { _autoBackupErrors.emit(msg) }
    }
}
