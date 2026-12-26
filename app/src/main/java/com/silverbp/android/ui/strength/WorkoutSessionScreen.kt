package com.silverbp.android.ui.strength

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.exercise.ExerciseMath
import com.silverbp.android.strength.LiveExercise
import com.silverbp.android.strength.RestCountdown
import com.silverbp.android.strength.SetLog
import com.silverbp.android.strength.StrengthRunState
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroForeground
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.PillShape
import kotlinx.coroutines.delay

@Composable
fun WorkoutSessionScreen(
    onFinished: () -> Unit,
    onClose: () -> Unit,
    vm: WorkoutSessionViewModel = viewModel(),
    onMeasureBp: () -> Unit = {},
) {
    val live by vm.state.collectAsStateWithLifecycle()

    // The recovery card offers re-entry after system back.
    BackHandler { onClose() }

    val workout = live
    if (workout == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.strength_session_empty))
        }
        return
    }

    // A finished checkpoint belongs on the summary, even after a process restart.
    if (workout.runState == StrengthRunState.Finished) {
        LaunchedEffect(Unit) { onFinished() }
        return
    }

    var needsResume by remember(workout.id) { mutableStateOf(vm.liveStore.needsResume) }
    if (needsResume) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(AppSpacing.screenH),
        ) {
            StrengthRecoveryCard(
                onStartStrengthSession = { needsResume = false },
                onMeasureBp = onMeasureBp,
                onDiscard = onClose,
                store = vm.liveStore,
            )
        }
        return
    }

    val current = workout.currentExercise ?: return
    val scroll = rememberScrollState()
    val rest = workout.rest
    var now by remember(workout.id) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(workout.id, rest) {
        while (true) {
            now = System.currentTimeMillis()
            val left = rest?.remainingMillis(now)
            if (left == 0L) vm.expireRest()
            // Recompute from the deadline, including on return from the background.
            delay(if (left != null && !rest.paused) (left - 1).mod(1000L) + 1 else 1000L)
        }
    }
    LaunchedEffect(workout.currentIndex) { scroll.scrollTo(0) }
    LaunchedEffect(rest?.setId) {
        if (rest != null) scroll.scrollTo(0)
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(scroll)
            .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        ProgressHeader(
            name = workout.templateNameSnapshot,
            position = stringResource(R.string.strength_exercise_position, workout.currentIndex + 1, workout.exercises.size),
            completedSets = workout.exercises.sumOf { block ->
                block.completedSets.coerceAtMost(block.plan?.plannedSets ?: block.sets.size)
            },
            totalSets = workout.plannedSetsTotal ?: workout.totalSets,
            elapsedMillis = now - workout.startedAtMillis,
        )

        if (rest != null && rest.remainingMillis(now) > 0L) RestCard(rest, now, vm)

        if (workout.exercises.size > 1) {
            val strip = rememberLazyListState()
            LaunchedEffect(workout.currentIndex) { strip.scrollToItem(workout.currentIndex) }
            LazyRow(state = strip, horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                itemsIndexed(workout.exercises, key = { _, ex -> ex.exercise.id }) { index, block ->
                    ExpressiveFilterChip(
                        label = stringResource(R.string.strength_exercise_chip, index + 1, block.exercise.name),
                        selected = index == workout.currentIndex,
                        onClick = { vm.setCurrentIndex(index) },
                    )
                }
            }
        }

        Text(stringResource(R.string.training_breathe), style = MaterialTheme.typography.bodyLarge)
        Text(current.exercise.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        current.plan?.let { plan ->
            Text(
                stringResource(
                    R.string.strength_exercise_target,
                    current.completedSets, plan.plannedSets,
                    setSummary(plan.plannedReps, plan.plannedWeightKg), plan.restSeconds ?: 60,
                ),
                style = MaterialTheme.typography.bodyLarge,
            )
            plan.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }

        if (current.skipped) {
            Text(stringResource(R.string.strength_session_skipped), style = MaterialTheme.typography.bodyLarge)
        } else {
            SetsCard(
                exercise = current,
                onAddSet = { reps, weight -> vm.addSet(current.exercise.id, reps, weight) },
                onToggleComplete = { number, completed ->
                    vm.markSetComplete(current.exercise.id, number, completed)
                },
                onEdit = vm::editSet,
                onDelete = vm::deleteSet,
            )
        }

        ExpressiveSecondaryButton(
            text = stringResource(if (current.skipped) R.string.strength_session_unskip else R.string.strength_session_skip),
            onClick = { vm.skipExercise(current.exercise.id, !current.skipped) },
            fillWidth = true,
        )
        if (workout.exercises.size > 1) {
            NavRow(
                canPrev = workout.currentIndex > 0,
                canNext = workout.currentIndex < workout.exercises.lastIndex,
                onPrev = { vm.setCurrentIndex(workout.currentIndex - 1) },
                onNext = { vm.setCurrentIndex(workout.currentIndex + 1) },
            )
        }

        OutlinedTextField(
            value = workout.note,
            onValueChange = vm::addNote,
            label = { Text(stringResource(R.string.strength_session_notes_hint)) },
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.buttonHeight),
        )

        ExpressivePrimaryButton(
            // Marks the run Finished; the Finished forward above then
            // navigates to the summary — single navigation path.
            text = stringResource(R.string.strength_session_finish),
            onClick = { vm.finish() },
            icon = Icons.Filled.Done,
            fillWidth = true,
        )

        Spacer(Modifier.height(AppSpacing.itemGap))
    }
}

