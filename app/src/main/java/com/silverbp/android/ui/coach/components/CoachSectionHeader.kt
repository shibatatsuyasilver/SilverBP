package com.silverbp.android.ui.coach.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
internal fun CoachSectionHeader(
    icon: ImageVector,
    title: String,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    val background = if (tint == MaterialTheme.colorScheme.primary) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        LocalSilverBpColors.current.metricContainer(tint)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Box(
            modifier = Modifier.size(36.dp).background(background, MaterialTheme.shapes.extraSmall),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = tint)
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}
