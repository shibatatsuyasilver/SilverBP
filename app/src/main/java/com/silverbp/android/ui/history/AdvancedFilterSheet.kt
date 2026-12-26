package com.silverbp.android.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import com.silverbp.android.R
import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.search.ReadingCriteria
import com.silverbp.android.core.search.ReadingSearchValidator
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.core.search.ValueRange
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.glucoseUnitLabel
import com.silverbp.android.ui.components.measureContextLabel
import com.silverbp.android.ui.theme.AppSpacing
import java.math.MathContext

/** Edits stay in the sheet until Apply. Hidden fields neither block Apply nor affect the query. */
@Composable
internal fun AdvancedFilterSheet(
    criteria: ReadingCriteria,
    glucoseUnit: GlucoseUnit,
    weightUnit: WeightUnit,
    onApply: (ReadingCriteria) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(criteria) { mutableStateOf(criteria) }
    val systolic = remember(criteria) { RangeInput(criteria.systolic, wholeNumbers = true) }
    val diastolic = remember(criteria) { RangeInput(criteria.diastolic, wholeNumbers = true) }
    val pulse = remember(criteria) { RangeInput(criteria.pulse, wholeNumbers = true) }
    val glucose = remember(criteria, glucoseUnit) {
        RangeInput(criteria.glucoseMgdl, display = { glucoseUnit.display(it) }) {
            GlucoseReading.mgdlFrom(it, glucoseUnit)
        }
    }
    val weight = remember(criteria, weightUnit) {
        RangeInput(criteria.weightKg, display = { weightUnit.display(it) }) {
            WeightReading.kgFrom(it, weightUnit)
        }
    }
    val showBp = ReadingType.Bp in draft.types
    val showGlucose = ReadingType.Glucose in draft.types
    val showWeight = ReadingType.Weight in draft.types
    val valid = draft.types.isNotEmpty() &&
        (!showBp || (systolic.value != null && diastolic.value != null && pulse.value != null)) &&
        (!showGlucose || glucose.value != null) && (!showWeight || weight.value != null)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        shape = MaterialTheme.shapes.extraLarge,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = AppSpacing.screenH)) {
            Column(
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            ) {
                Text(stringResource(R.string.history_search_advanced), style = MaterialTheme.typography.titleLarge)
                Choices(
                    stringResource(R.string.history_search_types), ReadingType.entries,
                    draft.types, { it.label() },
                ) { draft = draft.copy(types = draft.types.toggled(it)) }
                if (draft.types.isEmpty()) {
                    Text(stringResource(R.string.history_search_select_type), color = MaterialTheme.colorScheme.error)
                } else if (draft.types.size > 1) {
                    Text(
                        stringResource(R.string.history_search_scope),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (showBp) {
                    StandardCard(verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
                        Text(ReadingType.Bp.label(), style = MaterialTheme.typography.titleLarge)
                        Choices(
                            stringResource(R.string.confirm_reading_tag_arm), Arm.entries,
                            draft.arms, { it.label() },
                        ) { draft = draft.copy(arms = draft.arms.toggled(it)) }
                        Choices(
                            stringResource(R.string.confirm_reading_tag_posture), Posture.entries,
                            draft.postures, { it.label() },
                        ) { draft = draft.copy(postures = draft.postures.toggled(it)) }
                        Choices(
                            stringResource(R.string.history_search_medication_timing), listOf(null, true, false),
                            setOf(draft.beforeMedication), { medicationLabel(it) },
                        ) { draft = draft.copy(beforeMedication = it) }
                        Choices(
                            stringResource(R.string.irregular_heartbeat), listOf(null, true, false),
                            setOf(draft.irregularHeartbeat), { heartbeatLabel(it) },
                        ) { draft = draft.copy(irregularHeartbeat = it) }
                        RangeFields(systolic, stringResource(R.string.systolic_full), stringResource(R.string.mmhg))
                        RangeFields(diastolic, stringResource(R.string.diastolic_full), stringResource(R.string.mmhg))
                        RangeFields(pulse, stringResource(R.string.pulse), stringResource(R.string.bpm))
                    }
                }
                if (showGlucose) {
                    StandardCard(verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
                        Choices(
                            "${ReadingType.Glucose.label()} · ${stringResource(R.string.context_label)}",
                            MeasureContext.entries, draft.glucoseContexts, { measureContextLabel(it) },
                        ) { draft = draft.copy(glucoseContexts = draft.glucoseContexts.toggled(it)) }
                        RangeFields(glucose, ReadingType.Glucose.label(), glucoseUnitLabel(glucoseUnit))
                    }
                }
                if (showWeight) {
                    StandardCard(verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
                        RangeFields(weight, ReadingType.Weight.label(), weightUnit.label())
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.itemGap),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).heightIn(min = AppSpacing.touchTarget),
                ) { Text(stringResource(R.string.cancel)) }
                Button(
                    onClick = {
                        onApply(
                            draft.copy(
                                systolic = systolic.value ?: ValueRange(),
                                diastolic = diastolic.value ?: ValueRange(),
                                pulse = pulse.value ?: ValueRange(),
                                glucoseMgdl = glucose.value ?: ValueRange(),
                                weightKg = weight.value ?: ValueRange(),
                            ).normalized(),
                        )
                    },
                    enabled = valid,
                    modifier = Modifier.weight(1f).heightIn(min = AppSpacing.buttonHeight),
                ) { Text(stringResource(R.string.history_search_apply)) }
            }
        }
    }
}

private fun <T> Set<T>.toggled(item: T) = if (item in this) this - item else this + item

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(
    title: String,
    options: List<T>,
    selected: Set<T>,
    label: @Composable (T) -> String,
    onClick: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            for (option in options) {
                ExpressiveFilterChip(
                    label = label(option),
                    selected = option in selected,
                    onClick = { onClick(option) },
                )
            }
        }
    }
}