@Composable
private fun ProgressHeader(
    name: String?,
    position: String,
    completedSets: Int,
    totalSets: Int,
    elapsedMillis: Long,
) {
    HeroCard {
        name?.let { Text(it, style = MaterialTheme.typography.titleLarge, color = HeroForeground) }
        Text(position, style = MaterialTheme.typography.titleMedium, color = HeroForeground)
        HeroLabel(
            text = stringResource(R.string.strength_session_progress, completedSets, totalSets),
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(PillShape)
                        .background(HeroForeground.copy(alpha = 0.18f))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Icon(
                        Icons.Filled.Timer,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = HeroForeground,
                    )
                    Spacer(Modifier.size(7.dp))
                    Text(
                        ExerciseMath.formatDuration(elapsedMillis),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = HeroForeground,
                    )
                }
            },
        )
        LinearProgressIndicator(
            progress = { if (totalSets == 0) 0f else completedSets.toFloat() / totalSets },
            color = HeroForeground,
            trackColor = HeroForeground.copy(alpha = 0.24f),
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(PillShape),
        )
    }
}

@Composable
private fun RestCard(timer: RestCountdown, now: Long, vm: WorkoutSessionViewModel) {
    val palette = LocalSilverBpColors.current
    val remaining = ((timer.remainingMillis(now) + 999) / 1000) * 1000
    StandardCard(
        containerColor = if (timer.paused) palette.cautionContainer else palette.normalContainer,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            val color = if (timer.paused) palette.caution else palette.normal
            Icon(Icons.Filled.Timer, null, tint = color)
            Text(
                stringResource(
                    if (timer.paused) R.string.strength_rest_paused else R.string.strength_session_rest_timer,
                    ExerciseMath.formatDuration(remaining),
                ),
                style = MaterialTheme.typography.titleLarge,
                color = color,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            ExpressivePrimaryButton(
                text = stringResource(if (timer.paused) R.string.strength_rest_resume else R.string.strength_rest_pause),
                icon = if (timer.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                onClick = { if (timer.paused) vm.resumeRest() else vm.pauseRest() },
            )
            ExpressiveSecondaryButton(text = stringResource(R.string.strength_rest_minus), onClick = { vm.adjustRest(-15) })
            ExpressiveSecondaryButton(text = stringResource(R.string.strength_rest_plus), onClick = { vm.adjustRest(15) })
            ExpressiveSecondaryButton(text = stringResource(R.string.strength_rest_skip), onClick = vm::skipRest)
        }
    }
}

@Composable
private fun SetsCard(
    exercise: LiveExercise,
    onAddSet: (reps: Int, weightKg: Double?) -> Unit,
    onToggleComplete: (setNumber: Int, completed: Boolean) -> Unit,
    onEdit: (SetLog, Int, Double?) -> Unit,
    onDelete: (SetLog) -> Unit,
) {
    var editId by rememberSaveable(exercise.exercise.id) { mutableStateOf<String?>(null) }
    val editing = exercise.sets.firstOrNull { it.id == editId }
    StandardCard(
        title = stringResource(exercise.exercise.bodyPart.labelRes),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        exercise.sets.forEach { set ->
            SetRow(set, onToggleComplete, onEdit = { editId = set.id })
            if (editing == set) {
                SetInput(exercise, editing) { reps, weight ->
                    onEdit(set, reps, weight)
                    editId = null
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.strength_resume_cancel),
                        onClick = { editId = null },
                    )
                    ExpressiveSecondaryButton(
                        text = stringResource(R.string.strength_delete_set),
                        icon = Icons.Filled.Delete,
                        onClick = { onDelete(set); editId = null },
                    )
                }
            }
        }
        if (exercise.sets.isNotEmpty()) HorizontalDivider()
        if (editing == null) SetInput(exercise, null, onAddSet)
    }
}

