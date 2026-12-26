package com.silverbp.android.ui.nutrition

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.nutrition.MealTemplate
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class MealTab { Favorites, Yesterday, Recent }

@Composable
internal fun QuickMealSheet(
    state: MealCopyUiState,
    favorites: List<MealTemplate>,
    vm: MealCopyViewModel,
) {
    var tab by rememberSaveable { mutableStateOf(MealTab.Favorites) }
    var query by remember { mutableStateOf("") }
    var allDates by rememberSaveable { mutableStateOf(false) }
    val draft = state.draft
    ModalBottomSheet(
        onDismissRequest = vm::dismiss,
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || !vm.state.value.busy },
        ),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.94f).imePadding()
                .padding(horizontal = AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (draft != null) {
                    IconButton(onClick = vm::browse, enabled = !state.busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.quick_back))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(if (draft == null) R.string.quick_meal_title else R.string.quick_edit_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (draft != null) {
                        val locale = LocalConfiguration.current.locales[0]
                        val formatter = remember(locale) {
                            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale)
                        }
                        Text(
                            stringResource(
                                R.string.quick_meal_when, stringResource(mealTypeLabel(draft.mealType)),
                                formatter.format(draft.date.atTime(draft.time)),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                IconButton(onClick = vm::dismiss, enabled = !state.busy) {
                    Icon(Icons.Filled.Close, stringResource(R.string.action_close))
                }
            }
            state.notice?.let {
                Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (draft != null) {
                MealCopyEditor(draft, state.busy, vm)
            } else {
                val history = if (tab == MealTab.Favorites) null else {
                    vm.history.collectAsStateWithLifecycle(initialValue = null).value
                }
                val logs = when {
                    tab == MealTab.Yesterday -> history?.yesterday
                    allDates -> history?.all
                    else -> history?.recent
                }
                val filtered = remember(logs, query, tab) {
                    val text = query.trim()
                    if (tab != MealTab.Recent || text.isEmpty()) logs else logs?.filter { meal ->
                        meal.description.contains(text, ignoreCase = true) ||
                            meal.items.any { it.name.contains(text, ignoreCase = true) }
                    }
                }
                key(tab) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
                    ) {
                        item {
                            SegmentedControl(
                                options = listOf(
                                    stringResource(R.string.quick_favorites),
                                    stringResource(R.string.quick_yesterday),
                                    stringResource(R.string.quick_recent),
                                ),
                                selectedIndex = tab.ordinal,
                                onSelect = { tab = MealTab.entries[it] },
                            )
                        }
                        if (tab == MealTab.Recent) {
                            item {
                                OutlinedTextField(
                                    value = query,
                                    onValueChange = { query = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.quick_search)) },
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                                    ExpressiveFilterChip(
                                        stringResource(R.string.quick_last_month), !allDates, { allDates = false },
                                    )
                                    ExpressiveFilterChip(
                                        stringResource(R.string.quick_all_dates), allDates, { allDates = true },
                                    )
                                }
                            }
                        }
                        when {
                            tab == MealTab.Favorites -> {
                                if (favorites.isEmpty()) item { Text(stringResource(R.string.quick_favorites_empty)) }
                                items(favorites, key = { it.id }) { template ->
                                    FavoriteCard(template, vm, enabled = !state.busy)
                                }
                            }
                            filtered == null -> item { CircularProgressIndicator() }
                            filtered.isEmpty() -> item {
                                Text(stringResource(
                                    if (tab == MealTab.Yesterday) R.string.quick_yesterday_empty
                                    else R.string.quick_recent_empty,
                                ))
                            }
                            else -> items(filtered, key = { it.id }) { log ->
                                StandardCard(contentPadding = AppSpacing.compactCardPadding) {
                                    MealSummary(log)
                                    MealActions(log, favorites, vm, enabled = !state.busy, copyToday = true)
                                }
                            }
                        }
                        item { Spacer(Modifier.size(AppSpacing.screenV)) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MealActions(
    log: FoodLog,
    favorites: List<MealTemplate>,
    vm: MealCopyViewModel,
    enabled: Boolean,
    copyToday: Boolean = false,
) {
    val favorite = favorites.firstOrNull { it.sourceMealId == log.id.toString() }
    var confirmRemoval by remember(log.id) { mutableStateOf(false) }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap, Alignment.End),
    ) {
        TextButton(onClick = { vm.copyMeal(log) }, enabled = enabled) {
            Icon(Icons.Filled.ContentCopy, null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(AppSpacing.itemGap))
            Text(stringResource(if (copyToday) R.string.quick_copy_today else R.string.quick_copy))
        }
        TextButton(
            onClick = { if (favorite == null) vm.addFavorite(log) else confirmRemoval = true },
            enabled = enabled,
        ) {
            Icon(if (favorite == null) Icons.Outlined.StarBorder else Icons.Filled.Star, null)
            Spacer(Modifier.size(AppSpacing.itemGap))
            Text(stringResource(if (favorite == null) R.string.quick_favorite else R.string.quick_unfavorite))
        }
    }
    if (confirmRemoval && favorite != null) {
        RemoveFavoriteDialog(onDismiss = { confirmRemoval = false }, onRemove = { vm.removeFavorite(favorite.id) })
    }
}

@Composable
private fun FavoriteCard(template: MealTemplate, vm: MealCopyViewModel, enabled: Boolean) {
    var rename by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    StandardCard(contentPadding = AppSpacing.compactCardPadding) {
        Text(
            template.name.ifBlank { stringResource(mealTypeLabel(template.mealType)) },
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(
                R.string.quick_estimates,
                nutritionNumber(template.calories),
                nutritionNumber(template.sodiumMg),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            ExpressiveSecondaryButton(stringResource(R.string.quick_log), { vm.useFavorite(template) }, enabled = enabled)
            TextButton(onClick = { rename = true }, enabled = enabled) { Text(stringResource(R.string.quick_rename)) }
            TextButton(onClick = { remove = true }, enabled = enabled) { Text(stringResource(R.string.action_delete)) }
        }
    }
    if (rename) {
        var name by remember { mutableStateOf(template.name) }
        AlertDialog(
            onDismissRequest = { rename = false },
            title = { Text(stringResource(R.string.quick_rename)) },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.quick_name)) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { vm.renameFavorite(template.id, name); rename = false },
                    enabled = name.isNotBlank(),
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { rename = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (remove) {
        RemoveFavoriteDialog(onDismiss = { remove = false }, onRemove = { vm.removeFavorite(template.id) })
    }
}

@Composable
private fun RemoveFavoriteDialog(onDismiss: () -> Unit, onRemove: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.quick_delete_title)) },
        text = { Text(stringResource(R.string.quick_delete_body)) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onRemove() }) {
                Text(stringResource(R.string.quick_unfavorite), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun MealSummary(log: FoodLog, showMacros: Boolean = false) {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale).withZone(ZoneId.systemDefault())
    }
    val type = stringResource(mealTypeLabel(log.mealType))
    Text(log.description.ifBlank { type }, style = MaterialTheme.typography.titleMedium)
    Text(
        stringResource(R.string.quick_meal_when, type, formatter.format(log.timestamp)),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        stringResource(R.string.quick_estimates, nutritionNumber(log.calories), nutritionNumber(log.sodiumMg)),
        style = MaterialTheme.typography.bodyMedium,
    )
    if (showMacros) {
        SodiumRange(log.sodiumMgLow, log.sodiumMgHigh)
        Text(
            stringResource(
                R.string.nutrition_macros_summary,
                nutritionNumber(log.proteinG), nutritionNumber(log.carbsG), nutritionNumber(log.fatG),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun SodiumRange(low: Double?, high: Double?) {
    if (low == null && high == null) return
    Text(
        stringResource(R.string.nutrition_sodium_range, nutritionNumber(low), nutritionNumber(high)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun nutritionNumber(value: Double?): String {
    if (value == null) return stringResource(R.string.quick_dash)
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) {
        NumberFormat.getNumberInstance(locale).apply {
            isGroupingUsed = false
            maximumFractionDigits = 2
        }
    }
    return format.format(value)
}
