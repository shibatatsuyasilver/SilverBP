package com.silverbp.android.ui.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.backup.RestorePreview
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.theme.AppSpacing

/** Consent is per restore, including Merge when it revokes family care access. */
@Composable
internal fun RestoreImpactDialog(
    preview: RestorePreview,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onBackup: () -> Unit,
) {
    val replace = preview.mode == ImportMode.Replace
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (replace) R.string.restore_confirm_replace else R.string.restore_confirm_merge)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                if (replace) {
                    RestoreStatus(
                        stringResource(R.string.restore_replace_warning, preview.localCounts.values.sum()),
                        caution = true,
                    )
                    CountLine(R.string.restore_removed, preview.removedByReplace.values.sum())
                    if (preview.chatLossWarning) Text(stringResource(R.string.restore_chat_loss))
                    preview.memberMappings.firstOrNull { it.replacesOwner }?.let {
                        Text(stringResource(if (it.legacy) R.string.restore_legacy_replace else R.string.restore_owner_loss))
                    }
                }
                val unsupported = preview.total(RestoreDecision.SkipUnsupported)
                if (unsupported > 0) Text(stringResource(R.string.restore_unsupported_warning, unsupported))
                GrantImpact(preview.careGrantCount)
                TrainingImpact(preview)
                if (replace) {
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.restore_backup_first),
                        onClick = onBackup,
                        icon = Icons.Filled.Backup,
                        fillWidth = true,
                    )
                }
                CountLine(R.string.restore_insert, preview.total(RestoreDecision.Insert))
                CountLine(R.string.restore_update, preview.total(RestoreDecision.Update))
                CountLine(R.string.restore_delete, preview.total(RestoreDecision.Delete))
                if (preview.cascadeDeletes.isNotEmpty()) {
                    CountLine(R.string.restore_cascade, preview.cascadeDeletes.values.sum())
                }
                CountLine(R.string.restore_settings_impact, preview.settingsChanges)
            }
        },
        confirmButton = {
            ExpressivePrimaryButton(
                text = stringResource(if (replace) R.string.restore_replace_now else R.string.restore_merge_now),
                onClick = onConfirm,
                enabled = preview.canRestore,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
