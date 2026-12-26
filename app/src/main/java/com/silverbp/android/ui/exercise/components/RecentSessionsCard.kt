package com.silverbp.android.ui.exercise.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.exercise.ExerciseMath
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.colorForKind
import com.silverbp.android.ui.exercise.iconForKind
import com.silverbp.android.ui.exercise.labelResForKind
import com.silverbp.android.ui.theme.AppSpacing
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun RecentSessionsCard(
    sessions: List<ExerciseSession>,
    onSessionClick: (ExerciseSession) -> Unit,
    modifier: Modifier = Modifier,
    titleRes: Int? = R.string.exercise_recent_sessions,
    bpContent: @Composable (ExerciseSession) -> Unit = {},
) {
    StandardCard(
        modifier = modifier,
        title = titleRes?.let { stringResource(it) },
        contentPadding = AppSpacing.compactCardPadding,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        if (sessions.isEmpty()) {
            Text(
                stringResource(R.string.exercise_history_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            sessions.forEachIndexed { index, session ->
                if (index > 0) HorizontalDivider()
                SessionRow(session) { onSessionClick(session) }
                bpContent(session)
            }
        }
    }
}

@Composable
private fun SessionRow(session: ExerciseSession, onClick: () -> Unit) {
    val fmt = DateTimeFormatter.ofPattern("MM/dd HH:mm", Locale.TAIWAN).withZone(ZoneId.systemDefault())
    val color = colorForKind(session.kind)

    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .heightIn(min = AppSpacing.touchTarget)
            .padding(vertical = AppSpacing.itemGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Box(
            Modifier.size(40.dp).background(color.copy(alpha = 0.12f), MaterialTheme.shapes.extraSmall),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconForKind(session.kind),
                contentDescription = stringResource(labelResForKind(session.kind)),
                tint = color,
            )
        }
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.padding(end = AppSpacing.itemGap)) {
                Text(fmt.format(session.startedAt), style = MaterialTheme.typography.titleSmall)
                Text(
                    ExerciseMath.formatDuration(session.activeDurationMillis),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                ExerciseMath.formatDistance(session.distanceMeters),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
