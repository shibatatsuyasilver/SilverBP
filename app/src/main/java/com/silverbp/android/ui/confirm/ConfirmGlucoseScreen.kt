package com.silverbp.android.ui.confirm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.GlucoseCategory
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.HeroStatusPill
import com.silverbp.android.ui.components.MetricValue
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.glucoseCategoryLabel
import com.silverbp.android.ui.components.glucoseColorFor
import com.silverbp.android.ui.components.statusFor
import com.silverbp.android.ui.paywall.GateReason
import com.silverbp.android.ui.paywall.LocalPaywallController
import com.silverbp.android.ui.theme.AppSpacing
import java.util.UUID

/**
 * Editable confirm form for a glucose reading — the glucose analogue of
 * [ConfirmReadingScreen]. Value (with mg/dL ↔ mmol/L toggle honouring the unit
 * the draft was created in), measure-context picker, date/time, member
 * attribution, note. On a hypoglycaemic save it surfaces the low-glucose warning
 * dialog before returning; the free-10 gate opens the paywall via
 * [LocalPaywallController].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmGlucoseScreen(
    readingIdArg: String?,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
    vm: ConfirmGlucoseViewModel = viewModel(),
    backfill: MeasurementBackfill? = null,
) {
    LaunchedEffect(readingIdArg, backfill) { vm.initWith(readingIdArg, backfill) }
    val draft by vm.draft.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val saveError by vm.saveError.collectAsStateWithLifecycle()
    val activeMembers by vm.activeMembers.collectAsStateWithLifecycle()
    val liveCategory by vm.liveCategory.collectAsStateWithLifecycle()
    val lowWarning by vm.lowWarning.collectAsStateWithLifecycle()
    val needsUnitConfirmation by vm.needsUnitConfirmation.collectAsStateWithLifecycle()
    val gateRequested by vm.gateRequested.collectAsStateWithLifecycle()

    val paywall = LocalPaywallController.current
    // Free-10 gate fired → open the paywall (graceful preview, not a hard gate).
    LaunchedEffect(gateRequested) {
        if (gateRequested > 0) paywall.show(GateReason.GlucoseLimit)
    }

    val isEditing = remember(readingIdArg) {
        readingIdArg != null && readingIdArg != "new" && readingIdArg != "draft" &&
            runCatching { UUID.fromString(readingIdArg) }.isSuccess
    }
    val titleText = stringResource(
        if (isEditing) R.string.glucose_confirm_title_edit else R.string.glucose_confirm_title,
    )
    var showDeleteDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            AppTopBar(
                title = titleText,
                navigationIcon = {
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                },
                actions = {
                    if (isEditing) {
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.glucose_delete),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    TextButton(
                        enabled = draft.isValid && !saving && !needsUnitConfirmation,
                        onClick = { vm.save(onSaved) },
                    ) {
                        Text(stringResource(R.string.glucose_save), fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            saveError?.let { msg ->
                Text(
                    msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            GlucoseValueHero(
                valueText = draft.valueText,
                unit = draft.displayUnit,
                category = liveCategory,
            )

            // #16 — unit ambiguity gate: the meter didn't clearly show a unit (or the
            // read confidence was low), so the parser inferred/defaulted it. Make the
            // senior user explicitly confirm mg/dL vs mmol/L — a wrong unit is an ~18×
            // error — before Save re-enables.
            if (needsUnitConfirmation) {
                UnitConfirmWarning(
                    unit = draft.displayUnit,
                    onConfirm = { vm.confirmUnit() },
                )
            }

            StandardCard(verticalArrangement = Arrangement.Top) {
                ValueRow(
                    valueText = draft.valueText,
                    category = liveCategory,
                    onChange = { v -> vm.update { it.copy(valueText = v) } },
                )
                HorizontalDivider()
                UnitToggleRow(
                    label = stringResource(R.string.glucose_unit_label),
                    options = listOf(
                        GlucoseUnit.Mgdl to stringResource(R.string.glucose_unit_mgdl),
                        GlucoseUnit.Mmol to stringResource(R.string.glucose_unit_mmol),
                    ),
                    unit = draft.displayUnit,
                    onSelect = { vm.setUnit(it) },
                )
                HorizontalDivider()
                TimestampRow(
                    saveLabel = stringResource(R.string.glucose_save),
                    timestamp = draft.timestamp,
                    onSetTimestamp = { newTs -> vm.update { it.copy(timestamp = newTs) } },
                )
            }

            StandardCard(title = stringResource(R.string.context_label)) {
                ContextPicker(
                    selected = draft.measureContext,
                    onSelect = { v -> vm.update { it.copy(measureContext = v) } },
                )
            }

            // Attribution row — reassign THIS reading before saving (does not change
            // the global member selection). Hidden for single-member installs.
            if (activeMembers.size > 1) {
                StandardCard(title = stringResource(R.string.member_reading_owner_label)) {
                    MemberAttributionRow(
                        members = activeMembers,
                        selectedId = draft.memberId,
                        onSelect = { id -> vm.update { it.copy(memberId = id) } },
                    )
                }
            }

            StandardCard(title = stringResource(R.string.glucose_note)) {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.small,
                    value = draft.note,
                    onValueChange = { v -> vm.update { it.copy(note = v) } },
                    placeholder = { Text(stringResource(R.string.glucose_note_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                )
            }

            // Medical disclaimer (same posture as the BP flow — not a medical device).
            Text(
                stringResource(R.string.glucose_disclaimer),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Prominent primary save — the Expressive CTA that mirrors the
            // TopAppBar save action (same vm.save call), giving the senior user a
            // big, obvious confirmation target at the end of the form.
            ExpressivePrimaryButton(
                text = stringResource(R.string.glucose_save),
                onClick = { vm.save(onSaved) },
                enabled = draft.isValid && !saving && !needsUnitConfirmation,
                icon = Icons.Filled.Check,
                fillWidth = true,
            )

            Spacer(Modifier.size(AppSpacing.itemGap))
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.glucose_delete_confirm_title)) },
            text = { Text(stringResource(R.string.glucose_delete_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    vm.delete(onSaved)
                }) {
                    Text(stringResource(R.string.glucose_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    // Low-glucose on-save warning — the acute case (roadmap §4-1). The reading is
    // already saved; acknowledging returns to the previous screen.
    lowWarning?.let {
        AlertDialog(
            onDismissRequest = { vm.clearLowWarning(); onSaved() },
            title = { Text(stringResource(R.string.glucose_low_warning_title)) },
            text = { Text(stringResource(R.string.glucose_low_warning_body)) },
            confirmButton = {
                TextButton(onClick = { vm.clearLowWarning(); onSaved() }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }
}

/** Summarizes the editable draft and reflects changes to the value, unit and context. */
@Composable
private fun GlucoseValueHero(
    valueText: String,
    unit: GlucoseUnit,
    category: GlucoseCategory?,
) {
    val unitLabel = stringResource(
        when (unit) {
            GlucoseUnit.Mgdl -> R.string.glucose_unit_mgdl
            GlucoseUnit.Mmol -> R.string.glucose_unit_mmol
        },
    )
    HeroCard {
        HeroLabel(
            text = stringResource(R.string.glucose_value_label),
            icon = Icons.Filled.WaterDrop,
            trailing = category?.let {
                {
                    HeroStatusPill(
                        text = glucoseCategoryLabel(it),
                        status = statusFor(it),
                    )
                }
            },
        )
        MetricValue(valueText.ifBlank { "—" }, unitLabel)
    }
}

