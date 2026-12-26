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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.core.db.MedicationKind
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.CheckCircle
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.ForgePrimary
import com.silverbp.android.ui.today.TodayMedDose
import com.silverbp.android.ui.today.deriveTodayDoses
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch

/** Use the same schedule matching, legacy labels and dose identity as the Today card. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoachLogMedicationScreen(onClose: () -> Unit, onManage: () -> Unit) {
    val coachRepo = remember { ServiceLocator.coachRepository }
    val medicationRepo = remember { ServiceLocator.medicationRepository }
    val currentMemberStore = remember { ServiceLocator.currentMemberStore }
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }
    val dayStart = remember { today.atStartOfDay(zone).toInstant().toEpochMilli() }

    val currentMemberId by currentMemberStore.flow.collectAsStateWithLifecycle(initialValue = "")
    val meds by remember(medicationRepo, currentMemberId) {
        medicationRepo.observeHistoryForMember(currentMemberId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val schedules by remember(medicationRepo, currentMemberId) {
        medicationRepo.observeSchedulesForMember(currentMemberId)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val revisions by remember(medicationRepo, currentMemberId, dayStart) {
        medicationRepo.observeDoseRevisions(currentMemberId, dayStart)
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val doses by remember(dayStart) {
        coachRepo.observeDosesForDay(dayStart)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val todayDoses = remember(currentMemberId, meds, schedules, doses, revisions, dayStart, today) {
        deriveTodayDoses(
            meds.filter { it.memberId == currentMemberId }, schedules, doses, today, dayStart, revisions,
        )
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.coach_log_medication_title),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cancel),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onManage) {
                        Icon(
                            Icons.Filled.Settings,
                            contentDescription = stringResource(R.string.medication_manage_action),
                        )
                    }
                },
            )
        },
    ) { padding ->
        when {
            meds.isEmpty() -> {
                EmptyState(
                    text = stringResource(R.string.coach_log_medication_empty),
                    cta = stringResource(R.string.medication_add),
                    onCta = onManage,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(AppSpacing.screenH),
                )
            }
            todayDoses.isEmpty() -> {
                EmptyState(
                    text = stringResource(R.string.medication_log_no_today_doses),
                    cta = stringResource(R.string.medication_manage_action),
                    onCta = onManage,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(AppSpacing.screenH),
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(
                        horizontal = AppSpacing.screenH,
                        vertical = AppSpacing.screenV,
                    ),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    items(todayDoses, key = { it.id }) { row ->
                        DoseRow(row) { taken ->
                            scope.launch {
                                coachRepo.upsertDose(row.toLog(taken, System.currentTimeMillis()))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(
    text: String,
    cta: String,
    onCta: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Medication,
                    contentDescription = null,
                    modifier = Modifier.size(30.dp),
                    tint = ForgePrimary,
                )
            }
            Spacer(Modifier.size(AppSpacing.sectionGap))
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(AppSpacing.sectionGap))
            ExpressivePrimaryButton(text = cta, onClick = onCta)
        }
    }
}

@Composable
private fun DoseRow(
    row: TodayMedDose,
    onChange: (Boolean) -> Unit,
) {
    val timeStr = formatTime(row.hour, row.minute)
    val kindLabelRes = if (row.kind == MedicationKind.SUPPLEMENT) {
        R.string.medication_kind_supplement
    } else {
        R.string.medication_kind_medication
    }
    StandardCard(
        contentPadding = AppSpacing.sectionGap,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Medication, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Spacer(Modifier.size(AppSpacing.itemGap))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
                Text(row.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    listOfNotNull(
                        row.doseLabelRes?.let { stringResource(it) } ?: row.dose.takeIf { it.isNotBlank() },
                        timeStr,
                        stringResource(kindLabelRes),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (row.taken) {
                    ReadingStatusLabel(
                        text = stringResource(R.string.coach_log_medication_taken),
                        status = ReadingStatus.Normal,
                        pill = true,
                    )
                }
            }
            Spacer(Modifier.size(AppSpacing.tight))
            val checkCd = if (row.taken) {
                "${row.name} ${stringResource(R.string.coach_log_medication_taken)}"
            } else {
                "${row.name} ${stringResource(R.string.medication_action_taken)}"
            }
            CheckCircle(
                checked = row.taken,
                onCheckedChange = onChange,
                contentDescription = "$timeStr · $checkCd",
            )
        }
    }
}