@Composable
private fun SetRow(
    set: SetLog,
    onToggleComplete: (setNumber: Int, completed: Boolean) -> Unit,
    onEdit: () -> Unit,
) {
    val palette = LocalSilverBpColors.current
    val colors = MaterialTheme.colorScheme
    val complete = set.isCompleted
    val foreground = if (complete) palette.normal else colors.primary
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (complete) palette.normalContainer else colors.surfaceVariant, MaterialTheme.shapes.small)
            .padding(horizontal = AppSpacing.itemGap, vertical = AppSpacing.tight),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        Column(Modifier.align(Alignment.CenterVertically).padding(end = AppSpacing.itemGap)) {
            Text(
                stringResource(R.string.strength_session_set_number, set.setNumber),
                style = MaterialTheme.typography.bodyMedium,
                color = if (complete) foreground else colors.onSurfaceVariant,
            )
            Text(
                setSummary(set.reps, set.weightKg),
                style = MaterialTheme.typography.titleMedium,
                color = if (complete) foreground else colors.onSurface,
            )
        }
        IconButton(
            onClick = onEdit,
            modifier = Modifier.align(Alignment.CenterVertically).size(AppSpacing.touchTarget),
        ) {
            Icon(Icons.Filled.Edit, stringResource(R.string.strength_edit_set, set.setNumber))
        }
        Row(
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .clip(PillShape)
                .background(if (complete) palette.normal.copy(alpha = 0.12f) else colors.primaryContainer)
                .toggleable(
                    value = complete,
                    role = Role.Checkbox,
                    onValueChange = { onToggleComplete(set.setNumber, it) },
                )
                .sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget)
                .padding(horizontal = AppSpacing.sectionGap, vertical = AppSpacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            Icon(
                if (complete) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = foreground,
            )
            Text(
                stringResource(
                    if (complete) R.string.strength_session_completed_set else R.string.strength_session_complete_set,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = foreground,
            )
        }
    }
}

@Composable
private fun SetInput(
    exercise: LiveExercise,
    editing: SetLog?,
    onSubmit: (reps: Int, weightKg: Double?) -> Unit,
) {
    val latest = editing ?: exercise.sets.lastOrNull()
    val key = exercise.exercise.id
    var reps by rememberSaveable(key, latest?.id) {
        mutableStateOf((latest?.reps ?: exercise.plan?.plannedReps)?.toString().orEmpty())
    }
    var weight by rememberSaveable(key, latest?.id) {
        val kg = if (latest != null) latest.weightKg else exercise.plan?.plannedWeightKg
        mutableStateOf(kg?.toString().orEmpty())
    }
    val count = reps.toIntOrNull()
    val kg = weight.toDoubleOrNull()
    val validWeight = weight.isBlank() || (kg != null && kg in 0.0..1000.0)
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = if (LocalDensity.current.fontScale > 1.3f) 1 else 2,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            OutlinedTextField(
                value = reps,
                onValueChange = { reps = it.filter(Char::isDigit) },
                label = { Text(stringResource(R.string.strength_session_reps)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                shape = MaterialTheme.shapes.small,
                textStyle = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).heightIn(min = AppSpacing.buttonHeight),
            )
            OutlinedTextField(
                value = weight,
                onValueChange = { weight = it.replace(',', '.').filter { c -> c.isDigit() || c == '.' } },
                isError = !validWeight,
                supportingText = if (validWeight) null else {
                    { Text(stringResource(R.string.template_weight_range)) }
                },
                label = { Text(stringResource(R.string.strength_session_weight)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                shape = MaterialTheme.shapes.small,
                textStyle = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).heightIn(min = AppSpacing.buttonHeight),
            )
        }
        ExpressiveSecondaryButton(
            text = stringResource(if (editing == null) R.string.strength_session_add_set else R.string.strength_save_set),
            onClick = { if (count != null) onSubmit(count, kg) },
            icon = if (editing == null) Icons.Filled.Add else Icons.Filled.Done,
            enabled = count != null && count > 0 && validWeight,
            fillWidth = true,
        )
    }
}

@Composable
private fun NavRow(
    canPrev: Boolean,
    canNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        ExpressiveSecondaryButton(
            text = stringResource(R.string.strength_session_prev),
            onClick = onPrev,
            enabled = canPrev,
            modifier = Modifier.weight(1f),
        )
        ExpressiveSecondaryButton(
            text = stringResource(R.string.strength_session_next),
            onClick = onNext,
            enabled = canNext,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun setSummary(reps: Int, weightKg: Double?): String =
    if (weightKg == null) stringResource(R.string.workout_set_reps, reps)
    else stringResource(R.string.strength_weighted_reps, reps, weightKg.toString())
