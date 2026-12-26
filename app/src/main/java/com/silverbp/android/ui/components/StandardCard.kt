package com.silverbp.android.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppMotion
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.MetricAccent
import com.silverbp.android.ui.theme.SilverBpTheme

/** Bordered group with optional heading, trailing action and leading accent. */
@Composable
fun StandardCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    titleTrailing: (@Composable () -> Unit)? = null,
    contentPadding: Dp = AppSpacing.cardPadding,
    // Extra start inset for the title only, on top of [contentPadding]. Used by
    // groups that deliberately run a small [contentPadding] (so rows/dividers sit
    // close to the card edges) but still want the heading to line up with the
    // rows' own inner padding instead of hugging the card edge.
    titleStartPadding: Dp = 0.dp,
    cornerRadius: Dp = AppSpacing.cardCorner,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(AppSpacing.itemGap),
    onClick: (() -> Unit)? = null,
    accent: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)

    val cardModifier = modifier.fillMaxWidth()
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val body: @Composable ColumnScope.() -> Unit = {
        val stripe = if (accent == null) Modifier else Modifier
            .drawBehind {
                val width = AccentStripeWidth.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width
                drawRect(accent, topLeft = Offset(x, 0f), size = Size(width, size.height))
            }
            .padding(start = AccentStripeWidth)
        Column(
            modifier = Modifier.fillMaxWidth().then(stripe).padding(contentPadding),
            verticalArrangement = verticalArrangement,
        ) {
            if (title != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = titleStartPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    titleTrailing?.invoke()
                }
            }
            content()
        }
    }

    if (onClick == null) {
        Card(
            modifier = cardModifier,
            shape = shape,
            colors = colors,
            border = border,
            content = body,
        )
    } else {
        val interactionSource = remember { MutableInteractionSource() }
        val pressed by interactionSource.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (pressed) 0.985f else 1f,
            animationSpec = AppMotion.springSnappy(),
            label = "StandardCardPressScale",
        )
        Card(
            onClick = onClick,
            modifier = cardModifier
                .sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            shape = shape,
            colors = colors,
            border = border,
            interactionSource = interactionSource,
            content = body,
        )
    }
}

private val AccentStripeWidth = 4.dp

@Preview(name = "StandardCard — dark", showBackground = true, backgroundColor = 0xFF12131F)
@Composable
private fun StandardCardPreview() {
    SilverBpTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            StandardCard(title = "本週概況") {
                Text(
                    text = "血壓、血糖與體重的趨勢都在目標範圍內。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StandardCard(
                title = "最近一次血壓",
                accent = MetricAccent.Bp,
                onClick = {},
            ) {
                Text(
                    text = "128 / 82 mmHg",
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = "點一下查看歷史",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
