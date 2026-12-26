package com.silverbp.android.ui.today

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import com.silverbp.android.R
import com.silverbp.android.analytics.CoverageSummary
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.theme.AppSpacing

/** Each row opens the same week and measurement type in the calendar. */
@Composable
internal fun MeasurementCoverageCard(
    week: Map<ReadingType, CoverageSummary>,
    onOpenCalendar: (ReadingType) -> Unit,
    modifier: Modifier = Modifier,
) {
    StandardCard(
        title = stringResource(R.string.calendar_week_title),
        modifier = modifier,
        verticalArrangement = Arrangement.Top,
    ) {
        val calendar = stringResource(R.string.calendar_title)
        week.forEach { (type, summary) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = AppSpacing.touchTarget)
                    .clickable(role = Role.Button, onClickLabel = calendar) { onOpenCalendar(type) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                Text(
                    text = type.label(),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.calendar_week_days, summary.recordedDays, summary.checkedDays),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = null)
            }
        }
    }
}
