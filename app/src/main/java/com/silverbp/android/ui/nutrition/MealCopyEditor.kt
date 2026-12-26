package com.silverbp.android.ui.nutrition

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import com.silverbp.android.R
import com.silverbp.android.nutrition.MealCopyDraft
import com.silverbp.android.nutrition.MealType
import com.silverbp.android.nutrition.isValidNutritionInput
import com.silverbp.android.nutrition.nutritionAmount
import com.silverbp.android.ui.components.CalendarDatePicker
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ColumnScope.MealCopyEditor(draft: MealCopyDraft, busy: Boolean, vm: MealCopyViewModel) {
    Column(
        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        StandardCard(
            title = stringResource(R.string.quick_reference),
            contentPadding = AppSpacing.compactCardPadding,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            MealSummary(draft.original, showMacros = true)
        }
        OutlinedTextField(
            value = draft.description,
            onValueChange = { text -> vm.edit { it.copy(description = text) } },
            label = { Text(stringResource(R.string.nutrition_field_description)) },
            modifier = Modifier.fillMaxWidth(),
        )
        StandardCard(title = stringResource(R.string.quick_portion)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                listOf("0.5", "0.75", "1", "1.25", "1.5", "2").forEach { value ->
                    ExpressiveFilterChip(
                        label = stringResource(R.string.quick_factor, value),
                        selected = draft.multiplierValue == value.toDouble(),
                        onClick = { vm.setMultiplier(value) },
                    )
                }
            }
            NutritionNumberField(
                label = R.string.quick_custom,
                value = draft.multiplier,
                valid = draft.validMultiplier,
                error = R.string.quick_multiplier_error,
                onChange = vm::setMultiplier,
            )
            if (draft.isValid) {
                Text(
                    stringResource(
                        R.string.quick_estimates,
                        nutritionNumber(draft.calories.nutritionAmount()),
                        nutritionNumber(draft.sodiumMg.nutritionAmount()),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                SodiumRange(draft.sodiumMgLow, draft.sodiumMgHigh)
                Text(
                    stringResource(
                        R.string.nutrition_macros_summary,
                        nutritionNumber(draft.proteinG.nutritionAmount()),
                        nutritionNumber(draft.carbsG.nutritionAmount()),
                        nutritionNumber(draft.fatG.nutritionAmount()),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        StandardCard(title = stringResource(R.string.nutrition_meal_label)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                MealType.entries.forEach { type ->
                    ExpressiveFilterChip(
                        label = stringResource(mealTypeLabel(type)),
                        selected = draft.mealType == type,
                        onClick = { vm.edit { it.copy(mealType = type) } },
                    )
                }
            }
            MealDateTime(draft, vm)
        }
        NutritionEdits(draft, vm)
        SaveFavoriteToggle(draft.saveAsFavorite) { checked -> vm.edit { it.copy(saveAsFavorite = checked) } }
    }
    ExpressivePrimaryButton(
        text = stringResource(R.string.quick_save),
        onClick = vm::save,
        enabled = draft.isValid && !busy,
        icon = Icons.Filled.Check,
        fillWidth = true,
        modifier = Modifier.padding(bottom = AppSpacing.itemGap),
    )
}

@Composable
private fun MealDateTime(draft: MealCopyDraft, vm: MealCopyViewModel) {
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val today = vm.today
    val yesterday = today.minusDays(1)
    Text(stringResource(R.string.quick_date_time), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        ExpressiveFilterChip(
            stringResource(R.string.nutrition_today_title), draft.date == today,
            { vm.edit { it.copy(date = today) } },
        )
        ExpressiveFilterChip(
            stringResource(R.string.combined_history_yesterday), draft.date == yesterday,
            { vm.edit { it.copy(date = yesterday) } },
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        TextButton(onClick = { pickDate = true }) {
            Icon(Icons.Filled.CalendarMonth, null)
            Text(
                DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(draft.date),
                modifier = Modifier.padding(start = AppSpacing.itemGap),
            )
        }
        TextButton(onClick = { pickTime = true }) {
            Icon(Icons.Filled.Schedule, null)
            Text(
                DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(draft.time),
                modifier = Modifier.padding(start = AppSpacing.itemGap),
            )
        }
    }
    if (pickDate) {
        CalendarDatePicker(draft.date, onDismiss = { pickDate = false }) { date ->
            vm.edit { it.copy(date = date) }
            pickDate = false
        }
    }
    if (pickTime) {
        val time = rememberTimePickerState(draft.time.hour, draft.time.minute, is24Hour = true)
        Dialog(onDismissRequest = { pickTime = false }) {
            StandardCard(contentPadding = AppSpacing.itemGap) {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TimePicker(state = time)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { pickTime = false }) { Text(stringResource(R.string.cancel)) }
                        TextButton(onClick = {
                            vm.edit { it.copy(time = LocalTime.of(time.hour, time.minute)) }
                            pickTime = false
                        }) { Text(stringResource(R.string.confirm)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NutritionEdits(draft: MealCopyDraft, vm: MealCopyViewModel) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    StandardCard(contentPadding = AppSpacing.compactCardPadding) {
        TextButton(modifier = Modifier.fillMaxWidth(), onClick = { expanded = !expanded }) {
            Text(stringResource(R.string.quick_adjust_estimates), modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
        }
        if (expanded || (!draft.isValid && draft.validMultiplier)) {
            Text(stringResource(R.string.quick_blank_hint), style = MaterialTheme.typography.bodyMedium)
            NutritionNumberField(R.string.nutrition_calories_label, draft.calories) { text ->
                vm.edit { it.copy(caloriesInput = text) }
            }
            NutritionNumberField(R.string.nutrition_sodium_mg_label, draft.sodiumMg) { text ->
                vm.edit { it.copy(sodiumMgInput = text) }
            }
            NutritionNumberField(R.string.nutrition_protein_label, draft.proteinG) { text ->
                vm.edit { it.copy(proteinGInput = text) }
            }
            NutritionNumberField(R.string.nutrition_carbs_label, draft.carbsG) { text ->
                vm.edit { it.copy(carbsGInput = text) }
            }
            NutritionNumberField(R.string.nutrition_fat_label, draft.fatG) { text ->
                vm.edit { it.copy(fatGInput = text) }
            }
            OutlinedTextField(
                value = draft.note,
                onValueChange = { text -> vm.edit { it.copy(note = text) } },
                label = { Text(stringResource(R.string.nutrition_note_label)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
        }
    }
}

@Composable
internal fun NutritionNumberField(
    @StringRes label: Int,
    value: String,
    valid: Boolean = isValidNutritionInput(value),
    @StringRes error: Int = R.string.quick_amount_error,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        placeholder = if (label == R.string.quick_custom) null else { { Text(stringResource(R.string.quick_unknown)) } },
        isError = !valid,
        supportingText = if (valid) null else { { Text(stringResource(error)) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun SaveFavoriteToggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(stringResource(R.string.quick_save_favorite), style = MaterialTheme.typography.bodyLarge)
    }
}
