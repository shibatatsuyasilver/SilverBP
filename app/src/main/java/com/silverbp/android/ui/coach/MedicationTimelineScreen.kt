package com.silverbp.android.ui.coach

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.coach.MedicationTimeline
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun MedicationTimelineScreen(onClose: () -> Unit, vm: MedicationTimelineViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.medication_history),
                navigationIcon = {
                    IconButton(onClick = onClose, modifier = Modifier.size(AppSpacing.touchTarget)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                    }
                },
            )
        },
    ) { padding ->
        val timeline = state.timeline
        if (timeline == null) {
            Box(Modifier.fillMaxSize().padding(padding).padding(AppSpacing.screenH), contentAlignment = Alignment.Center) {
                if (state.loading) CircularProgressIndicator()
                else Text(stringResource(R.string.medication_history_unavailable))
            }
        } else {
            MedicationHistory(timeline, Modifier.fillMaxSize().padding(padding))
        }
    }
}

@Composable
internal fun MedicationHistory(timeline: MedicationTimeline, modifier: Modifier = Modifier) {
    val medication = timeline.medication
    var tab by rememberSaveable(medication.id) { mutableIntStateOf(0) }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        item {
            StandardCard(title = medication.name) {
                MedicationStatusLabel(medication)
                Text(
                    medication.startedAt?.let {
                        stringResource(R.string.medication_started_on, it.medicationDate().medicationDateText())
                    } ?: stringResource(R.string.medication_start_unknown),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        item {
            SegmentedControl(
                options = listOf(
                    stringResource(R.string.medication_changes),
                    stringResource(R.string.medication_dose_history),
                ),
                selectedIndex = tab,
                onSelect = { tab = it },
            )
        }
        if (tab == 0) {
            if (timeline.revisions.isEmpty()) {
                item { Text(stringResource(R.string.medication_no_revisions)) }
            }
            items(timeline.revisions, key = { "revision-${it.id}" }) { RevisionCard(it) }
        } else {
            if (timeline.doses.isEmpty()) {
                item { Text(stringResource(R.string.medication_no_doses)) }
            }
            items(timeline.doses, key = { "dose-${it.id}" }) { dose ->
                DoseCard(dose, timeline.revisionFor(dose))
            }
        }
    }
}

@StringRes
internal fun medicationChangeLabel(type: String): Int = when (type) {
    MedicationChange.START -> R.string.medication_changed_start
    MedicationChange.DOSE -> R.string.medication_changed_dose
    MedicationChange.SCHEDULE -> R.string.medication_changed_schedule
    MedicationChange.DOSE_AND_SCHEDULE -> R.string.medication_changed_both
    MedicationChange.PAUSE -> R.string.medication_changed_pause
    MedicationChange.RESUME -> R.string.medication_changed_resume
    MedicationChange.DISCONTINUE -> R.string.medication_discontinued
    MedicationChange.BASELINE -> R.string.medication_changed_baseline
    else -> R.string.medication_changed_edit
}

@Composable
private fun MedicationRevisionEntity.effectiveTimeText(): String {
    if (changeType == MedicationChange.START ||
        (changeType == MedicationChange.DISCONTINUE && recordedAt != effectiveAt)
    ) return effectiveAt.medicationDate().medicationDateText()
    val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(LocalConfiguration.current.locales[0])
    return Instant.ofEpochMilli(effectiveAt).atZone(ZoneId.systemDefault()).format(format)
}

@Composable
private fun MedicationRevisionEntity.prescriptionText(): String =
    listOf(name, dose.ifBlank { stringResource(R.string.medication_dose_unspecified) }).joinToString(" · ")

@Composable
private fun RevisionCard(revision: MedicationRevisionEntity) {
    val locale = LocalConfiguration.current.locales[0]
    val schedules = remember(revision) {
        revision.schedules().sortedWith(compareBy({ it.hour }, { it.minute }))
    }
    StandardCard(title = stringResource(medicationChangeLabel(revision.changeType)), accent = MaterialTheme.colorScheme.primary) {
        Text(revision.effectiveTimeText(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(revision.prescriptionText(), style = MaterialTheme.typography.bodyLarge)
        if (revision.status == MedicationStatus.PAUSED && revision.changeType != MedicationChange.PAUSE) {
            Text(stringResource(R.string.medication_edit_paused), style = MaterialTheme.typography.bodyMedium)
        }
        if (schedules.isEmpty()) {
            Text(stringResource(R.string.medication_no_reminders), style = MaterialTheme.typography.bodyMedium)
        }
        schedules.forEach { slot ->
            val days = formatDaysOfWeek(slot.daysOfWeekMask, locale).ifBlank {
                stringResource(R.string.medication_summary_no_days)
            }
            Text(
                listOfNotNull(
                    formatTime(slot.hour, slot.minute),
                    days,
                    if (!slot.enabled) stringResource(R.string.medication_reminders_disabled) else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        revision.reason?.takeIf { it.isNotBlank() }?.let {
            Text(stringResource(R.string.medication_reason, it), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Only the linked snapshot can describe this log, even when a newer prescription is available. */
@Composable
private fun DoseCard(dose: MedicationDoseEntity, revision: MedicationRevisionEntity?) {
    val date = dose.dayStart.medicationDate().medicationDateText()
    val time = formatTime(dose.scheduledHour, dose.scheduledMinute)
    StandardCard(title = stringResource(R.string.medication_scheduled_for, date, time)) {
        Text(
            stringResource(if (dose.taken) R.string.coach_log_medication_taken else R.string.medication_not_taken),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        if (revision == null) {
            Text(stringResource(R.string.medication_legacy_dose), style = MaterialTheme.typography.bodyLarge)
        } else {
            Text(revision.prescriptionText(), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.medication_prescription_since, revision.effectiveTimeText()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
