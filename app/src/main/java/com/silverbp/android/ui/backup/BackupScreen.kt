package com.silverbp.android.ui.backup

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.backup.BackupManager
import com.silverbp.android.backup.auto.AutoBackupFrequency
import com.silverbp.android.backup.auto.GoogleDriveBackupClient
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.NavListRow
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.SettingsDivider
import com.silverbp.android.ui.components.SettingsGroup
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing

/**
 * 單一進入點 — 匯出、匯入、檢視恢復碼、自動備份四個流程都在這頁,以子對話框/區塊切換.
 *
 * 流程:
 *  - **自動備份**: 連結 Google 帳號 → 選頻率 (關閉 / 每日 / 每週 / 每月).
 *    觸發任一動作前若沒設恢復碼, 先彈出 ShowCode → VerifyCode gate.
 *  - **手動匯出**: 若沒存過恢復碼 → 先生成 + 讓使用者抄寫並驗證一組 → 寫入 store →
 *    SAF CreateDocument → 呼 BackupManager.export.
 *  - **匯入**: 來自 SAF 檔案或 Drive 列表 → 走 BackupManager.import.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    onBack: () -> Unit,
    vm: BackupViewModel = viewModel(),
) {
    val context = LocalContext.current
    val exportPhase by vm.exportPhase.collectAsStateWithLifecycle()
    val importPhase by vm.importPhase.collectAsStateWithLifecycle()
    val pending by vm.pendingRecoveryCode.collectAsStateWithLifecycle()
    val userSettings by ServiceLocator.userSettings.flow.collectAsStateWithLifecycle(initialValue = null)
    val pendingConsent by vm.pendingConsentIntent.collectAsStateWithLifecycle()
    val autoBackupRunning by vm.autoBackupRunning.collectAsStateWithLifecycle()

    var dialog: Dialog by remember { mutableStateOf(Dialog.None) }
    var gateTarget: GateTarget? by remember { mutableStateOf(null) }
    var accountMenuOpen by remember { mutableStateOf(false) }

    val accountEmail = userSettings?.googleAccountEmail.orEmpty()
    val frequency = userSettings?.autoBackupFrequency ?: AutoBackupFrequency.Off
    val lastBackupAt = userSettings?.lastBackupAtMs ?: 0L
    val lastError = userSettings?.lastBackupError.orEmpty()
    val lastErrorAt = userSettings?.lastBackupErrorAtMs ?: 0L
    val hasAccount = accountEmail.isNotBlank()
    val hasRecoveryCode = vm.storedRecoveryCode() != null

    // Launcher for Google consent IntentSender. ViewModel parks the sender in
    // pendingConsentIntent; the LaunchedEffect below kicks it off, and we
    // hand the resulting Intent back to the VM here.
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result -> vm.completeGoogleConsent(result.data) }
    LaunchedEffect(pendingConsent) {
        pendingConsent?.let { sender ->
            consentLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }
    }
    LaunchedEffect(Unit) {
        vm.autoBackupErrors.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun runWithRecoveryGate(target: GateTarget, action: () -> Unit) {
        if (hasRecoveryCode) {
            action()
        } else {
            gateTarget = target
            dialog = Dialog.RecoveryGate
        }
    }

    // Enabling a non-Off cadence persists + schedules it, then nudges the user
    // to exempt the app from battery optimization. Without the exemption, OEM
    // task-killers (common in TW: Xiaomi/OPPO/Samsung/Asus) silently cancel the
    // periodic WorkManager job in the background.
    fun enableFrequency(freq: AutoBackupFrequency) {
        vm.setFrequency(freq)
        val pm = context.getSystemService(PowerManager::class.java)
        val exempt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        if (!exempt) dialog = Dialog.BatteryOpt
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.backup_screen_title),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.backup_back))
                    }
                },
            )
        },
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            Text(
                stringResource(R.string.backup_intro_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // ============================================================
            // 自動備份 (Google Drive)
            // ============================================================

            StandardCard(title = stringResource(R.string.backup_auto_section_title)) {
                Text(
                    stringResource(R.string.backup_auto_section_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                HorizontalDivider()
                Text(stringResource(R.string.backup_auto_account_label), style = MaterialTheme.typography.titleSmall)
                Text(
                    if (hasAccount) accountEmail else stringResource(R.string.backup_auto_account_unlinked),
                    style = MaterialTheme.typography.bodyLarge,
                )
                // Status row
                val statusText = when {
                    autoBackupRunning -> stringResource(R.string.backup_auto_running)
                    lastError.isNotBlank() ->
                        stringResource(R.string.backup_auto_status_failure, lastError)
                    lastBackupAt > 0L ->
                        stringResource(R.string.backup_auto_status_success, formatTimestamp(lastBackupAt))
                    else -> stringResource(R.string.backup_auto_status_never)
                }
                ReadingStatusLabel(
                    text = statusText,
                    status = when {
                        autoBackupRunning -> null
                        lastError.isNotBlank() && lastErrorAt >= lastBackupAt -> ReadingStatus.High
                        lastError.isNotBlank() -> null
                        lastBackupAt > 0L -> ReadingStatus.Normal
                        else -> null
                    },
                    icon = if (autoBackupRunning) Icons.Filled.Schedule else null,
                    pill = true,
                )
                if (hasAccount) {
                    Box {
                        ExpressiveSecondaryButton(
                            text = stringResource(R.string.backup_auto_switch_account),
                            onClick = { accountMenuOpen = true },
                            fillWidth = true,
                        )
                        DropdownMenu(
                            expanded = accountMenuOpen,
                            onDismissRequest = { accountMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.backup_auto_switch_account)) },
                                onClick = {
                                    accountMenuOpen = false
                                    runWithRecoveryGate(GateTarget.ConnectGoogle) { vm.startGoogleConnect() }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.backup_auto_disconnect)) },
                                onClick = {
                                    accountMenuOpen = false
                                    dialog = Dialog.DisconnectConfirm
                                },
                            )
                        }
                    }
                } else {
                    ExpressivePrimaryButton(
                        text = stringResource(R.string.backup_auto_connect_button),
                        onClick = {
                            runWithRecoveryGate(GateTarget.ConnectGoogle) { vm.startGoogleConnect() }
                        },
                        fillWidth = true,
                    )
                }

                HorizontalDivider()
                Text(stringResource(R.string.backup_auto_frequency_label), style = MaterialTheme.typography.titleSmall)
                val freqOptions = listOf(
                    AutoBackupFrequency.Off,
                    AutoBackupFrequency.Daily,
                    AutoBackupFrequency.Weekly,
                    AutoBackupFrequency.Monthly,
                )
                val freqLabels = listOf(
                    stringResource(R.string.backup_auto_freq_off),
                    stringResource(R.string.backup_auto_freq_daily),
                    stringResource(R.string.backup_auto_freq_weekly),
                    stringResource(R.string.backup_auto_freq_monthly),
                )
                SegmentedControl(
                    options = freqLabels,
                    selectedIndex = freqOptions.indexOf(frequency).coerceAtLeast(0),
                    onSelect = { index ->
                        val freqOption = freqOptions[index]
                        if (freqOption == AutoBackupFrequency.Off) {
                            // 「關閉」永遠可選 — 即使沒帳號或沒恢復碼也應該能把已啟用的排程關掉.
                            vm.setFrequency(AutoBackupFrequency.Off)
                        } else if (hasAccount) {
                            runWithRecoveryGate(GateTarget.SetFrequency(freqOption)) {
                                enableFrequency(freqOption)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                ExpressivePrimaryButton(
                    text = if (autoBackupRunning) stringResource(R.string.backup_auto_running)
                    else stringResource(R.string.backup_auto_run_now),
                    onClick = {
                        runWithRecoveryGate(GateTarget.BackupNow) { vm.backupNow() }
                    },
                    icon = Icons.Filled.Backup,
                    enabled = hasAccount && !autoBackupRunning,
                    fillWidth = true,
                )

                if (!hasAccount || !hasRecoveryCode) {
                    val disabledHint = if (!hasAccount) {
                        R.string.backup_auto_disabled_no_account
                    } else {
                        R.string.backup_auto_disabled_needs_recovery
                    }
                    Text(
                        stringResource(disabledHint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(R.string.backup_auto_drive_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ============================================================
            // 匯出加密備份 (manual SAF flow — unchanged)
            // ============================================================

            StandardCard(title = stringResource(R.string.backup_export_encrypted_title)) {
                ExpressiveSecondaryButton(
                    text = stringResource(R.string.backup_export_button),
                    onClick = { dialog = Dialog.Export },
                    icon = Icons.Filled.FileUpload,
                    fillWidth = true,
                )
                Text(
                    stringResource(R.string.backup_export_first_time_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ============================================================
            // 從備份還原 (SAF + new Drive restore)
            // ============================================================

            StandardCard(title = stringResource(R.string.backup_restore_title)) {
                ExpressiveSecondaryButton(
                    text = stringResource(R.string.backup_import_button),
                    onClick = { dialog = Dialog.Import },
                    icon = Icons.Filled.FileDownload,
                    fillWidth = true,
                )
                if (hasAccount) {
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.backup_drive_restore_button),
                        onClick = {
                            vm.refreshDriveListings()
                            dialog = Dialog.DriveRestore
                        },
                        icon = Icons.Filled.CloudDownload,
                        fillWidth = true,
                    )
                }
                Text(
                    stringResource(R.string.backup_restore_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ============================================================
            // 恢復碼管理 (existing)
            // ============================================================

            SettingsGroup(title = stringResource(R.string.backup_recovery_management_title)) {
                // Mirrors the old `enabled = vm.storedRecoveryCode() != null` gate:
                // no row to tap until a recovery code actually exists.
                if (hasRecoveryCode) {
                    NavListRow(
                        icon = Icons.Filled.Key,
                        title = stringResource(R.string.backup_recovery_view_again),
                        onClick = { dialog = Dialog.ViewRecovery },
                    )
                    SettingsDivider()
                }
                NavListRow(
                    icon = Icons.Filled.Refresh,
                    iconTint = MaterialTheme.colorScheme.error,
                    title = stringResource(R.string.backup_recovery_regenerate),
                    subtitle = stringResource(R.string.backup_recovery_regenerate_warning),
                    onClick = { dialog = Dialog.RotateRecovery },
                )
            }

            // 進度狀態
            val activePhase: BackupManager.Phase? = when {
                exportPhase !is BackupManager.Phase.Idle -> exportPhase
                importPhase !is BackupManager.Phase.Idle -> importPhase
                else -> null
            }
            activePhase?.let { PhaseRow(it) }
        }

        when (dialog) {
            Dialog.None -> Unit
            Dialog.Export -> ExportDialog(
                pendingCode = pending,
                vm = vm,
                onDismiss = { dialog = Dialog.None },
            )
            Dialog.Import -> ImportDialog(
                vm = vm,
                onDismiss = { dialog = Dialog.None },
            )
            Dialog.ViewRecovery -> ViewRecoveryDialog(
                code = vm.storedRecoveryCode().orEmpty(),
                grouped = vm.storedRecoveryCode()?.let(vm::grouped).orEmpty(),
                onCopy = {
                    vm.storedRecoveryCode()?.let {
                        vm.copyRecoveryCodeToClipboard(it)
                        Toast.makeText(context, R.string.backup_recovery_copied, Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { dialog = Dialog.None },
            )
            Dialog.RotateRecovery -> AlertDialog(
                onDismissRequest = { dialog = Dialog.None },
                title = { Text(stringResource(R.string.backup_rotate_dialog_title)) },
                text = { Text(stringResource(R.string.backup_rotate_warning)) },
                confirmButton = {
                    TextButton(onClick = {
                        vm.rotateRecoveryCode()
                        dialog = Dialog.Export
                    }) { Text(stringResource(R.string.backup_rotate_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { dialog = Dialog.None }) { Text(stringResource(R.string.cancel)) }
                },
            )
            Dialog.RecoveryGate -> RecoveryGateDialog(
                pendingCode = pending,
                vm = vm,
                onDismiss = {
                    dialog = Dialog.None
                    gateTarget = null
                },
                onCommitted = {
                    val target = gateTarget
                    gateTarget = null
                    dialog = Dialog.None
                    when (target) {
                        GateTarget.ConnectGoogle -> vm.startGoogleConnect()
                        is GateTarget.SetFrequency -> enableFrequency(target.freq)
                        GateTarget.BackupNow -> vm.backupNow()
                        null -> Unit
                    }
                },
                onCopy = {
                    pending?.let {
                        vm.copyRecoveryCodeToClipboard(it)
                        Toast.makeText(context, R.string.backup_recovery_copied, Toast.LENGTH_SHORT).show()
                    }
                },
            )
            Dialog.DisconnectConfirm -> {
                // 預設勾選 — 使用者直覺上「解除連結 = 把我的資料拿掉」.
                var deleteCloud by remember { mutableStateOf(true) }
                AlertDialog(
                    onDismissRequest = { dialog = Dialog.None },
                    title = { Text(stringResource(R.string.backup_auto_disconnect_title)) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(stringResource(R.string.backup_auto_disconnect_msg))
                            ToggleLine(
                                label = stringResource(R.string.backup_auto_disconnect_delete_cloud),
                                checked = deleteCloud,
                                onChange = { deleteCloud = it },
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            vm.disconnectGoogle(deleteCloudBackups = deleteCloud)
                            dialog = Dialog.None
                        }) { Text(stringResource(R.string.backup_auto_disconnect)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { dialog = Dialog.None }) { Text(stringResource(R.string.cancel)) }
                    },
                )
            }
            Dialog.DriveRestore -> DriveRestoreDialog(
                vm = vm,
                onDismiss = {
                    vm.resetDriveListings()
                    dialog = Dialog.None
                },
            )
            Dialog.BatteryOpt -> AlertDialog(
                onDismissRequest = { dialog = Dialog.None },
                title = { Text(stringResource(R.string.backup_battery_opt_title)) },
                text = { Text(stringResource(R.string.backup_battery_opt_msg)) },
                confirmButton = {
                    TextButton(onClick = {
                        dialog = Dialog.None
                        // Prefer the battery-optimization whitelist screen (no
                        // permission, Play-policy-safe); fall back to this app's
                        // details page if the OEM doesn't expose it.
                        val opened = runCatching {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }.isSuccess
                        if (!opened) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null),
                                    )
                                )
                            }
                        }
                    }) { Text(stringResource(R.string.backup_battery_opt_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { dialog = Dialog.None }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

private enum class Dialog {
    None,
    Export,
    Import,
    ViewRecovery,
    RotateRecovery,
    RecoveryGate,
    DisconnectConfirm,
    DriveRestore,
    BatteryOpt,
}

private sealed class GateTarget {
    object ConnectGoogle : GateTarget()
    data class SetFrequency(val freq: AutoBackupFrequency) : GateTarget()
    object BackupNow : GateTarget()
}

@Composable
private fun PhaseRow(phase: BackupManager.Phase) {
    StandardCard {
        when (phase) {
            is BackupManager.Phase.Collecting -> {
                Text(stringResource(R.string.backup_phase_collecting, phase.recordCount))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            is BackupManager.Phase.Encoding -> {
                Text(stringResource(R.string.backup_phase_encoding))
                LinearProgressIndicator(progress = { phase.progress }, modifier = Modifier.fillMaxWidth())
            }
            BackupManager.Phase.Encrypting -> {
                Text(stringResource(R.string.backup_phase_encrypting))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            BackupManager.Phase.Writing -> {
                Text(stringResource(R.string.backup_phase_writing))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            is BackupManager.Phase.Success -> {
                ReadingStatusLabel(
                    text = stringResource(R.string.backup_phase_success, phase.recordCount, formatSize(phase.byteCount)),
                    status = ReadingStatus.Normal,
                    pill = true,
                )
                if (phase.skippedCount > 0) {
                    Text(
                        stringResource(R.string.backup_phase_skipped, phase.skippedCount),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            is BackupManager.Phase.Failure -> {
                ReadingStatusLabel(
                    text = stringResource(R.string.backup_phase_failure, phase.error.localizedMessage ?: (phase.error::class.simpleName ?: "")),
                    status = ReadingStatus.High,
                )
            }
            BackupManager.Phase.Idle -> Unit
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "%.2f MB".format(bytes / 1024.0 / 1024.0)
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0L) return ""
    val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    return "%04d/%02d/%02d %02d:%02d".format(
        cal.get(java.util.Calendar.YEAR),
        cal.get(java.util.Calendar.MONTH) + 1,
        cal.get(java.util.Calendar.DAY_OF_MONTH),
        cal.get(java.util.Calendar.HOUR_OF_DAY),
        cal.get(java.util.Calendar.MINUTE),
    )
}

// ============================================================
// Export dialog (含首次設定恢復碼流程)
// ============================================================

@Composable
private fun ExportDialog(
    pendingCode: String?,
    vm: BackupViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var step: ExportStep by remember {
        mutableStateOf(
            if (vm.storedRecoveryCode() != null) ExportStep.Options
            else ExportStep.ShowCode
        )
    }
    var includeChat by remember { mutableStateOf(true) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            val passphrase = vm.storedRecoveryCode() ?: return@rememberLauncherForActivityResult
            vm.export(
                uri = uri,
                passphrase = passphrase,
                options = BackupManager.ExportOptions(includeChat = includeChat),
            )
            onDismiss()
        }
    }

    when (step) {
        ExportStep.ShowCode -> {
            if (pendingCode == null) {
                LaunchedEffectOnce { vm.generateRecoveryCode() }
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.backup_recovery_code_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                        Text(stringResource(R.string.backup_code_write_down))
                        RecoveryCodeBlock(
                            grouped = pendingCode?.let(vm::grouped) ?: "…",
                            enabled = pendingCode != null,
                            onCopy = {
                                pendingCode?.let {
                                    vm.copyRecoveryCodeToClipboard(it)
                                    Toast.makeText(context, R.string.backup_recovery_copied, Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                        Text(
                            stringResource(R.string.backup_code_charset_note),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { step = ExportStep.VerifyCode },
                        enabled = pendingCode != null,
                    ) { Text(stringResource(R.string.backup_code_copied_next)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        ExportStep.VerifyCode -> {
            val verifyGroupIndex = remember { listOf(2, 6, 11).random() }
            var input by remember { mutableStateOf("") }
            var error by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.backup_verify_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                        Text(stringResource(R.string.backup_verify_group_prompt, verifyGroupIndex + 1))
                        OutlinedTextField(
                            value = input,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                            onValueChange = { input = it.uppercase(); error = false },
                            singleLine = true,
                            isError = error,
                        )
                        if (error) {
                            Text(stringResource(R.string.backup_code_incorrect), color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (vm.verifyGroupMatches(verifyGroupIndex, input)) {
                            vm.commitRecoveryCode()
                            step = ExportStep.Options
                        } else {
                            error = true
                        }
                    }) { Text(stringResource(R.string.confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        ExportStep.Options -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.backup_export_options_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                        Text(stringResource(R.string.backup_export_options_instruction))
                        ToggleLine(
                            label = stringResource(R.string.backup_export_include_chat),
                            checked = includeChat,
                            onChange = { includeChat = it },
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val fileName = "SilverBP-Backup-${nowFileTimestamp()}.sbpbk"
                        launcher.launch(fileName)
                    }) { Text(stringResource(R.string.backup_choose_location)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

private enum class ExportStep { ShowCode, VerifyCode, Options }

// ============================================================
// Recovery code gate (for auto-backup actions)
// ============================================================

@Composable
private fun RecoveryGateDialog(
    pendingCode: String?,
    vm: BackupViewModel,
    onDismiss: () -> Unit,
    onCommitted: () -> Unit,
    onCopy: () -> Unit,
) {
    var step: GateStep by remember { mutableStateOf(GateStep.ShowCode) }

    when (step) {
        GateStep.ShowCode -> {
            if (pendingCode == null) {
                LaunchedEffectOnce { vm.generateRecoveryCode() }
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.backup_auto_recovery_required_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                        Text(stringResource(R.string.backup_auto_recovery_required_msg))
                        RecoveryCodeBlock(
                            grouped = pendingCode?.let(vm::grouped) ?: "…",
                            enabled = pendingCode != null,
                            onCopy = onCopy,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { step = GateStep.VerifyCode },
                        enabled = pendingCode != null,
                    ) { Text(stringResource(R.string.backup_code_copied_next)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
        GateStep.VerifyCode -> {
            val verifyGroupIndex = remember { listOf(2, 6, 11).random() }
            var input by remember { mutableStateOf("") }
            var error by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.backup_verify_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                        Text(stringResource(R.string.backup_verify_group_prompt, verifyGroupIndex + 1))
                        OutlinedTextField(
                            value = input,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                            onValueChange = { input = it.uppercase(); error = false },
                            singleLine = true,
                            isError = error,
                        )
                        if (error) {
                            Text(stringResource(R.string.backup_code_incorrect), color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (vm.verifyGroupMatches(verifyGroupIndex, input)) {
                            vm.commitRecoveryCode()
                            onCommitted()
                        } else {
                            error = true
                        }
                    }) { Text(stringResource(R.string.confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

private enum class GateStep { ShowCode, VerifyCode }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecoveryCodeBlock(
    grouped: String,
    enabled: Boolean,
    onCopy: () -> Unit,
) {
    // Wrap only between complete groups so the verification step is easy to follow.
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
            .padding(AppSpacing.sectionGap),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        grouped.split('-').forEach { group ->
            Text(
                group,
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    TextButton(
        onClick = onCopy,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.ContentCopy, contentDescription = null)
        Text(stringResource(R.string.backup_recovery_copy), modifier = Modifier.padding(start = AppSpacing.itemGap))
    }
}

@Composable
private fun ToggleLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = AppSpacing.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label)
    }
}

@Composable
private fun LaunchedEffectOnce(block: () -> Unit) {
    LaunchedEffect(Unit) { block() }
}

private fun nowFileTimestamp(): String {
    val cal = java.util.Calendar.getInstance()
    return "%04d-%02d-%02d-%02d%02d".format(
        cal.get(java.util.Calendar.YEAR),
        cal.get(java.util.Calendar.MONTH) + 1,
        cal.get(java.util.Calendar.DAY_OF_MONTH),
        cal.get(java.util.Calendar.HOUR_OF_DAY),
        cal.get(java.util.Calendar.MINUTE),
    )
}

// ============================================================
// Import dialog (SAF) — unchanged behaviour
// ============================================================

@Composable
private fun ImportDialog(
    vm: BackupViewModel,
    onDismiss: () -> Unit,
) {
    var step: ImportStep by remember { mutableStateOf(ImportStep.PickFile) }
    var pickedUri: android.net.Uri? by remember { mutableStateOf(null) }
    var passphrase by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(BackupManager.ImportMode.Merge) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pickedUri = uri
            step = ImportStep.Confirm
        } else {
            onDismiss()
        }
    }

    LaunchedEffect(step) {
        if (step == ImportStep.PickFile) launcher.launch(arrayOf("*/*"))
    }

    if (step == ImportStep.Confirm) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.backup_import_dialog_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                    ImportOptions(
                        passphrase = passphrase,
                        onPassphraseChange = { passphrase = it.uppercase() },
                        mode = mode,
                        onModeChange = { mode = it },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val uri = pickedUri ?: return@TextButton
                    vm.import(
                        uri = uri,
                        passphrase = passphrase.trim().ifBlank { null },
                        mode = mode,
                    )
                    onDismiss()
                }) { Text(stringResource(R.string.backup_start_import)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

private enum class ImportStep { PickFile, Confirm }

@Composable
private fun ImportOptions(
    passphrase: String,
    onPassphraseChange: (String) -> Unit,
    mode: BackupManager.ImportMode,
    onModeChange: (BackupManager.ImportMode) -> Unit,
) {
    Text(stringResource(R.string.backup_recovery_instruction))
    OutlinedTextField(
        value = passphrase,
        onValueChange = onPassphraseChange,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        singleLine = true,
        label = { Text(stringResource(R.string.backup_recovery_placeholder)) },
    )
    HorizontalDivider()
    Text(stringResource(R.string.backup_import_mode_title), style = MaterialTheme.typography.titleSmall)
    Column(Modifier.selectableGroup()) {
        listOf(BackupManager.ImportMode.Merge, BackupManager.ImportMode.Replace).forEach { option ->
            val destructive = option == BackupManager.ImportMode.Replace
            val selected = mode == option
            val colors = MaterialTheme.colorScheme
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (destructive) colors.errorContainer else colors.surface, MaterialTheme.shapes.small)
                    .selectable(selected = selected, role = Role.RadioButton) { onModeChange(option) }
                    .heightIn(min = AppSpacing.touchTarget)
                    .padding(AppSpacing.itemGap),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                RadioButton(selected = selected, onClick = null)
                if (destructive) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = colors.onErrorContainer)
                }
                Text(
                    stringResource(if (destructive) R.string.backup_import_mode_replace else R.string.backup_import_mode_merge),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (destructive) colors.onErrorContainer else colors.onSurface,
                )
            }
        }
    }
}

