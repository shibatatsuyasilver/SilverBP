package com.silverbp.android.ui.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.MeasurementQuality
import com.silverbp.android.core.measurement.BpMeasurementSession
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.flow.Flow
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Inline within the day's StandardCard. Only matching readings are editable search results. */
@Composable
internal fun BpSessionHistoryCard(
    matches: BpMeasurementSession,
    filtered: Boolean,
    observeFullSession: (BpMeasurementSession) -> Flow<BpMeasurementSession?>,
    guideline: HypertensionGuideline,
    onEdit: (BpReading) -> Unit,
    onDelete: (BpReading) -> Unit,
) {
    // A search may match just one reading in a complete session. Never present
    // a partial average as the whole session or mark the group incomplete.
    val session = if (filtered && !matches.isComplete) {
        val full by remember(matches.memberId, matches.sessionId) {
            observeFullSession(matches)
        }.collectAsStateWithLifecycle(initialValue = null)
        full
    } else matches
    var expanded by rememberSaveable { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val day = matches.latest.timestamp.atZone(zone).toLocalDate()
    val showDates = matches.readings.any { it.timestamp.atZone(zone).toLocalDate() != day }
    if (session != null) {
        SessionHeader(session, matches, expanded) { expanded = !expanded }
    }
    // Keep the original rows usable if the full group cannot be loaded.
    if (expanded || session == null) {
        matches.readings.forEachIndexed { index, reading ->
            if (session != null || index > 0) ReadingDivider()
            BpReadingRow(
                reading = reading,
                showDetails = true,
                showNote = true,
                guideline = guideline,
                onClick = { onEdit(reading) },
                onLongClick = { onDelete(reading) },
                inSession = true,
                showDate = showDates,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionHeader(
    session: BpMeasurementSession,
    matches: BpMeasurementSession,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val time = remember(zone) { DateTimeFormatter.ofPattern("HH:mm").withZone(zone) }
    val latestMatch = matches.readings.maxOf { it.timestamp }
    val action = stringResource(
        if (expanded) R.string.bp_session_history_collapse else R.string.bp_session_history_expand,
    )
    Column(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = AppSpacing.touchTarget)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
            .padding(AppSpacing.compactCardPadding),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.bp_session_history_average, time.format(latestMatch)),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = action,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${session.averageSystolic} / ${session.averageDiastolic}",
                style = MaterialTheme.typography.headlineLarge,
            )
            Text(stringResource(R.string.mmhg), style = MaterialTheme.typography.labelMedium)
            session.averagePulse?.let {
                Text(stringResource(R.string.bp_session_history_pulse, it), style = MaterialTheme.typography.labelMedium)
            }
        }
        val status = when {
            session.isComplete -> R.string.bp_session_history_complete
            session.isEnded -> R.string.bp_session_history_incomplete
            else -> R.string.bp_session_history_active
        }
        ReadingStatusLabel(
            text = stringResource(status, session.readings.size, session.targetCount),
            status = if (session.isComplete) ReadingStatus.Normal else ReadingStatus.Caution,
            icon = if (session.isComplete) Icons.Filled.CheckCircle else Icons.Filled.Schedule,
            pill = true,
        )
        if (matches.readings.size < session.readings.size) {
            Text(
                stringResource(R.string.bp_session_history_matching, matches.readings.size),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (session.readings.any { MeasurementQuality.isCrisis(it.systolic, it.diastolic) }) {
            ReadingStatusLabel(stringResource(R.string.bp_crisis_warning_title), ReadingStatus.Crisis, pill = true)
        }
        if (session.differsTooMuch) {
            ReadingStatusLabel(
                stringResource(R.string.bp_session_history_variation),
                ReadingStatus.Caution, pill = true, icon = Icons.Filled.Warning,
            )
        }
        if (expanded && session.readings.size > 1) {
            Text(
                stringResource(
                    R.string.bp_session_history_difference,
                    session.systolicDifference, session.diastolicDifference,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
