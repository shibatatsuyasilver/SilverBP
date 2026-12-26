package com.silverbp.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MonitorWeight
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.MetricAccent
import com.silverbp.android.ui.theme.SilverBpTheme

/** Edit, history and new entry remain independently focusable actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetricCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    value: String,
    unit: String? = null,
    time: String? = null,
    categoryColor: Color? = null,
    categoryLabel: String? = null,
    onClick: (() -> Unit)? = null,
    onTimeClick: (() -> Unit)? = null,
    onAddAnother: (() -> Unit)? = null,
    addLabel: String? = null,
    addCd: String? = null,
    modifier: Modifier = Modifier,
    status: ReadingStatus? = null,
    editLabel: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    StandardCard(
        modifier = modifier.heightIn(min = 168.dp),
        contentPadding = AppSpacing.compactCardPadding,
    ) {
        // Sibling targets keep a tap in the gutter from editing a different reading.
        val edit = if (onClick != null) Modifier.clickable(onClickLabel = editLabel, onClick = onClick) else Modifier
        Column(
            modifier = Modifier.fillMaxWidth().then(edit).heightIn(min = AppSpacing.touchTarget),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
                verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                MetricHeader(icon, accent, title)
                if (categoryLabel != null) {
                    ReadingStatusLabel(
                        text = categoryLabel,
                        status = status,
                        pill = true,
                        fallbackColor = categoryColor ?: colors.onSurfaceVariant,
                    )
                }
            }
            MetricValue(value, unit, compact = true)
        }
        if (time != null) {
            if (onTimeClick != null) {
                TextButton(
                    onClick = onTimeClick,
                    modifier = Modifier.sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget),
                    contentPadding = PaddingValues(horizontal = AppSpacing.tight),
                ) {
                    Text(time, style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Text(time, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
        if (onAddAnother != null && addLabel != null) {
            Button(
                onClick = onAddAnother,
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = AppSpacing.touchTarget)
                    .semantics { if (addCd != null) contentDescription = addCd },
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(AppSpacing.tight),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ),
            ) {
                AddLabel(addLabel)
            }
        }
    }
}

/** The value stays together. A unit that does not fit moves to the next line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MetricValue(
    value: String,
    unit: String?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val type = MaterialTheme.typography
    val valueStyle = if (compact) type.displaySmall else type.displayLarge
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        Text(
            text = value,
            style = valueStyle,
            autoSize = TextAutoSize.StepBased(
                minFontSize = type.titleMedium.fontSize,
                maxFontSize = valueStyle.fontSize,
            ),
            maxLines = 1,
            modifier = Modifier.alignByBaseline(),
        )
        if (unit != null) {
            Text(
                text = unit,
                style = if (compact) type.labelSmall else type.labelLarge,
                color = if (LocalOnHero.current) HeroForeground else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

@Composable
fun MetricCardEmpty(
    icon: ImageVector,
    accent: Color,
    title: String,
    ctaText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The whole empty card performs the same action, so expose one focus target.
    StandardCard(
        modifier = modifier.heightIn(min = 168.dp),
        contentPadding = AppSpacing.compactCardPadding,
        onClick = onClick,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.touchTarget + AppSpacing.itemGap),
    ) {
        MetricHeader(icon, accent, title)
        Box(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = AppSpacing.touchTarget)
                .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.small)
                .padding(AppSpacing.tight),
            contentAlignment = Alignment.Center,
        ) {
            AddLabel(ctaText)
        }
    }
}

@Composable
private fun AddLabel(label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        val tint = MaterialTheme.colorScheme.onPrimaryContainer
        Icon(Icons.Filled.Add, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(text = label, color = tint, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun MetricHeader(icon: ImageVector, accent: Color, title: String) {
    Row(
        modifier = Modifier.padding(end = AppSpacing.tight),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(32.dp)
                .background(LocalSilverBpColors.current.metricContainer(accent), MaterialTheme.shapes.extraSmall),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = accent, modifier = Modifier.size(21.dp))
        }
        Text(text = title, style = MaterialTheme.typography.titleMedium)
    }
}

@Preview(name = "MetricCard · dark", showBackground = true, backgroundColor = 0xFF12131F)
@Composable
private fun MetricCardPreview() {
    SilverBpTheme {
        Column(
            modifier = Modifier.padding(AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            MetricCard(
                icon = Icons.Filled.WaterDrop,
                accent = MetricAccent.Glucose,
                title = "血糖",
                value = "5.4",
                unit = "mmol/L",
                time = "07:15",
                status = ReadingStatus.Normal,
                categoryLabel = "正常",
                onClick = {},
                onAddAnother = {},
                addLabel = "記一筆",
            )
            MetricCard(
                icon = Icons.Filled.MonitorWeight,
                accent = MetricAccent.Weight,
                title = "體重",
                value = "68.5",
                unit = "公斤",
                time = "昨天",
                status = ReadingStatus.Normal,
                categoryLabel = "正常 · BMI 22.8",
                onClick = {},
            )
            MetricCardEmpty(
                icon = Icons.Filled.WaterDrop,
                accent = MetricAccent.Glucose,
                title = "血糖",
                ctaText = "記一筆",
                onClick = {},
            )
        }
    }
}
