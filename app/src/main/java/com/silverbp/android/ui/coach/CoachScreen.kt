package com.silverbp.android.ui.coach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.ui.coach.components.ModuleCard
import com.silverbp.android.ui.coach.components.NarrationBlock
import com.silverbp.android.ui.coach.components.TodayTaskCard
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.ui.exercise.WorkoutBpGateDialog
import com.silverbp.android.ui.exercise.WorkoutSafetyBanner
import com.silverbp.android.ui.exercise.rememberExercisePermissionState
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.training.TrainingLink
import com.silverbp.android.ui.training.WeeklyCoachCard
import com.silverbp.android.ui.training.WeeklyTrainingViewModel
import com.silverbp.android.ui.training.weeklyState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoachScreen(
    onTraining: () -> Unit = {},
    onOpenSchedule: () -> Unit = {},
    onOpenReview: () -> Unit = {},
    onStartStrengthSession: () -> Unit = {},
    onOpenWeeklyReport: () -> Unit = {},
    onOpenWeeklyPlan: () -> Unit = {},
    onOpenLogDiet: () -> Unit = {},
    onOpenLogSleep: () -> Unit = {},
    onOpenLogMedication: () -> Unit = {},
    onStartExercise: () -> Unit = {},
    onMeasureBp: () -> Unit = {},
    vm: CoachViewModel = viewModel(),
    onVoice: () -> Unit = {},
    onXaiSettings: () -> Unit = {},
    onMembers: () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val training = viewModel<WeeklyTrainingViewModel>()
    val weekly = training.weeklyState()
    val personalized = (weekly.overview?.snapshot?.profile?.assessmentVersion ?: 0) > 0
    val safety by vm.safety.collectAsStateWithLifecycle()

    // Re-pull HC sleep/nutrition each time the Coach tab is shown, so data
    // logged overnight appears without a full app restart.
    LifecycleResumeEffect(Unit) {
        vm.refreshHealthConnectBackfills()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            AppTopBar(title = stringResource(R.string.coach_screen_title))
        },
    ) { padding ->
        when (val s = state) {
            CoachUiState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            is CoachUiState.Ready -> ReadyContent(
                state = if (personalized) s.copy(modules = s.modules.filterNot { it.moduleKey == ModuleKey.Exercise }) else s,
                today = {
                    WeeklyCoachCard(
                        onOpenSchedule, onOpenReview, onMeasureBp, onStartExercise, onStartStrengthSession, training, weekly,
                    ) {
                        LegacyExercise(s, safety, onMeasureBp, onStartExercise)
                        if (safety == TrainingSafety.Allow && !s.todayTask.safetyHold) {
                            NarrationBlock(
                                controller = vm.feedback,
                                request = remember(s.task) { vm.narrator.dailyTask(s.task) },
                            )
                        }
                    }
                },
                voice = { CoachVoiceEntry(onVoice, onXaiSettings, onMembers) },
                onTraining = onTraining,
                onOpenWeeklyReport = onOpenWeeklyReport,
                onOpenWeeklyPlan = onOpenWeeklyPlan,
                onOpenLogDiet = onOpenLogDiet,
                onOpenLogSleep = onOpenLogSleep,
                onOpenLogMedication = onOpenLogMedication,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            )
        }
    }
}

@Composable
private fun ReadyContent(
    state: CoachUiState.Ready,
    today: @Composable () -> Unit,
    voice: @Composable () -> Unit,
    onTraining: () -> Unit,
    onOpenWeeklyReport: () -> Unit,
    onOpenWeeklyPlan: () -> Unit,
    onOpenLogDiet: () -> Unit,
    onOpenLogSleep: () -> Unit,
    onOpenLogMedication: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(AppSpacing.tabContentPadding),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        today()
        voice()
        TrainingLink(onTraining)

        // Switch to one column before scaled labels would crowd the goal rings.
        val config = LocalConfiguration.current
        val columnCount = if (config.screenWidthDp >= 360 * config.fontScale) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap)) {
            Text(
                stringResource(R.string.coach_modules_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = AppSpacing.tight, top = AppSpacing.tight),
            )
            state.modules.chunked(columnCount).forEach { rowPair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
                ) {
                    rowPair.forEach { row ->
                        ModuleCard(
                            row = row,
                            modifier = Modifier.weight(1f),
                            onTap = when (row.moduleKey) {
                                ModuleKey.Diet -> onOpenLogDiet
                                ModuleKey.Sleep -> onOpenLogSleep
                                ModuleKey.Medication -> onOpenLogMedication
                                ModuleKey.Exercise -> null // Exercise has its own dedicated tab.
                            },
                        )
                    }
                    // Keep a lone trailing tile aligned left in a 2-column grid.
                    if (rowPair.size < columnCount) {
                        Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // 本週計畫 / 報告 grouped into one card-surface action block so the two
        // weekly entry points read as a cohesive unit with generous touch targets.
        // No title — the two labelled buttons are self-describing, and a heading
        // here would duplicate the WeeklyProgressCard's "本週趨勢" directly above.
        StandardCard {
            ExpressiveSecondaryButton(
                text = stringResource(R.string.coach_view_weekly_plan),
                onClick = onOpenWeeklyPlan,
                icon = Icons.Filled.Description,
                fillWidth = true,
            )
            ExpressiveSecondaryButton(
                text = stringResource(R.string.coach_view_weekly_report),
                onClick = onOpenWeeklyReport,
                icon = Icons.Filled.BarChart,
                fillWidth = true,
            )
        }
    }
}

/** Available only before the device owner confirms a personal training profile. */
@Composable
private fun LegacyExercise(
    state: CoachUiState.Ready,
    safety: TrainingSafety,
    onMeasureBp: () -> Unit,
    onStartExercise: () -> Unit,
) {
    val (_, requestPerm) = rememberExercisePermissionState()
    var showGate by rememberSaveable { mutableStateOf(false) }
    if (showGate) {
        WorkoutBpGateDialog(
            activity = ActivityKind.Walking,
            onProceed = { clearance, preId ->
                showGate = false
                ServiceLocator.exerciseController.start(clearance, preId)
                onStartExercise()
            },
            onMeasure = onMeasureBp,
            onDismiss = { showGate = false },
        )
    }

    val walk = { requestPerm { showGate = true } }
    WorkoutSafetyBanner(safety, onMeasureBp)
    if (safety == TrainingSafety.Allow) {
        TodayTaskCard(task = state.todayTask, onStartExercise = walk)
    } else if (safety.canStart(ActivityKind.Walking) && !state.todayTask.safetyHold &&
        !state.todayTask.completed && !state.todayTask.isRestDay
    ) {
        ExpressiveSecondaryButton(
            text = stringResource(R.string.training_gate_light),
            onClick = walk,
            fillWidth = true,
        )
    }
}
