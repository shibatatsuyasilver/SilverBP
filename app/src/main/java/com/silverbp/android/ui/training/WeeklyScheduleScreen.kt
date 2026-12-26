package com.silverbp.android.ui.training

import androidx.activity.compose.BackHandler

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.EditCalendar
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.strength.PlannedWorkoutSnapshot
import com.silverbp.android.training.AdjustmentKind
import com.silverbp.android.training.ScheduleAction
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.WeeklyOverview
import com.silverbp.android.training.WeeklyPlan
import com.silverbp.android.training.canSchedule
import com.silverbp.android.training.permittedBy
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.ScheduledStartButton
import com.silverbp.android.ui.exercise.WorkoutSafetyBanner
import com.silverbp.android.ui.theme.AppSpacing
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

@Composable
fun WeeklyScheduleScreen(
    onBack: () -> Unit,
    onMeasure: () -> Unit,
    onTraining: () -> Unit,
    onOpenReview: () -> Unit,
    onStartExercise: () -> Unit,
    onStartStrengthSession: () -> Unit,
    vm: WeeklyTrainingViewModel = viewModel(),
    onSettings: () -> Unit = {},
) {
    val back = { if (vm.state.value.preview == null) onBack() else vm.discardPreview() }
    WeeklyPage(R.string.schedule_title, vm, back, onMeasure, onTraining) { state, overview ->
        val change = state.preview
        if (change != null) {
            BackHandler { back() }
            AdjustmentPreview(change, overview, vm, state)
            return@WeeklyPage
        }
        val active = overview.active
        val draft = overview.draft
        val snapshot = overview.snapshot
        var preview by rememberSaveable(draft?.week?.id) { mutableStateOf(draft != null) }
        val plan = if (preview && draft != null) draft else active ?: draft
        if (active != null && draft != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                ExpressiveFilterChip(stringResource(R.string.schedule_active, active.week.revision), !preview, { preview = false })
                ExpressiveFilterChip(stringResource(R.string.schedule_draft, draft.week.revision), preview, { preview = true })
            }
        }
        StandardCard(accent = MaterialTheme.colorScheme.primary) {
            if (plan == null) {
                Text(stringResource(R.string.schedule_empty))
            } else {
                PlanSummary(plan, active)
                if (plan.accepted) WeekProgress(plan, snapshot.report.weeks.last(), snapshot.today)
                else if (snapshot.safety.canProgress) {
                    Adjustment(R.string.training_cardio, plan.cardio)
                    Adjustment(R.string.training_strength, plan.strength)
                    if (state.canGenerate && AdjustmentKind.PROGRESS in listOf(plan.cardio.kind, plan.strength.kind)) {
                        ExpressiveSecondaryButton(stringResource(R.string.schedule_maintain),
                            { vm.generate(false, AdjustmentKind.MAINTAIN) }, fillWidth = true)
                    }
                }
            }
            if (state.canGenerate) {
                ExpressiveSecondaryButton(
                    stringResource(if (plan == null) R.string.schedule_generate else R.string.schedule_regenerate),
                    { vm.generate(nextWeek = false) }, fillWidth = true,
                )
            }
        }
        if (plan != null) {
            if (snapshot.canSchedule && (plan.accepted || active == null)) AdjustmentEntry(overview, state, vm)
            TrainingAiCard(snapshot, plan, onSettings,
                alternatives = if (plan.accepted) overview.rankedAlternatives else emptyList(),
                replacesDraft = draft != null,
                onApply = { vm.applyAlternative(it, overview) })
            if (snapshot.profile.gentleMode) Text(stringResource(R.string.training_gentle_hint))
            WeekDays(plan, overview) { task ->
                if (plan.accepted) {
                    if (state.showStart(task)) {
                        ScheduledStartButton(task, onMeasure, onStartExercise, onStartStrengthSession)
                    }
                    val options = overview.alternatives[task.taskId].orEmpty()
                    if (options.isNotEmpty() && task.statusRaw == "planned") {
                        AdjustTask(task, options, state.saving, vm::revise)
                    }
                }
            }
            if (!plan.accepted && state.canAccept(plan)) {
                ExpressivePrimaryButton(stringResource(R.string.schedule_accept),
                    { vm.accept(plan) }, fillWidth = true)
            }
        }
        ExpressiveSecondaryButton(stringResource(R.string.schedule_review), onOpenReview,
            icon = Icons.Default.BarChart, fillWidth = true)
    }
}

