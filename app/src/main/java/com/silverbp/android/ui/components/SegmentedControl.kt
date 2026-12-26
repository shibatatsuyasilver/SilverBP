package com.silverbp.android.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppMotion
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.SilverBpTheme

/** A single-choice control. Long translations and large text can use one row per option. */
@Composable
fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    leadingIcons: List<ImageVector>? = null,
) {
    if (options.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val trackShape = MaterialTheme.shapes.medium
    val segmentShape = MaterialTheme.shapes.small
    val indicatorPos by animateFloatAsState(
        targetValue = selectedIndex.coerceIn(0, options.lastIndex).toFloat(),
        animationSpec = AppMotion.springDefault(),
        label = "segmentIndicator",
    )

    Layout(
        modifier = modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(colors.surfaceVariant)
            .border(1.dp, colors.outlineVariant, trackShape)
            .selectableGroup(),
        content = {
            // Only the raised surface is inset. Each tab owns its full slot, including the edges.
            Box(
                modifier = Modifier
                    .padding(AppSpacing.tight)
                    .shadow(1.dp, segmentShape)
                    .background(colors.surface, segmentShape),
            )
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val tint = if (selected) colors.primary else colors.onSurfaceVariant
                Row(
                    modifier = Modifier
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelect(index) },
                        )
                        .padding(AppSpacing.itemGap),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    leadingIcons?.getOrNull(index)?.let { icon ->
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = tint,
                        )
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = tint,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val tabs = measurables.drop(1)
        val target = AppSpacing.touchTarget.roundToPx()
        val widest = tabs.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }.coerceAtLeast(target)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else widest * tabs.size
        val stacked = widest > width / tabs.size
        val rows = if (stacked) tabs.size else 1
        val tabWidth = if (stacked) width else width / tabs.size
        val tabHeight = tabs.maxOf { it.maxIntrinsicHeight(tabWidth) }
            .coerceAtLeast(maxOf(target, constraints.minHeight / rows))
            .coerceAtMost(constraints.maxHeight / rows)
        val slot = Constraints.fixed(tabWidth, tabHeight)
        val indicator = measurables.first().measure(slot)
        val labels = tabs.map { it.measure(slot) }
        val stepX = if (stacked) 0 else tabWidth
        val stepY = if (stacked) tabHeight else 0
        layout(width, tabHeight * rows) {
            indicator.placeRelative((indicatorPos * stepX).toInt(), (indicatorPos * stepY).toInt())
            labels.forEachIndexed { index, label ->
                label.placeRelative(index * stepX, index * stepY)
            }
        }
    }
}

@Preview(name = "SegmentedControl · Dark", showBackground = true, backgroundColor = 0xFF12131F)
@Composable
private fun SegmentedControlPreview() {
    SilverBpTheme {
        Box(modifier = Modifier.padding(AppSpacing.screenH)) {
            SegmentedControl(
                options = listOf("紀錄", "分析"),
                selectedIndex = 1,
                onSelect = {},
                leadingIcons = listOf(
                    Icons.AutoMirrored.Filled.List,
                    Icons.Filled.BarChart,
                ),
            )
        }
    }
}