// ============================================================
// Drive restore dialog (new)
// ============================================================

@Composable
private fun DriveRestoreDialog(
    vm: BackupViewModel,
    onDismiss: () -> Unit,
) {
    val state by vm.driveListings.collectAsStateWithLifecycle()
    var selected: GoogleDriveBackupClient.DriveBackupFile? by remember { mutableStateOf(null) }
    var passphrase by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(BackupManager.ImportMode.Merge) }

    val sel = selected
    if (sel == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.backup_drive_restore_title)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (val s = state) {
                        BackupViewModel.DriveListingState.Idle,
                        BackupViewModel.DriveListingState.Loading ->
                            Text(stringResource(R.string.backup_drive_restore_loading))
                        is BackupViewModel.DriveListingState.Failed ->
                            Text(s.message, color = MaterialTheme.colorScheme.error)
                        is BackupViewModel.DriveListingState.Loaded -> {
                            if (s.files.isEmpty()) {
                                Text(stringResource(R.string.backup_drive_restore_empty))
                            } else {
                                Text(stringResource(R.string.backup_drive_restore_select))
                                s.files.forEach { f ->
                                    StandardCard(
                                        onClick = { selected = f },
                                        contentPadding = AppSpacing.compactCardPadding,
                                    ) {
                                        Text(f.name, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            stringResource(
                                                R.string.backup_drive_restore_size,
                                                formatRfc3339(f.createdTime),
                                                formatSize(f.sizeBytes),
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.backup_close)) }
            },
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.backup_drive_restore_file_title, sel.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                    Text(
                        stringResource(R.string.backup_drive_restore_size, formatRfc3339(sel.createdTime), formatSize(sel.sizeBytes)),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    ImportOptions(
                        passphrase = passphrase,
                        onPassphraseChange = { passphrase = it.uppercase() },
                        mode = mode,
                        onModeChange = { mode = it },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.importFromDrive(
                        fileId = sel.id,
                        passphrase = passphrase.trim().ifBlank { null },
                        mode = mode,
                    )
                    onDismiss()
                }) { Text(stringResource(R.string.backup_start_import)) }
            },
            dismissButton = {
                TextButton(onClick = { selected = null }) { Text(stringResource(R.string.backup_back_to_list)) }
            },
        )
    }
}

private fun formatRfc3339(iso: String): String {
    if (iso.isBlank()) return ""
    // Drive returns e.g. "2026-05-27T08:00:00.000Z" — show as YYYY/MM/DD HH:mm in local time.
    return runCatching {
        val instant = java.time.Instant.parse(iso)
        val local = instant.atZone(java.time.ZoneId.systemDefault())
        "%04d/%02d/%02d %02d:%02d".format(
            local.year, local.monthValue, local.dayOfMonth, local.hour, local.minute,
        )
    }.getOrDefault(iso)
}

// ============================================================
// View recovery dialog (existing, plus copy button)
// ============================================================

@Composable
private fun ViewRecoveryDialog(
    code: String,
    grouped: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_recovery_code_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                if (code.isBlank()) {
                    Text(stringResource(R.string.backup_recovery_none_yet))
                } else {
                    RecoveryCodeBlock(grouped = grouped, enabled = true, onCopy = onCopy)
                    Text(
                        stringResource(R.string.backup_recovery_save_warning),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.backup_close)) }
        },
    )
}
