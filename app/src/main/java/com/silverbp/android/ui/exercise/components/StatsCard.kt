package com.silverbp.android.ui.exercise.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

/** Shared reading order for the live map, the save screen and saved exercise details. */
@Composable
fun StatsCard(
    distance: String,
    distanceLabel: String,
    duration: String,
    durationLabel: String,
    pace: String,
    paceLabel: String,
    steps: String?,
    stepsLabel: String,
    modifier: Modifier = Modifier,
    showSteps: Boolean = true,
    live: Boolean = false,
) {
    val metrics = buildList {
        add(distanceLabel to distance)
        add(durationLabel to duration)
        add(paceLabel to pace)
        if (showSteps) add(stepsLabel to (steps ?: "—"))
    }
    val columns = if (LocalDensity.current.fontScale > 1.5f) 1 else 2
    val normal = LocalSilverBpColors.current.normal
    val colors = MaterialTheme.colorScheme
    StandardCard(
        modifier = modifier,
        contentPadding = 0.dp,
        verticalArrangement = Arrangement.Top,
    ) {
        metrics.chunked(columns).forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        if (row.size == 2) {
                            drawLine(
                                colors.outlineVariant,
                                Offset(center.x, 0f),
                                Offset(center.x, size.height),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEachIndexed { column, (label, value) ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) {}
                            .heightIn(min = 83.dp)
                            .padding(AppSpacing.itemGap),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            value,
                            style = MaterialTheme.typography.headlineLarge,
                            color = if (live && index == 0 && column == 0) normal else colors.onSurface,
                            textAlign = TextAlign.Center,
                            autoSize = TextAutoSize.StepBased(
                                minFontSize = 16.sp,
                                maxFontSize = if (live) 29.sp else 26.sp,
                            ),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
