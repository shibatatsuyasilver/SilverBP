package com.silverbp.android.ui.coach.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.ui.coach.WeeklyProgressUi
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun WeeklyProgressCard(
    state: WeeklyProgressUi,
    modifier: Modifier = Modifier,
) {
    StandardCard(modifier = modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.BarChart, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.coach_weekly_progress_title), style = MaterialTheme.typography.titleMedium)
        }
        Text(
            if (state.hasData) state.placeholderText else stringResource(R.string.coach_weekly_progress_placeholder),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