/** Keep unchanged bounds exact, even when editing the other end in a different display unit. */
private class RangeInput(
    initial: ValueRange,
    val wholeNumbers: Boolean = false,
    display: (Double) -> Double = { it },
    convert: (Double) -> Double = { it },
) {
    private val initialMin = initial.min?.let(display)?.formatted().orEmpty()
    private val initialMax = initial.max?.let(display)?.formatted().orEmpty()
    private val originalBounds = mapOf(
        initialMin.toDoubleOrNull() to initial.min,
        initialMax.toDoubleOrNull() to initial.max,
    )
    var min by mutableStateOf(initialMin)
    var max by mutableStateOf(initialMax)
    val value by derivedStateOf {
        if (min == initialMin && max == initialMax) initial
        else ReadingSearchValidator.parseRange(min, max, wholeNumbers) { originalBounds[it] ?: convert(it) }
    }
}

@Composable
private fun RangeFields(input: RangeInput, name: String, unit: String) {
    val title = "$name ($unit)"
    val invalid = input.value == null
    val keyboard = if (input.wholeNumbers) KeyboardType.Number else KeyboardType.Decimal
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
            for (minimum in listOf(true, false)) {
                val label = stringResource(if (minimum) R.string.history_search_min else R.string.history_search_max)
                OutlinedTextField(
                    value = if (minimum) input.min else input.max,
                    onValueChange = { if (minimum) input.min = it else input.max = it },
                    label = { Text(label) },
                    shape = MaterialTheme.shapes.small,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    singleLine = true,
                    isError = invalid,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                    modifier = Modifier.weight(1f).semantics { contentDescription = "$title $label" },
                )
            }
        }
        if (invalid) {
            Text(
                stringResource(
                    if (input.wholeNumbers) R.string.history_search_invalid_integer_range
                    else R.string.history_search_invalid_range,
                ),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
internal fun ReadingType.label(): String = stringResource(
    when (this) {
        ReadingType.Bp -> R.string.measure_bp
        ReadingType.Glucose -> R.string.measure_glucose
        ReadingType.Weight -> R.string.measure_weight
    },
)

@Composable
internal fun Arm.label(): String = stringResource(if (this == Arm.Left) R.string.arm_left else R.string.arm_right)

@Composable
internal fun Posture.label(): String = stringResource(
    when (this) {
        Posture.Sitting -> R.string.posture_sitting
        Posture.Supine -> R.string.posture_supine
        Posture.Standing -> R.string.posture_standing
    },
)

@Composable
internal fun medicationLabel(before: Boolean?): String = stringResource(
    when (before) {
        true -> R.string.before_medication
        false -> R.string.history_search_after_medication
        null -> R.string.history_search_any
    },
)

@Composable
private fun heartbeatLabel(flagged: Boolean?): String = stringResource(
    when (flagged) {
        true -> R.string.history_search_flagged
        false -> R.string.history_search_unflagged
        null -> R.string.history_search_any
    },
)

@Composable
internal fun WeightUnit.label(): String =
    stringResource(if (this == WeightUnit.Kg) R.string.weight_unit_kg else R.string.weight_unit_lb)

private fun WeightUnit.display(kg: Double) = if (this == WeightUnit.Kg) kg else WeightUnit.kgToLb(kg)
private fun GlucoseUnit.display(mgdl: Double) = if (this == GlucoseUnit.Mgdl) mgdl else GlucoseUnit.mgdlToMmol(mgdl)

// Avoid exposing conversion noise (e.g. 5.1000000000000005) in the summary or input fields.
private fun Double.formatted() =
    if (isFinite()) toBigDecimal(MathContext(12)).stripTrailingZeros().toPlainString() else toString()

private fun ValueRange.label(name: String, unit: String, display: (Double) -> Double = { it }): String {
    val low = min?.let(display)?.formatted()
    val high = max?.let(display)?.formatted()
    val bounds = when {
        low == null -> "≤ $high"
        high == null -> "≥ $low"
        else -> "$low–$high"
    }
    return "$name $bounds $unit"
}

/** One label per active condition group, including a single label for multi-selected alternatives. */
@Composable
internal fun ReadingCriteria.summaryLabels(glucoseUnit: GlucoseUnit, weightUnit: WeightUnit): List<String> {
    val labels = mutableListOf<String>()
    if (arms.isNotEmpty()) labels += arms.map { it.label() }.joinToString(" / ")
    if (postures.isNotEmpty()) labels += postures.map { it.label() }.joinToString(" / ")
    if (beforeMedication != null) labels += medicationLabel(beforeMedication)
    if (irregularHeartbeat != null) {
        labels += "${stringResource(R.string.irregular_heartbeat)} · ${heartbeatLabel(irregularHeartbeat)}"
    }
    if (glucoseContexts.isNotEmpty()) labels += glucoseContexts.map { measureContextLabel(it) }.joinToString(" / ")
    if (systolic.isActive) labels += systolic.label(stringResource(R.string.systolic_full), stringResource(R.string.mmhg))
    if (diastolic.isActive) labels += diastolic.label(stringResource(R.string.diastolic_full), stringResource(R.string.mmhg))
    if (pulse.isActive) labels += pulse.label(stringResource(R.string.pulse), stringResource(R.string.bpm))
    if (glucoseMgdl.isActive) {
        labels += glucoseMgdl.label(ReadingType.Glucose.label(), glucoseUnitLabel(glucoseUnit)) { glucoseUnit.display(it) }
    }
    if (weightKg.isActive) labels += weightKg.label(ReadingType.Weight.label(), weightUnit.label()) { weightUnit.display(it) }
    return labels
}
