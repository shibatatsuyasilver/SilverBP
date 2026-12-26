package com.silverbp.android.ui.coach

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationKind
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveAssistChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.SettingsDivider
import com.silverbp.android.ui.components.SettingsGroup
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Keep stopped prescriptions accessible for their history, separately from ongoing treatment.
 * Entry point from [CoachLogMedicationScreen]'s top-bar Manage action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MedicationManageScreen(
    onClose: () -> Unit,
    onAddNew: () -> Unit,
    onEdit: (medicationId: String) -> Unit,
    onTimeline: (medicationId: String) -> Unit,
) {
    val medicationRepo = remember { ServiceLocator.medicationRepository }
    val currentMemberStore = remember { ServiceLocator.currentMemberStore }
    val scope = rememberCoroutineScope()

    val currentMemberId by currentMemberStore.flow.collectAsStateWithLifecycle(initialValue = "")
    val meds by remember(medicationRepo, currentMemberId) {
        medicationRepo.observeHistoryForMember(currentMemberId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val schedules by remember(medicationRepo, currentMemberId) {
        medicationRepo.observeSchedulesForMember(currentMemberId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val schedulesByMed = remember(schedules) { schedules.groupBy { it.medicationId } }

    var pending by remember(currentMemberId) { mutableStateOf<Pair<MedicationEntity, MedicationAction>?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val saveError = stringResource(R.string.medication_save_failed)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.medication_manage_title),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.a11y_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (meds.isEmpty()) {
            EmptyState(padding, onAddNew)
            return@Scaffold
        }

        val sections = remember(meds, currentMemberId) {
            meds.filter { it.memberId == currentMemberId }
                .groupBy { if (it.discontinuedAt == null) it.kind else null }
                .entries.sortedBy {
                    when (it.key) {
                        MedicationKind.MEDICATION -> 0
                        MedicationKind.SUPPLEMENT -> 1
                        null -> 3
                        else -> 2
                    }
                }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            // Add CTA — Expressive primary button mirroring the restyled flagship's
            // list-header actions (replaces the old plain FloatingActionButton).
            item(key = "add-cta") {
                ExpressivePrimaryButton(
                    text = stringResource(R.string.medication_add),
                    onClick = onAddNew,
                    icon = Icons.Filled.Add,
                    fillWidth = true,
                )
            }

            sections.forEach { (kind, rows) ->
                item(key = if (kind == null) "stopped" else "section-$kind") {
                    val title = when (kind) {
                        MedicationKind.MEDICATION -> stringResource(R.string.medication_section_medications)
                        MedicationKind.SUPPLEMENT -> stringResource(R.string.medication_section_supplements)
                        null -> stringResource(R.string.medication_discontinued)
                        else -> kind
                    }
                    SettingsGroup(title) {
                        rows.forEachIndexed { index, med ->
                            if (index > 0) SettingsDivider()
                            key(med.id) {
                                MedicationRow(
                                    med = med,
                                    schedules = schedulesByMed[med.id].orEmpty(),
                                    onEdit = { onEdit(med.id) },
                                    onTimeline = { onTimeline(med.id) },
                                    onAction = { pending = med to it },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pending?.let { (target, action) ->
        MedicationLifecycleDialog(
            medication = target,
            action = action,
            onDismiss = { pending = null },
            onConfirm = { day, reason ->
                pending = null
                scope.launch {
                    val saved = try {
                        when (action) {
                            MedicationAction.Pause -> medicationRepo.pause(target.id, reason)
                            MedicationAction.Resume -> medicationRepo.resume(target.id, reason)
                            MedicationAction.Discontinue -> {
                                val at = discontinuationTime(day, target.startedAt, System.currentTimeMillis())
                                at != null && medicationRepo.discontinue(target.id, at, reason)
                            }
                            MedicationAction.PermanentDelete -> medicationRepo.permanentlyDelete(target.id, confirmed = true)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    if (!saved) snackbar.showSnackbar(saveError)
                }
            },
        )
    }
}

@Composable
private fun EmptyState(padding: PaddingValues, onAddNew: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(AppSpacing.screenH),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(R.string.medication_manage_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(AppSpacing.sectionGap))
            ExpressivePrimaryButton(
                text = stringResource(R.string.medication_add),
                onClick = onAddNew,
                icon = Icons.Filled.Add,
            )
        }
    }
}

@Composable
private fun MedicationRow(
    med: MedicationEntity,
    schedules: List<MedicationScheduleEntity>,
    onEdit: () -> Unit,
    onTimeline: () -> Unit,
    onAction: (MedicationAction) -> Unit,
) {
    var menuOpen by remember(med) { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Box(
                modifier = Modifier.size(40.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Medication,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(med.name, style = MaterialTheme.typography.titleMedium)
                if (med.discontinuedAt == null && med.dose.isNotBlank()) {
                    Text(
                        med.dose,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (med.discontinuedAt == null) {
                IconButton(onClick = onEdit, modifier = Modifier.size(AppSpacing.touchTarget)) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = "${stringResource(R.string.medication_edit_title)} · ${med.name}",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(AppSpacing.touchTarget)) {
                    Icon(Icons.Filled.MoreVert, stringResource(R.string.medication_actions, med.name))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    med.availableActions().forEach { action ->
                        val deleting = action == MedicationAction.PermanentDelete
                        if (deleting && med.discontinuedAt == null) HorizontalDivider()
                        DropdownMenuItem(
                            modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                            text = {
                                if (deleting) Text(stringResource(action.label), color = MaterialTheme.colorScheme.error)
                                else Text(stringResource(action.label))
                            },
                            onClick = {
                                menuOpen = false
                                onAction(action)
                            },
                        )
                    }
                }
            }
        }
        MedicationStatusLabel(med)
        if (med.discontinuedAt == null) {
            val summary = formatScheduleSummary(schedules, LocalConfiguration.current.locales[0])
            Text(
                when {
                    schedules.isEmpty() -> stringResource(R.string.medication_no_schedules)
                    summary.isBlank() -> stringResource(R.string.medication_reminders_disabled)
                    else -> summary
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ExpressiveAssistChip(label = stringResource(R.string.medication_history), onClick = onTimeline)
    }
}