/**
 * #16 — ambiguity warning shown when the captured unit was inferred/defaulted or the
 * read confidence was low. Spells out the unit currently assumed and offers an explicit
 * "this is correct" acknowledgement; switching the unit below also clears the gate.
 */
@Composable
private fun UnitConfirmWarning(unit: GlucoseUnit, onConfirm: () -> Unit) {
    val unitLabel = stringResource(
        when (unit) {
            GlucoseUnit.Mgdl -> R.string.glucose_unit_mgdl
            GlucoseUnit.Mmol -> R.string.glucose_unit_mmol
        },
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.glucose_unit_confirm_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Text(
            stringResource(R.string.glucose_unit_confirm_body, unitLabel),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onConfirm) {
                Text(
                    stringResource(R.string.glucose_unit_confirm_action, unitLabel),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ValueRow(
    valueText: String,
    category: GlucoseCategory?,
    onChange: (String) -> Unit,
) {
    val label = stringResource(R.string.glucose_value_label)
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        Column(modifier = Modifier.padding(end = AppSpacing.itemGap)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            category?.let {
                ReadingStatusLabel(text = glucoseCategoryLabel(it), status = statusFor(it), pill = true)
            }
        }
        OutlinedTextField(
            value = valueText,
            onValueChange = { v ->
                // mg/dL is integer; mmol/L allows one decimal — keep digits + a dot.
                val cleaned = v.filter { it.isDigit() || it == '.' }.take(6)
                onChange(cleaned)
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            shape = MaterialTheme.shapes.small,
            textStyle = MaterialTheme.typography.headlineMedium.copy(
                textAlign = TextAlign.End,
                fontWeight = FontWeight.SemiBold,
                color = category?.let { glucoseColorFor(it) } ?: MaterialTheme.colorScheme.onSurface,
            ),
            modifier = Modifier.width(128.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
                .heightIn(min = AppSpacing.buttonHeight)
                .semantics { contentDescription = label },
        )
    }
}

@Composable
private fun ContextPicker(selected: MeasureContext, onSelect: (MeasureContext) -> Unit) {
    val options = listOf(
        MeasureContext.Fasting to stringResource(R.string.context_fasting),
        MeasureContext.BeforeMeal to stringResource(R.string.context_before_meal),
        MeasureContext.AfterMeal to stringResource(R.string.context_after_meal),
        MeasureContext.Bedtime to stringResource(R.string.context_bedtime),
        MeasureContext.Random to stringResource(R.string.context_random),
    )
    SegmentedControl(
        options = options.map { it.second },
        selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0),
        onSelect = { idx -> onSelect(options[idx].first) },
    )
}
