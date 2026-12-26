package com.silverbp.android.ui.measurement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.ui.components.BpReadingValue
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroForeground
import com.silverbp.android.ui.components.HeroForegroundDim
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.HeroPulsePill
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.history.BpReadingRow
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
internal fun BpSessionSummary(
    state: BpSessionState.Summary,
    onEdit: (String) -> Unit,
    onDone: () -> Unit,
) {
    val group = state.session
    var details by rememberSaveable(group.sessionId) { mutableStateOf(false) }
    ReadingStatusLabel(
        text = stringResource(
            if (group.isComplete) R.string.bp_session_history_complete else R.string.bp_session_history_incomplete,
            group.readings.size, group.targetCount,
        ),
        status = if (group.isComplete) ReadingStatus.Normal else ReadingStatus.Caution,
        icon = if (group.isComplete) Icons.Filled.Check else Icons.Filled.Schedule,
        pill = true,
    )
    SessionHero(
        title = stringResource(R.string.bp_session_average),
        systolic = group.averageSystolic,
        diastolic = group.averageDiastolic,
        pulse = group.averagePulse,
        average = true,
    )
    if (group.readings.size > 1) {
        StandardCard {
            Text(
                stringResource(R.string.bp_session_history_difference, group.systolicDifference, group.diastolicDifference),
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
    if (group.differsTooMuch) SessionQualityHint()
    StandardCard(contentPadding = 0.dp, verticalArrangement = Arrangement.Top) {
        group.readings.forEachIndexed { index, reading ->
            if (index > 0) HorizontalDivider()
            BpReadingRow(
                reading = reading,
                showDetails = details,
                showNote = details,
                guideline = state.member.guideline,
                onClick = { onEdit(reading.id.toString()) },
                inSession = true,
                showDate = details,
            )
        }
    }
    ExpressiveSecondaryButton(
        text = stringResource(if (details) R.string.bp_session_less else R.string.bp_session_full),
        onClick = { details = !details },
        fillWidth = true,
    )
    ExpressivePrimaryButton(
        text = stringResource(R.string.bp_session_done),
        onClick = onDone,
        icon = Icons.Filled.Check,
        fillWidth = true,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SessionHero(title: String, systolic: Int, diastolic: Int, pulse: Int?, average: Boolean = false) {
    HeroCard {
        HeroLabel(title, icon = Icons.Filled.Favorite)
        BpReadingValue(
            systolic, diastolic,
            sbpColor = HeroForeground, dbpColor = HeroForeground, separatorColor = HeroForegroundDim,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            Text(stringResource(R.string.mmhg), style = MaterialTheme.typography.bodyLarge)
            if (pulse != null) {
                HeroPulsePill(
                    stringResource(if (average) R.string.bp_session_history_pulse else R.string.bp_session_pulse, pulse),
                    icon = Icons.Filled.MonitorHeart,
                )
            }
        }
    }
}

@Composable
internal fun SessionQualityHint() {
    StandardCard(containerColor = LocalSilverBpColors.current.cautionContainer) {
        ReadingStatusLabel(
            text = stringResource(R.string.bp_session_history_variation),
            status = ReadingStatus.Caution,
            icon = Icons.Filled.Warning,
        )
        Text(
            stringResource(R.string.bp_quality_title),
            style = MaterialTheme.typography.titleMedium,
            color = LocalSilverBpColors.current.caution,
        )
    }
}
