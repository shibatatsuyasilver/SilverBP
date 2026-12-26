package com.silverbp.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.ForgeHeroFrom
import com.silverbp.android.ui.theme.ForgeHeroMiddle
import com.silverbp.android.ui.theme.ForgeHeroTo
import com.silverbp.android.ui.theme.HeroButtonText
import com.silverbp.android.ui.theme.HeroShape
import com.silverbp.android.ui.theme.SilverBpTheme

val HeroForeground = Color.White
val HeroForegroundDim = Color.White.copy(alpha = 0.95f)
internal val LocalOnHero = staticCompositionLocalOf { false }

/** The single emphasis surface for a reading or task. Both themes use white content. */
@Composable
fun HeroCard(
    modifier: Modifier = Modifier,
    shape: Shape = HeroShape,
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides HeroForeground, LocalOnHero provides true) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .shadow(5.dp, shape, clip = false, ambientColor = ForgeHeroFrom, spotColor = ForgeHeroFrom)
                .clip(shape)
                .heroBackground()
                .padding(AppSpacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            content = content,
        )
    }
}

private fun Modifier.heroBackground() = drawWithCache {
    // CSS 115 degrees, projected across the actual card bounds.
    val direction = Offset(0.9063f, 0.4226f)
    val half = direction * ((size.width * direction.x + size.height * direction.y) / 2f)
    val center = Offset(size.width / 2f, size.height / 2f)
    val gradient = Brush.linearGradient(
        0f to ForgeHeroFrom, 0.75f to ForgeHeroMiddle, 1f to ForgeHeroTo,
        start = center - half,
        end = center + half,
    )
    val curves = Path().apply {
        repeat(9) { index ->
            val shift = index * 0.025f
            moveTo(size.width * (0.38f + shift), size.height)
            cubicTo(
                size.width * 0.87f, size.height * 0.92f,
                size.width * (0.72f + shift), size.height * 0.10f,
                size.width, size.height * (0.06f + shift),
            )
        }
    }
    val stroke = Stroke(width = 0.8.dp.toPx())
    onDrawBehind {
        drawRect(gradient)
        drawPath(curves, HeroForeground.copy(alpha = 0.10f), style = stroke)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HeroLabel(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        Row(
            modifier = Modifier.padding(end = AppSpacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            if (icon != null) Icon(icon, contentDescription = null)
            Text(text = text, style = MaterialTheme.typography.titleLarge)
        }
        trailing?.invoke()
    }
}

/** Pass the typed status for its icon. Retain the tint parameter for existing callers. */
@Composable
fun HeroStatusPill(
    text: String,
    dotColor: Color = HeroButtonText,
    modifier: Modifier = Modifier,
    status: ReadingStatus? = null,
) {
    ReadingStatusLabel(
        text = text,
        status = status,
        modifier = modifier,
        pill = true,
        fallbackColor = dotColor,
    )
}

@Composable
fun HeroPulsePill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Filled.Favorite,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Preview(name = "HeroCard · BP (dark)", showBackground = true, backgroundColor = 0xFF12131F)
@Composable
private fun HeroCardBpPreview() {
    SilverBpTheme {
        Box(modifier = Modifier.padding(AppSpacing.screenH)) {
            HeroCard {
                HeroLabel(
                    text = "血壓",
                    trailing = { HeroStatusPill(text = "正常", status = ReadingStatus.Normal) },
                )
                BpReadingValue(
                    systolic = 120,
                    diastolic = 80,
                    sbpColor = HeroForeground,
                    dbpColor = HeroForeground,
                    separatorColor = HeroForegroundDim,
                )
                HeroPulsePill(text = "脈搏 72 bpm")
            }
        }
    }
}