@Composable
internal fun WeeklyPage(
    title: Int,
    vm: WeeklyTrainingViewModel,
    onBack: () -> Unit,
    onMeasure: () -> Unit,
    onTraining: () -> Unit,
    content: @Composable (WeeklyUiState, WeeklyOverview) -> Unit,
) {
    val state = vm.weeklyState()
    val scroll = rememberScrollState()
    LaunchedEffect(state.error, state.preview) {
        if (state.error || state.preview != null) scroll.scrollTo(0)
    }
    Scaffold(bottomBar = { MedicalDisclaimer() }, topBar = {
        AppTopBar(stringResource(title), navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
            }
        })
    }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(scroll).padding(AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            WeeklyLoadStatus(state, vm::start)
            state.overview?.let { overview ->
                val snapshot = overview.snapshot
                if (snapshot.safety == TrainingSafety.Allow) StatusLine(stringResource(R.string.training_clear))
                else WorkoutSafetyBanner(snapshot.safety, onMeasure)
                if (snapshot.profile.assessmentVersion == 0) {
                    Text(stringResource(R.string.training_welcome))
                    ExpressivePrimaryButton(stringResource(R.string.training_start_setup), onTraining, fillWidth = true)
                } else {
                    content(state, overview)
                    TrainingLink(onTraining)
                }
            }
        }
    }
}

/** Keep the notice visible even with large text. The full, fixed safety copy is scrollable. */
@Composable
private fun MedicalDisclaimer() {
    var open by rememberSaveable { mutableStateOf(false) }
    Surface {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.navigationBarsPadding().fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
        ) {
            Icon(Icons.Default.Info, contentDescription = null)
            Text(stringResource(R.string.schedule_disclaimer), modifier = Modifier.padding(start = AppSpacing.itemGap))
        }
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        text = {
            Text(stringResource(R.string.training_disclaimer),
                modifier = Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyLarge)
        },
        confirmButton = {
            TextButton(onClick = { open = false }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.schedule_close))
            }
        },
    )
}

@Composable
internal fun PlanSummary(plan: WeeklyPlan, previous: WeeklyPlan?) {
    val week = plan.week
    Text(stringResource(if (plan.accepted) R.string.schedule_active else R.string.schedule_draft, week.revision),
        style = MaterialTheme.typography.titleLarge)
    PlanBadges(plan)
    val start = LocalDate.parse(week.weekStartLocalDate)
    Text(stringResource(R.string.schedule_range, start.toString(), start.plusDays(6).toString()))
    if (previous != null && previous.week.id != week.id) {
        Text(stringResource(R.string.schedule_compare, previous.week.cardioTargetMinutes, week.cardioTargetMinutes,
            previous.week.strengthTargetSets, week.strengthTargetSets))
    } else if (!plan.accepted) {
        Text(stringResource(R.string.schedule_targets, week.cardioTargetMinutes, week.strengthTargetSets))
    }
    if (plan.tasks.isEmpty()) Text(stringResource(R.string.schedule_no_room))
    plan.reasons.distinct().forEach { reason ->
        val res = when (reason) {
            "budget" -> R.string.schedule_budget
            "recovery" -> R.string.schedule_recovery
            "safety" -> R.string.training_gate_hold
            "light" -> R.string.training_light_only
            "no_routine" -> R.string.schedule_no_routine
            "progress_limited" -> R.string.schedule_progress_limited
            "revised" -> R.string.schedule_revised
            else -> null
        }
        if (res != null) Text(stringResource(res))
    }
}

@Composable
internal fun dayLabel(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return date.format(DateTimeFormatter.ofPattern("EEE · M/d", locale))
}

