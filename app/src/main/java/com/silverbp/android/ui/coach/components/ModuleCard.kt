package com.silverbp.android.ui.coach.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.ui.coach.ModuleKey
import com.silverbp.android.ui.coach.ModuleRowUi
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.colorForModule
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun ModuleCard(
    row: ModuleRowUi,
    modifier: Modifier = Modifier,
    onTap: (() -> Unit)? = null,
) {
    // Only medication names come from the user. Localize the other module labels here.
    val label = when (row.moduleKey) {
        ModuleKey.Exercise -> stringResource(R.string.coach_module_exercise)
        ModuleKey.Diet -> stringResource(R.string.coach_module_diet)
        ModuleKey.Sleep -> stringResource(R.string.coach_module_sleep)
        ModuleKey.Medication -> row.displayName.ifBlank { stringResource(R.string.coach_module_medication) }
    }
    val icon = when (row.moduleKey) {
        ModuleKey.Exercise -> Icons.AutoMirrored.Filled.DirectionsWalk
        ModuleKey.Diet -> Icons.Filled.Restaurant
        ModuleKey.Sleep -> Icons.Filled.Bedtime
        ModuleKey.Medication -> Icons.Filled.Medication
    }
    StandardCard(
        modifier = modifier,
        contentPadding = AppSpacing.sectionGap,
        onClick = onTap,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GoalRing(ratio = row.ratio, icon = icon, color = colorForModule(row.moduleKey))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    if (onTap != null) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Text(
                    stringResource(R.string.coach_module_progress, row.completed, row.target),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}
