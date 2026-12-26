package com.silverbp.android.ui.backup

import androidx.activity.compose.BackHandler
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.backup.BackupManager.ImportMode
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard

@Composable
internal fun RestoreResultScreen(vm: BackupViewModel, onBack: () -> Unit) {
    val operation by vm.operation.collectAsStateWithLifecycle()
    val close = { if (vm.closeRestore()) onBack() }
    BackHandler(onBack = close)
    val complete = operation as? BackupOperation.Complete
    if (complete == null) {
        RestoreLayout(R.string.restore_result_title, close) {
            item { RestoreStatus(stringResource(R.string.restore_result_expired), caution = true) }
        }
    } else {
        RestoreResultContent(complete, vm::retrySettings, close)
    }
}

@Composable
internal fun RestoreResultContent(
    state: BackupOperation.Complete,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val result = state.result
    val partial = result.total(RestoreDecision.Failed) > 0 || result.settingsRetryable
    val skipped = result.total(RestoreDecision.SkipUnsupported) + result.total(RestoreDecision.SkipInvalid)
    RestoreLayout(R.string.restore_result_title, onBack, backEnabled = !state.retrying) {
        item {
            StandardCard {
                val status = when {
                    partial -> R.string.restore_partial
                    skipped > 0 -> R.string.restore_with_skips
                    else -> R.string.restore_complete
                }
                RestoreStatus(stringResource(status), caution = partial || skipped > 0)
                Text(stringResource(R.string.restore_revoked, result.careGrantCount))
                CountLine(R.string.restore_settings_applied, result.settingsChanges)
                SettingGroups(result.changedSettingKeys)
                if (result.settingsRetryable) {
                    Text(stringResource(if (state.retryFailed) R.string.restore_retry_failed else R.string.restore_retry_help))
                    ExpressiveSecondaryButton(
                        text = stringResource(if (state.retrying) R.string.restore_retrying else R.string.restore_retry),
                        onClick = onRetry,
                        enabled = !state.retrying,
                        fillWidth = true,
                    )
                }
            }
        }
        item {
            val title = if (result.mode == ImportMode.Merge) R.string.restore_merge_result else R.string.restore_replace_result
            StandardCard(title = stringResource(title)) {
                RestoreDecision.entries.forEach { decision ->
                    CountLine(decisionLabel(decision), result.total(decision))
                }
                if (result.cascadeDeletes.isNotEmpty()) {
                    CountLine(R.string.restore_cascade, result.cascadeDeletes.values.sum())
                }
                if (result.mode == ImportMode.Replace) {
                    HorizontalDivider()
                    CountLine(R.string.restore_removed, result.removedByReplace.values.sum())
                }
            }
        }
        memberMappings(result.memberMappings)
        recordDetails(result)
        item {
            ExpressivePrimaryButton(
                text = stringResource(R.string.restore_done),
                onClick = onBack,
                enabled = !state.retrying,
                fillWidth = true,
            )
        }
    }
}