@Composable
internal fun WeekDays(
    plan: WeeklyPlan,
    overview: WeeklyOverview,
    controls: @Composable (TrainingTaskDetailEntity) -> Unit = {},
) {
    val start = LocalDate.parse(plan.week.weekStartLocalDate)
    val today = overview.snapshot.today
    val byDay = plan.tasks.groupBy { it.effectiveDate }
    val previous = overview.active?.takeUnless { plan.accepted }?.tasks.orEmpty().groupBy { it.effectiveDate }
    for (offset in 0L..6L) {
        val date = start.plusDays(offset)
        val title = if (date == today) stringResource(R.string.calendar_today, dayLabel(date)) else dayLabel(date)
        val tasks = byDay[date.toString()].orEmpty()
        StandardCard(title = title, accent = if (date == today) MaterialTheme.colorScheme.primary else null) {
            previous[date.toString()]?.forEach { original ->
                Text(stringResource(R.string.schedule_before, taskLabel(original)), style = MaterialTheme.typography.bodyMedium)
            }
            if (tasks.isEmpty()) Text(stringResource(R.string.schedule_rest))
            tasks.forEachIndexed { index, task ->
                key(task.taskId) {
                    if (index > 0) HorizontalDivider()
                    val safety = overview.snapshot.safety
                    TaskSummary(task, showIntensity = task.permittedBy(safety), gentle = overview.snapshot.profile.gentleMode)
                    if (task.trainingTypeRaw == "strength") RoutinePreview(task)
                    controls(task)
                }
            }
        }
    }
}

@Composable
private fun RoutinePreview(task: TrainingTaskDetailEntity) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    ExpressiveSecondaryButton(stringResource(if (expanded) R.string.schedule_hide else R.string.schedule_preview),
        { expanded = !expanded }, icon = Icons.Default.FitnessCenter, fillWidth = true)
    if (!expanded) return
    // Exercise order, targets, weights and rests come only from the immutable task snapshot.
    val items = remember(task.exercisePlanJson) { PlannedWorkoutSnapshot.decode(task.exercisePlanJson) }
    val labels by remember {
        ServiceLocator.exerciseLibraryRepository.observeAll().map { list -> list.associate { it.id to it.name } }
            .catch { emit(emptyMap()) }
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    task.workoutTemplateId?.let { id ->
        val name by remember(id) {
            ServiceLocator.workoutTemplateRepository.observeAll().map { list -> list.find { it.id == id }?.name }
                .catch { emit(null) }
        }.collectAsStateWithLifecycle(initialValue = null)
        name?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
    }
    if (items.isEmpty()) Text(stringResource(R.string.template_unavailable))
    items.forEachIndexed { index, item ->
        val name = labels[item.exerciseId] ?: stringResource(R.string.template_unavailable)
        Text(stringResource(R.string.template_position, index + 1, name), style = MaterialTheme.typography.titleMedium)
        Text(listOfNotNull(
            stringResource(R.string.template_targets, item.plannedSets, item.plannedReps),
            item.plannedWeightKg?.let { stringResource(R.string.template_weight_value, it.toString()) },
            item.restSeconds?.let { stringResource(R.string.template_rest_value, it.toString()) },
        ).joinToString(" · "))
    }
    Text(stringResource(R.string.training_breathe))
    Text(stringResource(R.string.schedule_strength_rest))
}

@Composable
private fun AdjustTask(
    task: TrainingTaskDetailEntity,
    options: Map<ScheduleAction, TrainingTaskDetailEntity>,
    saving: Boolean,
    revise: (String, ScheduleAction, TrainingTaskDetailEntity) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    ExpressiveSecondaryButton(stringResource(R.string.schedule_adjust), { open = true },
        icon = Icons.Default.EditCalendar, enabled = !saving, fillWidth = true)
    if (!open) return
    var selected by remember(options) { mutableStateOf<ScheduleAction?>(null) }
    val preview = selected?.let { options[it] }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.schedule_adjust)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                Text(taskLabel(task))
                options.forEach { (action, alternative) ->
                    val label = when (action) {
                        ScheduleAction.MOVE -> stringResource(R.string.schedule_move, dayLabel(LocalDate.parse(alternative.effectiveDate)))
                        ScheduleAction.SHORTEN -> stringResource(R.string.schedule_shorten, alternative.targetMinutes ?: 0)
                        ScheduleAction.WALK -> stringResource(R.string.schedule_swap, alternative.targetMinutes ?: 0)
                        ScheduleAction.SKIP -> stringResource(R.string.coach_task_action_skip)
                    }
                    ExpressiveFilterChip(label, action == selected, { selected = action })
                }
                if (selected == ScheduleAction.SKIP) Text(stringResource(R.string.schedule_skip_hint))
                else if (preview != null) TaskSummary(preview)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    open = false
                    if (preview != null) selected?.let { revise(task.taskId, it, preview) }
                },
                enabled = preview != null && !saving,
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
            ) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { open = false }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
