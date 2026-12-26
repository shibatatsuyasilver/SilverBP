package com.silverbp.android.ui.member

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.Member
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.GuidelineStandard
import com.silverbp.android.ui.components.HeightPickerField
import com.silverbp.android.ui.components.RadioListRow
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.SwitchListRow
import com.silverbp.android.ui.components.WeightPickerField
import com.silverbp.android.ui.components.YearPickerField
import com.silverbp.android.ui.settings.GuidelineOptions
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.launch

/**
 * Add/edit a family member. Modal bottom sheet shown over
 * [MemberManagementScreen]. [member] null → add mode (a fresh non-owner row);
 * non-null → edit mode (the owner is editable too, but its owner flag and
 * archive state aren't touched here). Persists via [com.silverbp.android.core.member.MemberRepository]
 * from [ServiceLocator] — no ViewModel, matching MedicationEditScreen's idiom.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MemberEditorSheet(
    member: Member?,
    sheetState: SheetState,
    onDismiss: () -> Unit,
) {
    val repo = remember { ServiceLocator.memberRepository }
    val scope = rememberCoroutineScope()

    // App-wide display unit for body weight (kg | lb). Target weight is entered
    // and shown in this unit but stored canonically in kg on the Member.
    val settings by ServiceLocator.userSettings.flow.collectAsState(initial = null)
    val weightUnit = WeightUnit.fromRaw(settings?.weightUnit ?: WeightUnit.Kg.raw)

    // Editor-local state seeded once from the member argument. The sheet is
    // recreated per add/edit invocation (keyed by the caller), so a plain
    // remember is enough — no SavedStateHandle needed for a transient sheet.
    var displayName by remember { mutableStateOf(member?.displayName ?: "") }
    // Birth year / height / target weight are picked from range-constrained wheels;
    // null = not set. Target weight stores canonical kg (unit handled by the wheel).
    var birthYear by remember { mutableStateOf(member?.birthYear) }
    var heightCm by remember { mutableStateOf(member?.heightCm) }
    var targetWeightKg by remember { mutableStateOf(member?.targetWeightKg) }
    // Biological sex: "M" | "F" | "Other" | null (none selected).
    var biologicalSex by remember { mutableStateOf(member?.biologicalSex) }
    var hasDiabetes by remember { mutableStateOf(member?.hasDiabetes ?: false) }
    var hasCKD by remember { mutableStateOf(member?.hasCKD ?: false) }
    var hasASCVD by remember { mutableStateOf(member?.hasASCVD ?: false) }
    var guideline by remember {
        mutableStateOf(member?.guideline ?: HypertensionGuideline.Taiwan2022)
    }
    var colorIndex by remember { mutableStateOf(member?.colorIndex ?: 0) }
    var saving by remember { mutableStateOf(false) }

    // The wheel pickers can only yield in-range values (or null when cleared), so
    // there is nothing to validate; save is gated only on the in-flight save.
    // A blank name is only allowed for the owner (rendered as the localized "Me");
    // new members and other non-owners must enter a name.
    val canSave = !saving && (member?.isOwner == true || displayName.isNotBlank())

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = AppSpacing.screenH)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            Text(
                stringResource(
                    when {
                        member == null -> R.string.member_add        // add a family member
                        member.isOwner -> R.string.member_edit_self  // owner editing themselves
                        else -> R.string.member_edit                 // edit a family member
                    },
                ),
                style = MaterialTheme.typography.headlineSmall,
            )

            StandardCard {
                // Name (empty allowed: owner falls back to localized "Me").
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text(stringResource(R.string.member_name_label)) },
                    placeholder = { Text(stringResource(R.string.member_name_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                // Identity colour (0..7 fixed palette swatches).
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.member_color),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    ) {
                        MemberPalette.colors.forEachIndexed { index, color ->
                            val selected = index == colorIndex
                            // selectable gives TalkBack the radio role + selected state;
                            // contentDescription names each swatch so all 8 are announced.
                            val swatchCd = stringResource(R.string.member_color_swatch, index + 1)
                            Box(
                                modifier = Modifier
                                    .size(AppSpacing.touchTarget)
                                    .background(color, CircleShape)
                                    .then(
                                        if (selected) {
                                            Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                        } else Modifier
                                    )
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = { colorIndex = index },
                                    )
                                    .semantics { contentDescription = swatchCd },
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = MemberPalette.onColor,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            StandardCard(title = stringResource(R.string.weight_profile_title)) {
                // Birth year (optional). Wheel picker 1900..now; Clear restores "not set".
                YearPickerField(
                    value = birthYear,
                    onChange = { birthYear = it },
                    label = stringResource(R.string.member_birth_year),
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    stringResource(R.string.weight_profile_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // Height in cm (optional). Wheel picker 50..250 cm; Clear restores "not set".
                HeightPickerField(
                    value = heightCm,
                    onChange = { heightCm = it },
                    label = stringResource(R.string.weight_height_label),
                    modifier = Modifier.fillMaxWidth(),
                )

                // Biological sex (optional): M / F / Other. Tapping the selected
                // option again clears it back to "none" so the field stays nullable.
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.weight_sex_label),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    val sexOptions = listOf(
                        "M" to R.string.weight_sex_male,
                        "F" to R.string.weight_sex_female,
                        "Other" to R.string.weight_sex_other,
                    )
                    sexOptions.forEach { (raw, labelRes) ->
                        val selected = biologicalSex == raw
                        RadioListRow(
                            title = stringResource(labelRes),
                            selected = selected,
                            onClick = { biologicalSex = if (selected) null else raw },
                        )
                    }
                }

                // Target weight (optional), wheel in the app-wide display unit; stores
                // canonical kg. Clear restores "not set".
                WeightPickerField(
                    valueKg = targetWeightKg,
                    unit = weightUnit,
                    onChange = { targetWeightKg = it },
                    label = stringResource(R.string.weight_target_weight_label),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            StandardCard(title = stringResource(R.string.member_guideline)) {
                GuidelineOptions(GuidelineStandard.of(guideline)) { guideline = it.representative }
                SwitchListRow(
                    title = stringResource(R.string.member_has_diabetes),
                    checked = hasDiabetes,
                    onCheckedChange = { hasDiabetes = it },
                )
                SwitchListRow(
                    title = stringResource(R.string.member_has_ckd),
                    checked = hasCKD,
                    onCheckedChange = { hasCKD = it },
                )
                SwitchListRow(
                    title = stringResource(R.string.member_has_ascvd),
                    checked = hasASCVD,
                    onCheckedChange = { hasASCVD = it },
                )
            }

            ExpressivePrimaryButton(
                text = stringResource(R.string.member_save),
                onClick = {
                    if (!canSave) return@ExpressivePrimaryButton
                    saving = true
                    scope.launch {
                        val existing = member
                        val toSave = if (existing != null) {
                            existing.copy(
                                displayName = displayName.trim(),
                                birthYear = birthYear,
                                heightCm = heightCm,
                                biologicalSex = biologicalSex,
                                targetWeightKg = targetWeightKg,
                                hasDiabetes = hasDiabetes,
                                hasCKD = hasCKD,
                                hasASCVD = hasASCVD,
                                guideline = guideline,
                                colorIndex = colorIndex,
                                updatedAt = java.time.Instant.now(),
                            )
                        } else {
                            // New member: a non-owner row appended after the
                            // current members (sortOrder = count). isOwner stays
                            // false — the single-owner invariant is the repo's job.
                            Member(
                                displayName = displayName.trim(),
                                isOwner = false,
                                birthYear = birthYear,
                                heightCm = heightCm,
                                biologicalSex = biologicalSex,
                                targetWeightKg = targetWeightKg,
                                hasDiabetes = hasDiabetes,
                                hasCKD = hasCKD,
                                hasASCVD = hasASCVD,
                                guideline = guideline,
                                colorIndex = colorIndex,
                                sortOrder = repo.count(),
                            )
                        }
                        repo.upsert(toSave)
                        onDismiss()
                    }
                },
                enabled = canSave,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
