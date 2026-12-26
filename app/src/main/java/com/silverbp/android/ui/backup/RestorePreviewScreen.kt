package com.silverbp.android.ui.backup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.backup.RestorePreview
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard

@Composable
internal fun RestorePreviewScreen(vm: BackupViewModel, onBack: () -> Unit, onResult: () -> Unit) {
    val operation by vm.operation.collectAsStateWithLifecycle()
    val close = { if (vm.closeRestore()) onBack() }
    BackHandler(onBack = close)
    when (val state = operation) {
        is BackupOperation.Complete -> LaunchedEffect(Unit) { onResult() }
        is BackupOperation.Review -> {
            var export by remember { mutableStateOf(false) }
            RestorePreviewContent(
                preview = state.previews.forMode(state.mode),
                backupSucceeded = state.backupSucceeded,
                onModeChange = vm::chooseMode,
                onConfirm = vm::confirmRestore,
                onBack = close,
                onBackup = { export = true },
            )
            if (export) {
                val pending by vm.pendingRecoveryCode.collectAsStateWithLifecycle()
                ExportDialog(pending, vm, onDismiss = { export = false })
            }
        }
        else -> RestoreLayout(
            title = R.string.restore_preview_title,
            onBack = close,
            backEnabled = !state.busy || state == BackupOperation.Checking,
        ) {
            item {
                when (state) {
                    BackupOperation.Checking, BackupOperation.Restoring -> StandardCard {
                        val checking = state == BackupOperation.Checking
                        Text(stringResource(if (checking) R.string.restore_checking else R.string.restore_applying))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        if (checking) {
                            ExpressiveSecondaryButton(stringResource(R.string.cancel), close, fillWidth = true)
                        }
                    }
                    BackupOperation.Exporting -> {
                        val phase by vm.exportPhase.collectAsStateWithLifecycle()
                        state.exportProgress(phase)?.let { PhaseRow(it) }
                    }
                    is BackupOperation.Error -> StandardCard {
                        var code by remember { mutableStateOf("") }
                        RestoreStatus(stringResource(state.message), caution = true)
                        RecoveryCodeField(code) { code = it.uppercase() }
                        ExpressivePrimaryButton(
                            text = stringResource(R.string.restore_check_again),
                            onClick = { vm.recheckBackup(code.trim().ifBlank { null }) },
                            fillWidth = true,
                        )
                    }
                    else -> RestoreStatus(stringResource(R.string.restore_expired), caution = true)
                }
            }
        }
    }
}

@Composable
internal fun RestorePreviewContent(
    preview: RestorePreview,
    backupSucceeded: Boolean?,
    onModeChange: (ImportMode) -> Unit,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
    onBackup: () -> Unit,
) {
    var confirming by remember(preview.mode) { mutableStateOf(false) }
    val replace = preview.mode == ImportMode.Replace
    RestoreLayout(R.string.restore_preview_title, onBack) {
        item {
            StandardCard(title = stringResource(R.string.restore_date, formatTimestamp(preview.createdAt))) {
                RestoreStatus(stringResource(R.string.restore_version, preview.backupVersion, preview.schemaVersion))
                CountLine(R.string.restore_member_count, preview.memberMappings.size)
                CountLine(R.string.restore_record_count, preview.recordCounts.values.sum() + preview.unknownRecords.values.sum())
                Text(stringResource(if (preview.includesChat) R.string.restore_chat_included else R.string.restore_no_chat))
                Text(stringResource(R.string.restore_photos, preview.photoReferences), style = MaterialTheme.typography.bodyMedium)
            }
        }
        item {
            SegmentedControl(
                options = listOf(stringResource(R.string.restore_merge), stringResource(R.string.restore_replace)),
                selectedIndex = if (replace) 1 else 0,
                onSelect = { onModeChange(if (it == 0) ImportMode.Merge else ImportMode.Replace) },
                leadingIcons = listOf(Icons.AutoMirrored.Filled.CallMerge, Icons.Filled.Warning),
            )
        }
        item {
            StandardCard(title = stringResource(R.string.restore_impact)) {
                backupSucceeded?.let {
                    RestoreStatus(
                        stringResource(if (it) R.string.restore_backup_saved else R.string.restore_export_failed),
                        caution = !it,
                    )
                }
                if (replace) {
                    RestoreStatus(stringResource(R.string.restore_replace_warning, preview.localCounts.values.sum()), true)
                    CountLine(R.string.restore_removed, preview.removedByReplace.values.sum())
                    if (preview.chatLossWarning) RestoreStatus(stringResource(R.string.restore_chat_loss), true)
                } else {
                    Text(stringResource(R.string.restore_merge_help), style = MaterialTheme.typography.bodyMedium)
                    if (preview.includesChat || preview.settingsChanges > 0) {
                        Text(stringResource(R.string.restore_unversioned), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (!preview.canRestore) RestoreStatus(stringResource(R.string.restore_blocked), true)
                RestoreDecision.entries.forEach { decision ->
                    val total = preview.total(decision)
                    if (total > 0 || decision == RestoreDecision.Insert || decision == RestoreDecision.Update) {
                        CountLine(decisionLabel(decision), total)
                    }
                }
                if (preview.cascadeDeletes.isNotEmpty()) {
                    CountLine(R.string.restore_cascade, preview.cascadeDeletes.values.sum())
                }
                HorizontalDivider()
                GrantImpact(preview.careGrantCount)
                TrainingImpact(preview)
                CountLine(R.string.restore_settings_impact, preview.settingsChanges)
                SettingGroups(preview.changedSettingKeys)
            }
        }
        memberMappings(preview.memberMappings)
        recordDetails(preview, preview.recordCounts)
        item {
            ExpressivePrimaryButton(
                text = stringResource(if (replace) R.string.restore_review_replace else R.string.restore_review_merge),
                onClick = { confirming = true },
                enabled = preview.canRestore,
                fillWidth = true,
            )
        }
        item { ExpressiveSecondaryButton(stringResource(R.string.cancel), onBack, fillWidth = true) }
    }
    if (confirming) {
        RestoreImpactDialog(
            preview = preview,
            onDismiss = { confirming = false },
            onConfirm = {
                confirming = false
                onConfirm()
            },
            onBackup = {
                confirming = false
                onBackup()
            },
        )
    }
}
