package com.silverbp.android.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.MetricAccent
import com.silverbp.android.ui.theme.SilverBpTheme

private val IconTileSize = 42.dp
private val IconGlyphSize = 22.dp
private val RowPadding = PaddingValues(AppSpacing.itemGap)

/** Tinted leading icon tile shared by the nav / switch rows. */
@Composable
private fun ListRowIcon(icon: ImageVector, iconTint: Color?) {
    val colors = MaterialTheme.colorScheme
    val tint = iconTint ?: colors.primary
    val tile = if (tint == colors.primary) {
        colors.primaryContainer
    } else {
        LocalSilverBpColors.current.metricContainer(tint)
    }
    Box(
        modifier = Modifier
            .size(IconTileSize)
            .background(tile, MaterialTheme.shapes.small),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(IconGlyphSize),
        )
    }
}

/** Title (bodyLarge SemiBold) + optional subtitle (labelMedium onSurfaceVariant). */
@Composable
private fun RowScopeText(title: String, subtitle: String?, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Opens another screen. A trailing chevron distinguishes this from an inline control. */
@Composable
fun NavListRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget)
            .padding(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        if (icon != null) ListRowIcon(icon, iconTint)
        RowScopeText(title = title, subtitle = subtitle, modifier = Modifier.weight(1f))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(IconGlyphSize),
        )
    }
}

/** Tapping anywhere on this row toggles the switch. */
@Composable
fun SwitchListRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget)
            .padding(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        if (icon != null) ListRowIcon(icon, iconTint)
        RowScopeText(title = title, subtitle = subtitle, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            // The row owns toggle semantics.
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }
}

/** Tapping anywhere on this row selects the option. */
@Composable
fun RadioListRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget)
            .padding(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        RadioButton(
            selected = selected,
            // The row owns selection semantics.
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = MaterialTheme.colorScheme.primary,
                unselectedColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }
}

/** Group titles align with the text inset of rows without an icon. */
@Composable
fun SettingsGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    StandardCard(
        modifier = modifier,
        title = title,
        contentPadding = AppSpacing.cardPadding - AppSpacing.itemGap,
        titleStartPadding = AppSpacing.itemGap,
        verticalArrangement = Arrangement.spacedBy(0.dp),
        content = content,
    )
}

/** Thin inset divider between rows inside a [SettingsGroup]. */
@Composable
fun SettingsDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = AppSpacing.itemGap, vertical = AppSpacing.tight),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Preview(name = "ListRow · dark", showBackground = true, backgroundColor = 0xFF12131F)
@Composable
private fun ListRowPreview() {
    SilverBpTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            SettingsGroup(title = "外觀") {
                RadioListRow(title = "跟隨系統", selected = false, onClick = {})
                RadioListRow(title = "淺色", selected = false, onClick = {})
                RadioListRow(title = "深色", selected = true, onClick = {})
            }

            SettingsGroup(title = "整合與安全") {
                SwitchListRow(
                    title = "Health Connect",
                    checked = true,
                    onCheckedChange = {},
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    iconTint = MetricAccent.Glucose,
                )
                SettingsDivider()
                NavListRow(
                    title = "管理成員",
                    subtitle = "新增、編輯或移除家庭成員。",
                    onClick = {},
                    icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    iconTint = MetricAccent.Weight,
                )
            }
        }
    }
}
