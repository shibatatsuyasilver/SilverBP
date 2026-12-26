package com.silverbp.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.HeroNormalContainer
import com.silverbp.android.ui.theme.LightExtendedColors
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.PillShape
import com.silverbp.android.ui.theme.SilverBpExtendedColors

/** Presentation of an already classified reading. The localized label carries the exact band. */
enum class ReadingStatus {
    Normal, Caution, High, Low, Stage1, Stage2, Crisis;

    internal val icon
        get() = when (this) {
            Normal -> Icons.Filled.CheckCircle
            Caution -> Icons.Filled.ArrowUpward
            Low -> Icons.Filled.ArrowDownward
            High, Stage1, Stage2 -> Icons.Filled.Warning
            Crisis -> Icons.Filled.Error
        }

    internal fun foreground(colors: SilverBpExtendedColors): Color = when (this) {
        Normal -> colors.normal
        Caution -> colors.caution
        High -> colors.danger
        Low -> colors.low
        Stage1 -> colors.stage1
        Stage2 -> colors.stage2
        Crisis -> colors.crisis
    }

    internal fun container(colors: SilverBpExtendedColors): Color = when (this) {
        Normal -> colors.normalContainer
        Caution, Stage1 -> colors.cautionContainer
        Low -> colors.weightContainer
        High, Stage2, Crisis -> colors.dangerContainer
    }
}

/** Icons are decorative so TalkBack announces the adjacent category only once. */
@Composable
fun ReadingStatusLabel(
    text: String,
    status: ReadingStatus?,
    modifier: Modifier = Modifier,
    pill: Boolean = false,
    fallbackColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    icon: ImageVector? = null,
) {
    val hero = LocalOnHero.current
    val colors = if (hero) LightExtendedColors else LocalSilverBpColors.current
    val foreground = status?.foreground(colors) ?: fallbackColor
    val background = when {
        hero && status == ReadingStatus.Normal -> HeroNormalContainer
        status != null -> status.container(colors)
        hero -> HeroForeground
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Row(
        modifier = if (pill) {
            modifier.background(background, PillShape)
                .padding(horizontal = 10.dp, vertical = AppSpacing.tight)
        } else modifier,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon ?: status?.icon ?: Icons.Filled.Info,
            contentDescription = null,
            tint = foreground,
            modifier = Modifier.size(if (hero) 18.dp else 16.dp),
        )
        Text(
            text = text,
            style = if (hero) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = foreground,
        )
    }
}
