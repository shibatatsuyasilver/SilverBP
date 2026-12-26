package com.silverbp.android.ui.exchange

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.exchange.CsvError
import com.silverbp.android.exchange.CsvField
import com.silverbp.android.exchange.CsvType
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.member.displayNameOrFallback
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun CsvImportScreen(onBack: () -> Unit, vm: CsvImportViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.contentResolver
    val source = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.load {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            checkNotNull(resolver.openInputStream(uri))
        }
    }
    val messages = CsvError.entries.associateWith { stringResource(it.labelId()) }
    val rowLabel = stringResource(R.string.csv_row)
    val reasonLabel = stringResource(R.string.csv_reason)
    val destination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.saveErrors(rowLabel, reasonLabel, messages) {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            checkNotNull(resolver.openOutputStream(uri, "wt"))
        }
    }
    val saveErrors = {
        try {
            destination.launch("SilverBP-errors.csv")
        } catch (_: ActivityNotFoundException) {
            vm.pickerUnavailable()
        }
    }
    val review = state.review
    val result = state.result
    val member = state.member?.let { displayNameOrFallback(it) }.orEmpty()
    val target = stringResource(R.string.csv_target, member, state.mapping.type.label())
    var confirming by remember(review) { mutableStateOf(false) }
    val canLeave = state.task != CsvTask.Import && state.task != CsvTask.Report
    val back = { if (review != null) vm.editMapping() else onBack() }
    BackHandler(enabled = !canLeave || review != null) { if (canLeave) back() }
    val title = when {
        result != null -> R.string.csv_result
        review != null -> R.string.csv_review
        else -> R.string.csv_import_title
    }
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(title),
                navigationIcon = {
                    IconButton(onClick = back, enabled = canLeave) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                    }
                },
            )
        },
        bottomBar = {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding()
                    .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.itemGap),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                state.message?.let {
                    ReadingStatusLabel(
                        stringResource(it),
                        if (it == R.string.csv_report_saved) ReadingStatus.Normal else ReadingStatus.High,
                    )
                }
                if (state.task != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (result != null) {
                    ExpressivePrimaryButton(stringResource(R.string.restore_done), onBack, fillWidth = true)
                } else if (review != null) {
                    ExpressivePrimaryButton(
                        stringResource(R.string.csv_import_count, review.selectedCount),
                        onClick = { confirming = true },
                        enabled = review.selectedCount > 0 && state.member != null,
                        fillWidth = true,
                    )
                } else if (state.headers.isNotEmpty()) {
                    ExpressivePrimaryButton(
                        stringResource(R.string.csv_preview_action), vm::preview,
                        enabled = state.canPreview, fillWidth = true,
                    )
                }
            }
        },
    ) { inner ->
        key(title, state.headers.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(inner),
                contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            ) {
                when {
                    result != null -> {
                        item {
                            HeroCard {
                                HeroLabel(stringResource(R.string.csv_result), icon = Icons.Filled.CheckCircle)
                                Text(target, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(
                                        R.string.csv_result_counts,
                                        result.imported, result.skipped, result.errors.size,
                                    ),
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            }
                        }
                        if (result.errors.isNotEmpty()) {
                            item { ErrorReport(state.task == null, saveErrors) }
                            items(result.errors, key = { it.number }) { ErrorRow(it) }
                        }
                    }
                    review != null -> {
                        item { PreviewSummary(review, target) }
                        if (state.errors.isNotEmpty()) {
                            item { ErrorReport(state.task == null, saveErrors) }
                        }
                        item { ReviewControls(review, state.mapping.type, state.task == null, vm) }
                        if (review.visible.isEmpty()) item {
                            Text(
                                stringResource(
                                    if (review.preview.rows.isEmpty()) R.string.csv_no_rows else R.string.csv_filter_empty,
                                ),
                            )
                        }
                        items(review.visible, key = { it.row.number }) { item ->
                            if (item.row.error != null) ErrorRow(item.row)
                            else MeasurementRow(item, review.includes(item), state.task == null, vm::toggle)
                        }
                    }
                    else -> {
                        item {
                            HeroCard {
                                HeroLabel(stringResource(R.string.csv_source), icon = Icons.Filled.TableChart)
                                Text(stringResource(R.string.csv_source_hint), style = MaterialTheme.typography.bodyLarge)
                                ExpressiveSecondaryButton(
                                    text = stringResource(
                                        if (state.headers.isEmpty()) R.string.csv_open else R.string.csv_replace,
                                    ),
                                    onClick = {
                                        try {
                                            source.launch(
                                                arrayOf(
                                                    "text/*", "application/csv", "application/vnd.ms-excel",
                                                    "application/octet-stream",
                                                ),
                                            )
                                        } catch (_: ActivityNotFoundException) {
                                            vm.pickerUnavailable()
                                        }
                                    },
                                    icon = Icons.Filled.FileOpen,
                                    enabled = state.editing,
                                    fillWidth = true,
                                )
                            }
                        }
                        item {
                            StandardCard(title = stringResource(R.string.csv_destination)) {
                                CsvMemberPicker(state.members, state.memberId, state.editing, vm::selectMember)
                                CsvChoice(
                                    stringResource(R.string.csv_type), CsvType.entries.map { it.label() },
                                    state.mapping.type.ordinal, state.editing,
                                ) { vm.selectType(CsvType.entries[it]) }
                                Text(stringResource(R.string.csv_target_hint), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (state.headers.isNotEmpty()) item { MappingCard(state, vm) }
                    }
                }
            }
        }
    }

    if (confirming && review != null) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.csv_confirm)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                    Text(target, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.csv_confirm_count, review.selectedCount))
                    if (review.selectedDuplicates.isNotEmpty()) ReadingStatusLabel(
                        stringResource(R.string.csv_confirm_duplicates, review.selectedDuplicates.size),
                        ReadingStatus.Caution,
                        icon = Icons.Filled.Warning,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    vm.confirmImport()
                }) { Text(stringResource(R.string.csv_confirm_action)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun MappingCard(state: CsvImportState, vm: CsvImportViewModel) {
    val mapping = state.mapping
    val options = listOf(stringResource(R.string.csv_unmapped)) + state.headers.mapIndexed { index, name ->
        stringResource(R.string.csv_column, index + 1, name)
    }
    StandardCard(title = stringResource(R.string.csv_mapping)) {
        Text(stringResource(R.string.csv_mapping_hint), style = MaterialTheme.typography.bodyMedium)
        val valueHint = when (mapping.type) {
            CsvType.Bp -> R.string.csv_map_bp
            CsvType.Glucose -> R.string.csv_map_glucose
            CsvType.Weight -> R.string.csv_map_weight
        }
        Text(stringResource(valueHint), style = MaterialTheme.typography.bodyMedium)
        CsvField.forType(mapping.type).forEach { field ->
            CsvChoice(
                label = stringResource(field.labelId()),
                options = options,
                selected = (mapping.columns[field] ?: -1) + 1,
                enabled = state.editing,
            ) { vm.assign(field, if (it == 0) null else it - 1) }
        }
        if (CsvField.Unit !in mapping.columns) {
            val label = stringResource(R.string.csv_default_unit)
            when (mapping.type) {
                CsvType.Glucose -> CsvChoice(
                    label, GlucoseUnit.entries.map { glucoseUnitLabel(it) },
                    mapping.glucoseUnit.ordinal, state.editing,
                ) { vm.setMapping(mapping.copy(glucoseUnit = GlucoseUnit.entries[it])) }
                CsvType.Weight -> CsvChoice(
                    label, WeightUnit.entries.map { it.label() },
                    mapping.weightUnit.ordinal, state.editing,
                ) { vm.setMapping(mapping.copy(weightUnit = WeightUnit.entries[it])) }
                CsvType.Bp -> Unit
            }
        }
        if (!mapping.complete) {
            ReadingStatusLabel(
                stringResource(if (mapping.reusesColumn) R.string.csv_reused else R.string.csv_incomplete),
                ReadingStatus.Caution,
                icon = Icons.Filled.Warning,
            )
        }
    }
}

private fun CsvField.labelId() = when (this) {
    CsvField.Type -> R.string.csv_type
    CsvField.DateTime -> R.string.quick_date_time
    CsvField.Date -> R.string.history_filter_date
    CsvField.Time -> R.string.confirm_reading_timestamp_label
    CsvField.Systolic -> R.string.systolic_full
    CsvField.Diastolic -> R.string.diastolic_full
    CsvField.Pulse -> R.string.pulse
    CsvField.Arm -> R.string.confirm_reading_tag_arm
    CsvField.Posture -> R.string.confirm_reading_tag_posture
    CsvField.Glucose -> R.string.measure_glucose
    CsvField.Context -> R.string.context_label
    CsvField.Weight -> R.string.measure_weight
    CsvField.Unit -> R.string.glucose_unit_label
    CsvField.Note -> R.string.note
}
