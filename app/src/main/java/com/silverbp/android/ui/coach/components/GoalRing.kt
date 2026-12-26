package com.silverbp.android.ui.coach.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** The ring conveys progress. The adjacent label and count give the exact values. */
@Composable
fun GoalRing(
    ratio: Float,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    sizeDp: Int = 54,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    Box(
        modifier = modifier.size(sizeDp.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = { ratio.coerceIn(0f, 1f) },
            modifier = Modifier.matchParentSize(),
            color = color,
            trackColor = color.copy(alpha = 0.13f),
            strokeWidth = sizeDp.dp / 10,
        )
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(sizeDp.dp * 0.44f))
    }
}
