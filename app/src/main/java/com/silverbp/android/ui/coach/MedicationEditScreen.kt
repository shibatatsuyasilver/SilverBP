package com.silverbp.android.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import com.silverbp.android.R
import com.silverbp.android.coach.DayOfWeekMask
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationKind
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class EditableSchedule(
    val rowKey: String = UUID.randomUUID().toString(),
    val existingId: String?,
    val daysOfWeekMask: Int,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MedicationEditScreen(
    medicationId: String?,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
) {
    val medicationRepo = remember { ServiceLocator.medicationRepository }
    val scope = rememberCoroutineScope()

    var name by remember { mutableStateOf("") }
    var dose by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(MedicationKind.MEDICATION) }
    val schedules: SnapshotStateList<EditableSchedule> =
        remember { mutableStateListOf<EditableSchedule>() }
    var original by remember { mutableStateOf<MedicationEntity?>(null) }
    var startDay by remember { mutableStateOf(LocalDate.now()) }
    var reason by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val loaded = medicationId == null || original != null

    LaunchedEffect(medicationId) {
        if (medicationId != null) {
            val editData = medicationRepo.findForCurrentMember(medicationId)
                ?: return@LaunchedEffect onCancel()
            val med = editData.medication
            original = med
            name = med.name
            dose = med.dose
            kind = med.kind
            schedules.clear()
            schedules.addAll(
                editData.schedules.map {
                    EditableSchedule(
                        existingId = it.id,
                        daysOfWeekMask = it.daysOfWeekMask,
                        hour = it.hour,
                        minute = it.minute,
                        enabled = it.enabled,
                    )
                }
            )
        }
    }

    val startValid = medicationId != null || startDay <= LocalDate.now()
    val canSave = name.isNotBlank() && startValid && loaded && !saving

    // Keep the loaded revision ID. A stale editor must not reactivate a paused or removed prescription.
    val onSave: () -> Unit = {
        if (canSave && !saving) {
            saving = true
            failed = false
            val med = original ?: MedicationEntity(
                id = UUID.randomUUID().toString(),
                name = "",
                dose = "",
                startedAt = startDay.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            )
            val rows = schedules.map {
                MedicationScheduleEntity(
                    id = it.existingId ?: UUID.randomUUID().toString(),
                    medicationId = med.id,
                    daysOfWeekMask = it.daysOfWeekMask,
                    hour = it.hour,
                    minute = it.minute,
                    enabled = it.enabled,
                )
            }
            scope.launch {
                val saved = try {
                    medicationRepo.saveForCurrentMember(
                        med.copy(name = name.trim(), dose = dose.trim(), kind = kind),
                        rows,
                        reason = reason.trim().ifBlank { null },
                        editing = medicationId != null,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (saved) onSaved()
                else {
                    failed = true
                    saving = false
                }
            }
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(
                    if (medicationId == null) R.string.medication_edit_title_new
                    else R.string.medication_edit_title,
                ),
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cancel),
                        )
                    }
                },
                actions = {
                    TextButton(
                        modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                        enabled = canSave,
                        onClick = onSave,
                    ) {
                        Text(
                            stringResource(R.string.medication_save),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            if (failed) {
                Text(stringResource(R.string.medication_save_failed), color = MaterialTheme.colorScheme.error)
            }
            // Basic details — name, kind, dose grouped in one field section.
            StandardCard(verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.medication_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                Column {
                    Text(
                        stringResource(R.string.medication_kind),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(AppSpacing.itemGap))
                    val kinds = listOf(
                        MedicationKind.MEDICATION to R.string.medication_kind_medication,
                        MedicationKind.SUPPLEMENT to R.string.medication_kind_supplement,
                    )
                    val selectedKindIndex = kinds.indexOfFirst { it.first == kind }.coerceAtLeast(0)
                    SegmentedControl(
                        options = kinds.map { stringResource(it.second) },
                        selectedIndex = selectedKindIndex,
                        onSelect = { idx -> kind = kinds[idx].first },
                    )
                }

                OutlinedTextField(
                    value = dose,
                    onValueChange = { dose = it },
                    label = { Text(stringResource(R.string.medication_dose_optional)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                if (medicationId == null) {
                    MedicationDateField(stringResource(R.string.medication_start_date), startDay) { startDay = it }
                    if (!startValid) {
                        Text(stringResource(R.string.medication_start_date_invalid), color = MaterialTheme.colorScheme.error)
                    }
                } else if (loaded) {
                    Text(
                        original?.startedAt?.let {
                            stringResource(R.string.medication_started_on, it.medicationDate().medicationDateText())
                        } ?: stringResource(R.string.medication_start_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (original?.pausedAt != null) {
                        Text(
                            stringResource(R.string.medication_edit_paused),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                MedicationReasonField(reason) { reason = it }
            }

            Text(stringResource(R.string.medication_schedules), style = MaterialTheme.typography.titleLarge)
            if (schedules.isEmpty()) {
                StandardCard {
                    Text(
                        stringResource(R.string.medication_no_schedules),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            schedules.forEachIndexed { index, row ->
                key(row.rowKey) {
                    ScheduleEditCard(
                        row = row,
                        onChange = { updated -> schedules[index] = updated },
                        onRemove = { schedules.removeAt(index) },
                    )
                }
            }

            ExpressiveSecondaryButton(
                text = stringResource(R.string.medication_add_schedule),
                icon = Icons.Filled.Add,
                fillWidth = true,
                onClick = {
                    schedules.add(
                        EditableSchedule(
                            existingId = null,
                            daysOfWeekMask = DayOfWeekMask.ALL,
                            hour = 8,
                            minute = 0,
                            enabled = true,
                        )
                    )
                },
            )

            // Prominent primary save — the Expressive CTA mirrors the TopAppBar
            // save action (same onSave path), giving the senior user a big,
            // obvious confirmation target at the end of the form.
            ExpressivePrimaryButton(
                text = stringResource(R.string.medication_save),
                onClick = onSave,
                enabled = canSave,
                icon = Icons.Filled.Check,
                fillWidth = true,
            )

            Spacer(Modifier.size(AppSpacing.itemGap))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditCard(
    row: EditableSchedule,
    onChange: (EditableSchedule) -> Unit,
    onRemove: () -> Unit,
) {
    var showTimePicker by remember { mutableStateOf(false) }
    val time = formatTime(row.hour, row.minute)
    val locale = LocalConfiguration.current.locales[0]
    StandardCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            OutlinedButton(
                onClick = { showTimePicker = true },
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
            ) {
                Text(time, style = MaterialTheme.typography.titleLarge)
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(AppSpacing.touchTarget)) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "${stringResource(R.string.medication_remove_schedule)} · $time",
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            DayOfWeek.values().forEach { dow ->
                val selected = DayOfWeekMask.contains(row.daysOfWeekMask, dow)
                ExpressiveFilterChip(
                    label = dow.getDisplayName(TextStyle.SHORT, locale),
                    selected = selected,
                    onClick = {
                        onChange(
                            row.copy(daysOfWeekMask = DayOfWeekMask.toggle(row.daysOfWeekMask, dow))
                        )
                    },
                )
            }
        }
        if (DayOfWeekMask.isEmpty(row.daysOfWeekMask)) {
            ReadingStatusLabel(
                text = stringResource(R.string.medication_summary_no_days),
                status = ReadingStatus.High,
                pill = true,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .toggleable(
                    value = row.enabled,
                    role = Role.Switch,
                    onValueChange = { onChange(row.copy(enabled = it)) },
                )
                .heightIn(min = AppSpacing.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.medication_enabled),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = row.enabled, onCheckedChange = null)
        }
    }

    if (showTimePicker) {
        val state = rememberTimePickerState(
            initialHour = row.hour,
            initialMinute = row.minute,
            is24Hour = true,
        )
        Dialog(onDismissRequest = { showTimePicker = false }) {
            StandardCard(contentPadding = AppSpacing.itemGap) {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TimePicker(state = state)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = AppSpacing.itemGap),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(modifier = Modifier.heightIn(min = AppSpacing.touchTarget), onClick = { showTimePicker = false }) {
                            Text(stringResource(R.string.cancel))
                        }
                        TextButton(modifier = Modifier.heightIn(min = AppSpacing.touchTarget), onClick = {
                            onChange(row.copy(hour = state.hour, minute = state.minute))
                            showTimePicker = false
                        }) { Text(stringResource(R.string.save)) }
                    }
                }
            }
        }
    }
}
