package com.silverbp.android.ui.achievements

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.silverbp.android.achievements.MedalKind
import com.silverbp.android.achievements.MedalTier
import com.silverbp.android.ui.theme.LocalSilverBpColors

/** A theme-aware tier rim and a full-contrast icon remain distinct in both modes. */
@Composable
fun MedalBadge(
    medal: MedalKind,
    unlocked: Boolean,
    modifier: Modifier = Modifier,
    sizeDp: Int = 56,
) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalSilverBpColors.current
    val tierColor = when (medal.tier) {
        MedalTier.Bronze -> palette.stage1
        MedalTier.Silver -> colors.onSurfaceVariant
        MedalTier.Gold -> palette.caution
        MedalTier.Platinum -> palette.low
        MedalTier.Diamond -> palette.glucose
    }
    val rim = if (unlocked) tierColor else colors.outlineVariant
    val iconTint = if (unlocked) tierColor else colors.onSurfaceVariant

    Box(
        modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(colors.surface)
            .background(rim.copy(alpha = 0.10f))
            .border(width = 2.dp, color = rim, shape = CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = medal.icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size((sizeDp * 0.55f).dp),
        )
    }
}
