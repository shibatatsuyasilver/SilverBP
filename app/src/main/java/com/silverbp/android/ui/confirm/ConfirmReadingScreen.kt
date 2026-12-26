package com.silverbp.android.ui.confirm

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.silverbp.android.R
import com.silverbp.android.core.Arm
import com.silverbp.android.core.Member
import com.silverbp.android.core.PartOfDay
import com.silverbp.android.core.Posture
import com.silverbp.android.core.Source
import com.silverbp.android.core.measurement.BpSessionStep
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.BpReadingValue
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroForeground
import com.silverbp.android.ui.components.HeroForegroundDim
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.HeroPulsePill
import com.silverbp.android.ui.components.HeroStatusPill
import com.silverbp.android.ui.components.MetricValue
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.categoryShortLabel
import com.silverbp.android.ui.components.classify
import com.silverbp.android.ui.components.statusFor
import com.silverbp.android.ui.member.displayNameOrFallback
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.BpRedSbp
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfirmReadingScreen(
    readingIdArg: String?,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
    vm: ConfirmReadingViewModel = viewModel(),
    backfill: MeasurementBackfill? = null,
    sessionStep: BpSessionStep? = null,
    workout: Boolean = false,
) {
    LaunchedEffect(readingIdArg, backfill, sessionStep, workout) {
        vm.initWith(readingIdArg, backfill, sessionStep, workout)
    }
    val sessionSaved by vm.sessionSaved.collectAsStateWithLifecycle()
    if (sessionSaved) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) { lifecycle.withResumed { onSaved() } }
    }
    val draft by vm.draft.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val saveError by vm.saveError.collectAsStateWithLifecycle()
    val crisisWarning by vm.crisisWarning.collectAsStateWithLifecycle()
    val qualityWarning by vm.qualityWarning.collectAsStateWithLifecycle()
    val activeMembers by vm.activeMembers.collectAsStateWithLifecycle()
    val owner = activeMembers.readingOwner(draft.memberId)
    val memberChanged = if (sessionStep != null) {
        val selected by vm.selectedMemberId.collectAsStateWithLifecycle(initialValue = "")
        selected.isNotEmpty() && selected != sessionStep.memberId
    } else false
    val canSave = draft.isValid && !saving && !sessionSaved && !crisisWarning && !memberChanged
    val savingSession = (workout || sessionStep != null) && (saving || sessionSaved)
    BackHandler(enabled = savingSession) { /* Keep the confirmation visible until any alert is shown. */ }

    val isEditing = remember(readingIdArg) {
        readingIdArg != null && readingIdArg != "new" && readingIdArg != "draft" &&
            runCatching { UUID.fromString(readingIdArg) }.isSuccess
    }
    val titleText = stringResource(
        if (isEditing) R.string.confirm_reading_title_edit else R.string.confirm_reading_title_new,
    )
    var showDeleteDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            AppTopBar(
                title = titleText,
                navigationIcon = {
                    TextButton(onClick = onCancel, enabled = !savingSession) {
                        Text(stringResource(R.string.cancel))
                    }
                },
                actions = {
                    if (isEditing) {
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    TextButton(
                        enabled = canSave,
                        onClick = { vm.save(onSaved) },
                    ) {
                        Text(
                            stringResource(R.string.save),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
            )
        }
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
            if (workout) {
                Text(stringResource(R.string.bpworkout_owner), style = MaterialTheme.typography.titleMedium)
            }
            if (draft.measurementSessionId != null) {
                SessionConfirmationHint(draft, owner, memberChanged, isEditing)
            } else if (!isEditing) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.small)
                        .padding(AppSpacing.sectionGap),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.bp_quality_rest), style = MaterialTheme.typography.bodyMedium)
                }
            }
            saveError?.let { msg ->
                Text(
                    msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            BpValueHero(draft, owner)

            StandardCard(verticalArrangement = Arrangement.Top) {
                NumberField(
                    label = stringResource(R.string.systolic_full),
                    value = draft.systolic,
                    emphasizedColor = BpRedSbp,
                    onChange = { v -> vm.update { it.copy(systolic = v) } },
                )
                HorizontalDivider()
                NumberField(
                    label = stringResource(R.string.diastolic_full),
                    value = draft.diastolic,
                    emphasizedColor = MaterialTheme.colorScheme.onSurface,
                    onChange = { v -> vm.update { it.copy(diastolic = v) } },
                )
                HorizontalDivider()
                NumberField(
                    label = stringResource(R.string.care_field_pulse),
                    value = draft.pulse ?: 0,
                    emphasizedColor = MaterialTheme.colorScheme.onSurface,
                    onChange = { v -> vm.update { it.copy(pulse = v.takeIf { x -> x > 0 }) } },
                )
                HorizontalDivider()
                TimestampRow(
                    saveLabel = stringResource(R.string.save),
                    timestamp = draft.timestamp,
                    onSetTimestamp = { newTs -> vm.update { it.copy(timestamp = newTs) } },
                )
                if (draft.source == Source.CameraGemma) {
                    HorizontalDivider()
                    ConfidenceRow(draft.confidence)
                }
            }

            if (!draft.isValid) {
                Text(
                    stringResource(R.string.confirm_reading_validation_error),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // Attribution row — reassign THIS reading before saving (does not
            // change the global member selection). Hidden for single-member installs.
            if (!workout && activeMembers.size > 1 && draft.measurementSessionId == null) {
                StandardCard(title = stringResource(R.string.member_reading_owner_label)) {
                    MemberAttributionRow(
                        members = activeMembers,
                        selectedId = draft.memberId,
                        onSelect = { id -> vm.update { it.copy(memberId = id) } },
                    )
                }
            }

            StandardCard(
                title = stringResource(R.string.confirm_reading_section_tags),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            ) {
                SegmentedRow(
                    title = stringResource(R.string.confirm_reading_tag_time_of_day),
                    options = listOf(
                        PartOfDay.Morning to stringResource(R.string.part_morning),
                        PartOfDay.Evening to stringResource(R.string.part_evening),
                    ),
                    selected = draft.partOfDay,
                    onSelect = { v -> vm.update { it.copy(partOfDay = v) } },
                )
                SegmentedRow(
                    title = stringResource(R.string.confirm_reading_tag_arm),
                    options = listOf(
                        Arm.Left to stringResource(R.string.arm_left),
                        Arm.Right to stringResource(R.string.arm_right),
                    ),
                    selected = draft.arm,
                    onSelect = { v -> vm.update { it.copy(arm = v) } },
                )
                SegmentedRow(
                    title = stringResource(R.string.confirm_reading_tag_posture),
                    options = listOf(
                        Posture.Sitting to stringResource(R.string.posture_sitting),
                        Posture.Supine to stringResource(R.string.posture_supine),
                        Posture.Standing to stringResource(R.string.posture_standing),
                    ),
                    selected = draft.posture,
                    onSelect = { v -> vm.update { it.copy(posture = v) } },
                )
                SwitchRow(
                    label = stringResource(R.string.before_medication),
                    checked = draft.beforeMedication,
                    onChange = { v -> vm.update { it.copy(beforeMedication = v) } },
                )
                SwitchRow(
                    label = stringResource(R.string.irregular_heartbeat),
                    checked = draft.irregularHeartbeat,
                    onChange = { v -> vm.update { it.copy(irregularHeartbeat = v) } },
                )
            }

            StandardCard(title = stringResource(R.string.confirm_reading_section_notes)) {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.small,
                    value = draft.note,
                    onValueChange = { v -> vm.update { it.copy(note = v) } },
                    placeholder = { Text(stringResource(R.string.confirm_reading_notes_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                )
            }

            // Prominent primary save — the Expressive CTA that mirrors the
            // TopAppBar save action (same vm.save call), giving the senior user a
            // big, obvious confirmation target at the end of the form.
            ExpressivePrimaryButton(
                text = stringResource(R.string.save),
                onClick = { vm.save(onSaved) },
                enabled = canSave,
                icon = Icons.Filled.Check,
                fillWidth = true,
            )

            Spacer(Modifier.size(AppSpacing.itemGap))
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.delete_reading_confirm_title)) },
            text = { Text(stringResource(R.string.delete_reading_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    vm.delete(onSaved)
                }) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    qualityWarning?.let { comparison ->
        AlertDialog(
            onDismissRequest = vm::clearQualityWarning,
            title = { Text(stringResource(R.string.bp_quality_title)) },
            text = { Column {
                Text(stringResource(R.string.bp_quality_comparison, comparison.previous.systolic,
                    comparison.previous.diastolic, comparison.systolicDifference, comparison.diastolicDifference))
                if (comparison.tooSoon) Text(stringResource(R.string.bp_quality_too_soon))
                if (comparison.differsTooMuch) Text(stringResource(R.string.bp_quality_body))
            } },
            confirmButton = {
                TextButton(onClick = vm::remeasure) {
                    Text(stringResource(R.string.bp_quality_remeasure))
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.save(onSaved, acceptQuality = true) }) {
                    Text(stringResource(R.string.bp_quality_save_anyway))
                }
            },
        )
    }

    // Crisis-range on-save acknowledgement. The reading is already saved; this
    // is non-diagnostic safety guidance and acknowledging returns to the caller.
    if (crisisWarning) {
        AlertDialog(
            onDismissRequest = { vm.clearCrisisWarning(); onSaved() },
            title = { Text(stringResource(R.string.bp_crisis_warning_title)) },
            text = { Text(stringResource(R.string.bp_crisis_warning_body)) },
            confirmButton = {
                TextButton(onClick = { vm.clearCrisisWarning(); onSaved() }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }
}

@Composable
private fun SessionConfirmationHint(
    draft: BpReadingDraft,
    owner: Member?,
    memberChanged: Boolean,
    isEditing: Boolean,
) {
    val status = LocalSilverBpColors.current
    val background = if (memberChanged) status.cautionContainer else MaterialTheme.colorScheme.primaryContainer
    val foreground = if (memberChanged) status.caution else MaterialTheme.colorScheme.onPrimaryContainer
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(background, MaterialTheme.shapes.small)
            .padding(AppSpacing.sectionGap),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Icon(
            Icons.Filled.Lock,
            contentDescription = stringResource(R.string.bp_session_confirm_member_locked),
            tint = foreground,
        )
        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
            if (draft.measurementSequence != null && draft.sessionTargetCount != null) {
                Text(
                    stringResource(R.string.bp_session_confirm_progress, draft.measurementSequence, draft.sessionTargetCount),
                    style = MaterialTheme.typography.titleMedium,
                    color = foreground,
                )
            }
            if (owner != null) {
                Text(
                    stringResource(R.string.bp_session_confirm_owner, displayNameOrFallback(owner)),
                    style = MaterialTheme.typography.labelLarge,
                    color = foreground,
                )
            }
            if (!isEditing) {
                Text(
                    stringResource(if (memberChanged) R.string.bp_session_confirm_member_changed else R.string.bp_quality_rest),
                    style = MaterialTheme.typography.bodyMedium,
                    color = foreground,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BpValueHero(draft: BpReadingDraft, owner: Member?) {
    val photo = draft.photo
    var expanded by remember(photo) { mutableStateOf(false) }
    HeroCard {
        HeroLabel(text = stringResource(R.string.confirm_reading_section_reading)) {
            if (draft.isValid && owner != null) {
                val category = classify(draft.systolic, draft.diastolic, owner.guideline)
                HeroStatusPill(text = categoryShortLabel(category), status = statusFor(category))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stack = maxWidth < 280.dp * LocalDensity.current.fontScale
            val reading: @Composable () -> Unit = {
                if (draft.systolic > 0 && draft.diastolic > 0) {
                    FlowRow(
                        itemVerticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    ) {
                        BpReadingValue(
                            systolic = draft.systolic,
                            diastolic = draft.diastolic,
                            sbpColor = HeroForeground,
                            dbpColor = HeroForeground,
                            separatorColor = HeroForegroundDim,
                        )
                        Text(
                            stringResource(R.string.mmhg),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(bottom = AppSpacing.itemGap),
                        )
                    }
                } else {
                    MetricValue(
                        value = "${draft.systolic.takeIf { it > 0 } ?: "—"} / ${draft.diastolic.takeIf { it > 0 } ?: "—"}",
                        unit = stringResource(R.string.mmhg),
                    )
                }
                draft.pulse?.takeIf { it > 0 }?.let {
                    HeroPulsePill(text = "${stringResource(R.string.pulse)} $it")
                }
            }
            val thumbnail: @Composable () -> Unit = {
                if (photo != null) {
                    Image(
                        bitmap = photo.asImageBitmap(),
                        contentDescription = stringResource(R.string.confirm_view_monitor_photo),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(96.dp, 138.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(Color.Black)
                            .border(2.dp, HeroForeground, MaterialTheme.shapes.small)
                            .clickable(role = Role.Button) { expanded = true },
                    )
                }
            }
            if (stack) {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                    reading()
                    thumbnail()
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    Column(Modifier.weight(1f)) { reading() }
                    thumbnail()
                }
            }
        }
    }
    if (expanded && photo != null) {
        Dialog(onDismissRequest = { expanded = false }) {
            Box {
                Image(
                    bitmap = photo.asImageBitmap(),
                    contentDescription = stringResource(R.string.confirm_view_monitor_photo),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth(),
                )
                IconButton(
                    onClick = { expanded = false },
                    modifier = Modifier.align(Alignment.TopEnd)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close))
                }
            }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: Int,
    emphasizedColor: Color,
    onChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = if (value == 0) "" else value.toString(),
            onValueChange = { v ->
                val cleaned = v.filter { it.isDigit() }.take(3)
                onChange(cleaned.toIntOrNull() ?: 0)
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            shape = MaterialTheme.shapes.small,
            textStyle = MaterialTheme.typography.headlineMedium.copy(
                textAlign = TextAlign.End,
                fontWeight = FontWeight.SemiBold,
                color = emphasizedColor,
            ),
            modifier = Modifier.width(112.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f))
                .heightIn(min = AppSpacing.buttonHeight)
                .semantics { contentDescription = label },
        )
    }
}

@Composable
private fun ConfidenceRow(confidence: Double) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.confidence),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        val color = when {
            confidence >= 0.85 -> MaterialTheme.colorScheme.primary
            confidence >= 0.60 -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.error
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            (1..5).forEach { i ->
                val filled = confidence * 5 >= i.toDouble() - 0.5
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (filled) color else MaterialTheme.colorScheme.surfaceContainerHighest),
                )
            }
            Spacer(Modifier.size(6.dp))
            Text(
                "${(confidence * 100).toInt()}%",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun <T> SegmentedRow(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(AppSpacing.itemGap))
        val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
        SegmentedControl(
            options = options.map { it.second },
            selectedIndex = selectedIndex,
            onSelect = { idx -> onSelect(options[idx].first) },
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = AppSpacing.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}
