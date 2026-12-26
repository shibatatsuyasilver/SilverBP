package com.silverbp.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape
import com.silverbp.android.ui.theme.SilverBpTheme

/** [leadingDotColor] identifies a member or metric. The outline and weight show selection. */
@Composable
fun ExpressiveFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingDotColor: Color? = null,
) {
    ChipSurface(
        label = label,
        onClick = onClick,
        modifier = modifier.semantics { this.selected = selected },
        selected = selected,
        leadingDotColor = leadingDotColor,
    )
}

@Composable
fun ExpressiveAssistChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ChipSurface(label = label, onClick = onClick, modifier = modifier)
}

@Composable
private fun ChipSurface(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    selected: Boolean = false,
    leadingDotColor: Color? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .clip(PillShape)
            .background(if (selected) colors.primaryContainer else colors.surface)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) colors.primary else colors.outline,
                shape = PillShape,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget)
            .padding(horizontal = 14.dp, vertical = AppSpacing.itemGap),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingDotColor != null) {
            Box(modifier = Modifier.size(10.dp).background(leadingDotColor, CircleShape))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) colors.onPrimaryContainer else colors.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}

@Preview(name = "ExpressiveChip — dark", showBackground = true)
@Composable
private fun ExpressiveChipPreview() {
    SilverBpTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                ExpressiveFilterChip(label = "7 天", selected = true, onClick = {})
                ExpressiveFilterChip(label = "30 天", selected = false, onClick = {})
                ExpressiveFilterChip(label = "90 天", selected = false, onClick = {})
            }
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                ExpressiveFilterChip(
                    label = "美玲",
                    selected = true,
                    onClick = {},
                    leadingDotColor = MaterialTheme.colorScheme.tertiary,
                )
                ExpressiveFilterChip(
                    label = "志明",
                    selected = false,
                    onClick = {},
                    leadingDotColor = MaterialTheme.colorScheme.secondary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                ExpressiveAssistChip(label = "我的血壓正常嗎?", onClick = {})
                ExpressiveAssistChip(label = "怎麼降鈉?", onClick = {})
            }
        }
    }
}
