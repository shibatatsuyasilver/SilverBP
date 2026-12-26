package com.silverbp.android.ui.strength

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.strength.ExerciseCatalogItem
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.strength.WorkoutTemplateExercise
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
fun TemplateEditorScreen(
    templateId: String?,
    onBack: () -> Unit,
    vm: TemplateEditorViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(templateId) { vm.load(templateId) }
    LaunchedEffect(state.saved) { if (state.saved) onBack() }
    BackHandler(enabled = state.busy) {}
    Scaffold(
        topBar = {
            TemplateTopBar(if (templateId == null) R.string.template_new else R.string.template_edit_title) {
                if (!state.busy) onBack()
            }
        },
        snackbarHost = { TemplateNotice(state.notice, vm::noticeShown) },
    ) { padding ->
        val draft = state.draft
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = AppSpacing.screenH),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            when {
                draft != null -> {
                    TemplateFields(state, draft, vm, Modifier.weight(1f))
                    ExpressivePrimaryButton(
                        stringResource(R.string.save), vm::save,
                        icon = Icons.Filled.Check,
                        enabled = state.canSave,
                        modifier = Modifier.padding(bottom = AppSpacing.itemGap),
                        fillWidth = true,
                    )
                }
                state.busy || !state.loadFailed -> CircularProgressIndicator()
                else -> {
                    TemplateError(R.string.template_unavailable)
                    TextButton(onClick = { vm.load(templateId) }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
        }
    }
}

@Composable
private fun TemplateFields(
    state: TemplateEditorUiState,
    draft: WorkoutTemplate,
    vm: TemplateEditorViewModel,
    modifier: Modifier,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val ids = draft.exercises.map { it.id }
    val drag = remember(scroll, ids) { TemplateDrag { scroll.value } }
    val enabled = !state.busy
    val edge = with(LocalDensity.current) { AppSpacing.touchTarget.toPx() }
    val gap = with(LocalDensity.current) { AppSpacing.sectionGap.toPx() }
    val from = ids.indexOf(drag.id)
    val to = drag.target(ids)
    LaunchedEffect(drag.id) {
        while (drag.id != null) {
            val y = drag.pointerY
            when {
                y < edge && drag.target(ids) > 0 -> scroll.scrollBy(-edge / 8)
                y > scroll.viewportSize - edge && drag.target(ids) < ids.lastIndex -> scroll.scrollBy(edge / 8)
            }
            delay(16)
        }
    }
    Column(
        modifier.onGloballyPositioned { drag.viewportTop = it.positionInRoot().y }
            .verticalScroll(scroll).padding(vertical = AppSpacing.screenV),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        OutlinedTextField(
            value = draft.name, onValueChange = vm::setName,
            label = { Text(stringResource(R.string.template_name)) },
            modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = enabled,
            isError = draft.name.isNotEmpty() && draft.name.isBlank(),
        )
        OutlinedTextField(
            value = draft.notes.orEmpty(), onValueChange = vm::setNotes,
            label = { Text(stringResource(R.string.template_notes)) },
            modifier = Modifier.fillMaxWidth(), enabled = enabled,
        )
        TargetField(state.rest, R.string.template_default_rest, state.validRest, R.string.template_rest_range,
            enabled = enabled, onChange = vm::setRest)
        ExpressiveSecondaryButton(
            stringResource(R.string.template_add), { picking = true },
            icon = Icons.Filled.Add, enabled = enabled, fillWidth = true,
        )
        if (draft.exercises.isEmpty()) {
            Text(stringResource(R.string.template_need_exercise))
        } else {
            TextButton(
                onClick = vm::applyLastWorkout, enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
            ) { Text(stringResource(R.string.template_apply)) }
            Text(
                stringResource(R.string.template_counts, draft.exercises.size, draft.plannedSetsTotal),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(stringResource(R.string.template_reorder_help), style = MaterialTheme.typography.bodyMedium)
        }
        draft.exercises.forEachIndexed { index, item ->
            key(item.id) {
                val name = state.catalog[item.exerciseId]?.name
                val held = drag.id == item.id
                Box(
                    Modifier.zIndex(if (held) 1f else 0f).onGloballyPositioned {
                        drag.centers[item.id] = it.positionInRoot().y + scroll.value + it.size.height / 2f
                        drag.heights[item.id] = it.size.height
                    },
                ) {
                    StandardCard(
                        modifier = Modifier.graphicsLayer {
                            translationY = when {
                                held -> drag.translation
                                index in (from + 1)..to -> -(drag.height + gap)
                                index in to until from -> drag.height + gap
                                else -> 0f
                            }
                        },
                        containerColor = if (held) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surface,
                    ) {
                        if (name == null) TemplateError(R.string.template_missing_exercise)
                        else Text(
                            stringResource(R.string.template_position, index + 1, name),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        val weight = item.plannedWeightKg?.let { stringResource(R.string.template_weight_value, it.toString()) }
                        Text(
                            listOfNotNull(
                                stringResource(R.string.template_targets, item.plannedSets, item.plannedReps),
                                weight,
                                stringResource(R.string.template_rest_value, item.restSeconds?.toString() ?: state.rest),
                            ).joinToString(" · "),
                        )
                        val label = name.orEmpty()
                        val touch = Modifier.size(AppSpacing.touchTarget)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Box(
                                touch.onGloballyPositioned { drag.handles[item.id] = it.positionInRoot().y }
                                    .pointerInput(drag, item.id, enabled) {
                                        if (enabled) detectVerticalDragGestures(
                                            onDragStart = { drag.begin(item.id, it.y) },
                                            onDragCancel = { drag.id = null },
                                            onDragEnd = {
                                                vm.move(item.id, drag.target(ids))
                                                drag.id = null
                                            },
                                            onVerticalDrag = { change, distance ->
                                                change.consume()
                                                drag.dy += distance
                                            },
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Filled.DragHandle, stringResource(R.string.template_drag, label))
                            }
                            IconButton({ vm.move(item.id, index - 1) }, touch, enabled && index > 0) {
                                Icon(Icons.Filled.ArrowUpward, stringResource(R.string.template_up, label))
                            }
                            IconButton({ vm.move(item.id, index + 1) }, touch, enabled && index < ids.lastIndex) {
                                Icon(Icons.Filled.ArrowDownward, stringResource(R.string.template_down, label))
                            }
                            IconButton({ editingId = item.id }, touch, enabled && name != null) {
                                Icon(Icons.Filled.Edit, stringResource(R.string.template_edit_targets, label))
                            }
                            IconButton({ vm.remove(item.id) }, touch, enabled) {
                                Icon(Icons.Filled.Close, stringResource(R.string.template_remove, label))
                            }
                        }
                    }
                }
            }
        }
    }
    if (picking) {
        val chosen = draft.exercises.map { it.exerciseId }.toSet()
        CatalogPicker(
            items = state.catalog.values.filterNot { it.id in chosen },
            onDismiss = { picking = false },
            onAdd = { vm.addExercises(it); picking = false },
        )
    }
    draft.exercises.find { it.id == editingId }?.let { item ->
        TargetDialog(
            item, state.catalog[item.exerciseId]?.name.orEmpty(),
            onDismiss = { editingId = null },
            onSave = { vm.updateTargets(it); editingId = null },
        )
    }
}

/** Row centers stay in content coordinates. Commit a single move on drop, so a
 * cancelled drag and any scroll while dragging cannot change the order. */
internal class TemplateDrag(private val scroll: () -> Int) {
    val centers = mutableMapOf<String, Float>()
    val handles = mutableMapOf<String, Float>()
    val heights = mutableMapOf<String, Int>()
    var viewportTop = 0f
    var id by mutableStateOf<String?>(null)
    var dy by mutableFloatStateOf(0f)
    private var startY = 0f
    private var startScroll = 0
    val height get() = heights[id] ?: 0
    val pointerY get() = startY + dy - viewportTop
    val translation get() = dy + scroll() - startScroll

    fun begin(itemId: String, touchY: Float) {
        startY = (handles[itemId] ?: return) + touchY
        startScroll = scroll()
        dy = 0f
        id = itemId
    }

    fun target(ids: List<String>): Int {
        val center = (centers[id] ?: return -1) + translation
        return ids.indices.minByOrNull { abs((centers[ids[it]] ?: Float.MAX_VALUE) - center) } ?: -1
    }
}

@Composable
private fun CatalogPicker(
    items: List<ExerciseCatalogItem>,
    onDismiss: () -> Unit,
    onAdd: (List<String>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    val filtered = items.filter { item ->
        item.name.contains(query.trim(), ignoreCase = true) ||
            item.muscleGroups.any { it.contains(query.trim(), ignoreCase = true) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().imePadding().padding(horizontal = AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Text(stringResource(R.string.template_add), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text(stringResource(R.string.strength_library_search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
            )
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (filtered.isEmpty()) item { Text(stringResource(R.string.strength_library_empty)) }
                items(filtered, key = { it.id }) { item ->
                    val checked = item.id in selected
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.buttonHeight)
                            .toggleable(checked, role = Role.Checkbox) {
                                selected = if (it) selected + item.id else selected - item.id
                            }.padding(vertical = AppSpacing.itemGap),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Column {
                            Text(item.name, style = MaterialTheme.typography.titleMedium)
                            Text(item.muscleGroups.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            ExpressivePrimaryButton(
                stringResource(R.string.template_add_selected, selected.size),
                { onAdd(selected) }, fillWidth = true, enabled = selected.isNotEmpty(),
                modifier = Modifier.padding(bottom = AppSpacing.itemGap),
            )
        }
    }
}

@Composable
private fun TargetDialog(
    item: WorkoutTemplateExercise,
    name: String,
    onDismiss: () -> Unit,
    onSave: (WorkoutTemplateExercise) -> Unit,
) {
    var sets by rememberSaveable(item.id) { mutableStateOf(item.plannedSets.toString()) }
    var reps by rememberSaveable(item.id) { mutableStateOf(item.plannedReps.toString()) }
    var weight by rememberSaveable(item.id) { mutableStateOf(item.plannedWeightKg?.toString().orEmpty()) }
    var rest by rememberSaveable(item.id) { mutableStateOf(item.restSeconds?.toString().orEmpty()) }
    var notes by rememberSaveable(item.id) { mutableStateOf(item.notes.orEmpty()) }
    val targets = item.copy(
        plannedSets = sets.toIntOrNull() ?: 0,
        plannedReps = reps.toIntOrNull() ?: 0,
        plannedWeightKg = if (weight.isBlank()) null else weight.replace(',', '.').toDoubleOrNull() ?: -1.0,
        restSeconds = if (rest.isBlank()) null else rest.toIntOrNull() ?: 0,
        notes = notes.trim().ifEmpty { null },
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                TargetField(sets, R.string.template_sets, targets.plannedSets in 1..20, R.string.template_sets_range) { sets = it }
                TargetField(reps, R.string.strength_session_reps, targets.plannedReps in 1..100, R.string.template_reps_range) { reps = it }
                TargetField(
                    weight, R.string.strength_session_weight,
                    targets.plannedWeightKg == null || targets.plannedWeightKg in 0.0..1000.0,
                    R.string.template_weight_range, decimal = true,
                ) { weight = it }
                TargetField(
                    rest, R.string.template_custom_rest,
                    targets.restSeconds == null || targets.restSeconds in 30..300, R.string.template_rest_range,
                ) { rest = it }
                Text(stringResource(R.string.template_optional_hint), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = notes, onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.template_notes)) }, modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(targets) }, enabled = targets.isValid(),
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun TargetField(
    value: String,
    @StringRes label: Int,
    valid: Boolean,
    @StringRes error: Int,
    decimal: Boolean = false,
    enabled: Boolean = true,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
        singleLine = true, enabled = enabled,
        isError = !valid,
        supportingText = if (valid) null else { { Text(stringResource(error)) } },
        modifier = Modifier.fillMaxWidth(),
    )
}
