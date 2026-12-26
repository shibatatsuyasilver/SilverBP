package com.silverbp.android.ui.exchange

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.exchange.CsvOptionalColumn
import com.silverbp.android.exchange.CsvType
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.history.CustomDateRangeDialog
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.theme.AppSpacing
import java.time.LocalDate

@Composable
fun CsvExportScreen(onBack: () -> Unit, vm: CsvExportViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.contentResolver
    val destination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) vm.cancelPicker() else vm.save {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            resolver.openOutputStream(uri, "wt")
        }
    }
    BackHandler(enabled = state.status == ExportStatus.Writing) {}
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.csv_export_title),
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !state.busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            HeroCard {
                HeroLabel(stringResource(R.string.csv_export_heading), icon = Icons.Filled.TableChart)
                Text(stringResource(R.string.csv_export_layout), style = MaterialTheme.typography.bodyLarge)
            }
            StandardCard(title = stringResource(R.string.csv_export_scope)) {
                CsvMemberPicker(state.members, state.memberId, !state.busy, vm::selectMember)
                ExportDates(state.range, state.busy, vm::selectRange)
            }
            StandardCard(title = stringResource(R.string.csv_export_measurements)) {
                CsvType.entries.forEach { type ->
                    ExportCheckbox(
                        label = type.label(),
                        checked = type in state.types,
                        enabled = !state.busy,
                        details = stringResource(
                            when (type) {
                                CsvType.Bp -> R.string.csv_export_bp
                                CsvType.Glucose -> R.string.csv_export_glucose
                                CsvType.Weight -> R.string.csv_export_weight
                            },
                        ),
                    ) { vm.toggleType(type) }
                }
                if (state.types.isEmpty()) {
                    ReadingStatusLabel(stringResource(R.string.csv_export_select_type), ReadingStatus.High)
                }
            }
            StandardCard(title = stringResource(R.string.csv_export_columns)) {
                CsvOptionalColumn.entries.forEach { column ->
                    if (column.type != null && column.type !in state.types) return@forEach
                    val label = when (column) {
                        CsvOptionalColumn.Pulse -> R.string.pulse
                        CsvOptionalColumn.Arm -> R.string.confirm_reading_tag_arm
                        CsvOptionalColumn.Posture -> R.string.confirm_reading_tag_posture
                        CsvOptionalColumn.Context -> R.string.csv_export_context
                        CsvOptionalColumn.Note -> R.string.note
                        CsvOptionalColumn.MemberName -> R.string.csv_export_member_name
                    }
                    ExportCheckbox(stringResource(label), column in state.columns, !state.busy) {
                        vm.toggleColumn(column)
                    }
                }
                HorizontalDivider()
                ReadingStatusLabel(
                    text = stringResource(R.string.csv_export_notice),
                    status = ReadingStatus.Caution,
                    icon = Icons.Filled.Warning,
                )
            }
            when (val status = state.status) {
                ExportStatus.Writing -> LinearProgressIndicator(Modifier.fillMaxWidth())
                ExportStatus.Failed -> ReadingStatusLabel(
                    stringResource(R.string.csv_export_error), ReadingStatus.High,
                )
                is ExportStatus.Saved -> if (status.count == 0) {
                    ReadingStatusLabel(
                        stringResource(R.string.csv_export_empty), ReadingStatus.Caution, icon = Icons.Filled.Warning,
                    )
                } else {
                    ReadingStatusLabel(stringResource(R.string.csv_export_saved, status.count), ReadingStatus.Normal)
                }
                else -> Unit
            }
            ExpressivePrimaryButton(
                text = stringResource(R.string.csv_export_save),
                icon = Icons.Filled.FileDownload,
                enabled = state.canSave,
                fillWidth = true,
                onClick = {
                    if (vm.chooseDestination()) {
                        try {
                            destination.launch("SilverBP.csv")
                        } catch (_: ActivityNotFoundException) {
                            vm.cancelPicker(failed = true)
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportDates(current: HealthDateRange, busy: Boolean, select: (HealthDateRange) -> Unit) {
    var showDates by rememberSaveable { mutableStateOf(false) }
    val ranges = listOf(
        HealthDateRange.lastDays(LocalDate.now(), 7) to R.string.range_7d,
        HealthDateRange.Last30 to R.string.range_30d,
        HealthDateRange.Last90 to R.string.range_90d,
        HealthDateRange.All to R.string.range_all,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        ranges.forEach { (range, label) ->
            ExpressiveFilterChip(stringResource(label), range == current, { if (!busy) select(range) })
        }
        val custom = ranges.none { it.first == current }
        ExpressiveFilterChip(
            label = if (custom) current.label() else stringResource(R.string.range_custom),
            selected = custom,
            onClick = { if (!busy) showDates = true },
        )
    }
    if (showDates) {
        CustomDateRangeDialog(
            current = current as? HealthDateRange.Custom,
            onDismiss = { showDates = false },
            onApply = {
                select(it)
                showDates = false
            },
        )
    }
}

@Composable
private fun ExportCheckbox(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    details: String? = null,
    toggle: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = { toggle() }),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        Checkbox(checked = checked, enabled = enabled, onCheckedChange = null)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (details != null) {
                Text(details, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
