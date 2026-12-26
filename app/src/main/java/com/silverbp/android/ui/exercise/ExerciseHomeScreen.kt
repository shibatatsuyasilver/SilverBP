package com.silverbp.android.ui.exercise

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Rowing
import androidx.compose.material.icons.filled.Stairs
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.analytics.toBpSession
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseMath
import com.silverbp.android.exercise.RunState
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.strength.StrengthWorkoutSession
import com.silverbp.android.ui.achievements.MedalUnlockBannerHost
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.components.ExerciseTrendsCard
import com.silverbp.android.ui.exercise.components.MedalShowcaseCard
import com.silverbp.android.ui.exercise.components.RecentSessionsCard
import com.silverbp.android.ui.exercise.components.TodayStepsCard
import com.silverbp.android.ui.strength.StrengthRecoveryCard
import com.silverbp.android.ui.theme.AppMotion
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sub-sections of the training hub hosted inside the Exercise tab. */
private enum class HubSection(val labelRes: Int, val icon: ImageVector) {
    Plan(R.string.hub_section_plan, Icons.Filled.CalendarMonth),
    Library(R.string.hub_section_library, Icons.AutoMirrored.Filled.List),
    History(R.string.hub_section_history, Icons.Filled.History),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExerciseHomeScreen(
    onStartSession: () -> Unit,
    onStartStrengthSession: () -> Unit,
    onOpenTemplates: () -> Unit,
    onCaptureMachine: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenHistory: () -> Unit = {},
    onOpenMedals: () -> Unit,
    onOpenSummary: () -> Unit,
    onMeasureBp: () -> Unit = {},
    onOpenBpInsights: () -> Unit = {},
    onTraining: () -> Unit = {},
    onOpenSchedule: () -> Unit = {},
    vm: ExerciseHomeViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableIntStateOf(0) }

    val recoverable by vm.recoverable.collectAsStateWithLifecycle()
    // 還原檢查點同樣需要精確位置權限,否則前景服務在 Android 14+ 會崩潰。
    // 重用 Start 流程的權限請求,缺少時請求後再還原;使用者拒絕則保留檢查點。
    val (recoverPerm, requestRecoverPerm) = rememberExercisePermissionState()

    LifecycleResumeEffect(Unit) {
        ServiceLocator.achievementStore.launchRefresh()
        vm.refreshWeekSteps()
        vm.checkRecoverable()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = { AppTopBar(title = stringResource(R.string.tab_exercise)) },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(Modifier.fillMaxSize()) {
                if (recoverable != null) {
                    // Finished 檢查點:運動已停止、只差摘要頁儲存就被殺 — 不需重新
                    // 追蹤,因此不請求位置權限,直接還原並導向摘要頁儲存或捨棄。
                    val finished = recoverable!!.runState == RunState.Finished
                    Box(Modifier.padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.itemGap)) {
                        RecoverSessionCard(
                            // 缺精確位置權限時先請求;授權後才還原並開啟運動畫面,
                            // 拒絕則 onReady 不觸發,檢查點原封不動留待重試。
                            locationDenied = !finished && recoverPerm.locationDenied,
                            onResume = {
                                if (finished) {
                                    vm.resumeRecoverable()
                                    onOpenSummary()
                                } else {
                                    requestRecoverPerm {
                                        vm.resumeRecoverable()
                                        onStartSession()
                                    }
                                }
                            },
                            onDiscard = vm::discardRecoverable,
                            onOpenSettings = recoverPerm::openAppSettings,
                        )
                    }
                }

                SegmentedControl(
                    options = HubSection.entries.map { stringResource(it.labelRes) },
                    selectedIndex = section,
                    onSelect = { section = it },
                    leadingIcons = HubSection.entries.map { it.icon },
                    modifier = Modifier.padding(
                        horizontal = AppSpacing.screenH,
                        vertical = AppSpacing.itemGap,
                    ),
                )

                when (HubSection.entries[section]) {
                    HubSection.Plan -> PlanSection(
                        onTraining = onTraining,
                        onOpenSchedule = onOpenSchedule,
                        state = state,
                        vm = vm,
                        onStartSession = onStartSession,
                        onOpenTemplates = onOpenTemplates,
                        onStartStrengthSession = onStartStrengthSession,
                        onCaptureMachine = onCaptureMachine,
                        onOpenMedals = onOpenMedals,
                        onMeasureBp = onMeasureBp,
                        onOpenBpInsights = onOpenBpInsights,
                    )
                    HubSection.Library -> StrengthLibrarySection(
                        onOpenTemplates = onOpenTemplates,
                        onStartStrengthSession = onStartStrengthSession,
                        onMeasureBp = onMeasureBp,
                    )
                    HubSection.History -> HistorySection(
                        state = state,
                        onStartStrengthSession = onStartStrengthSession,
                        onOpenDetail = onOpenDetail,
                        onOpenHistory = onOpenHistory,
                        onMeasureBp = onMeasureBp,
                        onOpenBpInsights = onOpenBpInsights,
                    )
                }
            }

            MedalUnlockBannerHost(
                onTap = onOpenMedals,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

@Composable
private fun RecoverSessionCard(
    locationDenied: Boolean,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    StandardCard(title = stringResource(R.string.exercise_recover_title)) {
        Text(
            stringResource(R.string.exercise_recover_body),
            style = MaterialTheme.typography.bodyMedium,
        )
        // 使用者已拒絕位置權限:無法還原 GPS 紀錄,引導至系統設定。
        if (locationDenied) {
            Text(
                stringResource(R.string.exercise_recover_location_denied),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            ExpressiveSecondaryButton(
                text = stringResource(R.string.exercise_discard),
                onClick = onDiscard,
                modifier = Modifier.weight(1f),
            )
            if (locationDenied) {
                ExpressivePrimaryButton(
                    text = stringResource(R.string.exercise_settings_open_app_settings),
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f),
                )
            } else {
                ExpressivePrimaryButton(
                    text = stringResource(R.string.exercise_resume),
                    onClick = onResume,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PlanSection(
    onTraining: () -> Unit,
    onOpenSchedule: () -> Unit,
    state: ExerciseHomeUiState,
    vm: ExerciseHomeViewModel,
    onOpenTemplates: () -> Unit,
    onStartStrengthSession: () -> Unit,
    onStartSession: () -> Unit,
    onCaptureMachine: () -> Unit,
    onOpenMedals: () -> Unit,
    onMeasureBp: () -> Unit,
    onOpenBpInsights: () -> Unit,
) {
    val (perm, requestPerm) = rememberExercisePermissionState()
    val safety = rememberTrainingSafety()
    val achievementState by ServiceLocator.achievementStore.state.collectAsStateWithLifecycle()
    val settings by ServiceLocator.userSettings.flow
        .collectAsStateWithLifecycle(initialValue = UserSettings())
    var selectedKind by rememberSaveable { mutableStateOf(ActivityKind.Walking) }
    var showGate by rememberSaveable { mutableStateOf(false) }
    if (showGate) {
        WorkoutBpGateDialog(
            activity = selectedKind,
            onProceed = { clearance, preId ->
                showGate = false
                ServiceLocator.exerciseController.start(clearance, preId)
                onStartSession()
            },
            onMeasure = onMeasureBp,
            onDismiss = { showGate = false },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(AppSpacing.tabContentPadding),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        WorkoutSafetyBanner(safety, onMeasureBp)
        StrengthEntry(onOpenTemplates, onStartStrengthSession, onMeasureBp)
        StandardCard(
            title = stringResource(R.string.hub_start_exercise),
            cornerRadius = AppSpacing.heroCorner,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            CardioKindGrid(selected = selectedKind, onSelect = { selectedKind = it })
            ExpressivePrimaryButton(
                text = stringResource(R.string.hub_start_exercise),
                icon = Icons.Filled.PlayArrow,
                fillWidth = true,
                enabled = safety.canStart(selectedKind),
                onClick = { requestPerm { showGate = true } },
            )
        }

        // Log a finished gym-machine workout by photographing its console (OCR).
        MachineCaptureCard(onClick = onCaptureMachine)
        com.silverbp.android.ui.training.TrainingLink(onTraining)
        BpInsightsButton(onOpenBpInsights)

        val personalized by ServiceLocator.coachRepository.personalized.collectAsStateWithLifecycle(initialValue = false)
        if (personalized) {
            ExpressiveSecondaryButton(stringResource(R.string.schedule_title), onOpenSchedule, fillWidth = true)
        } else if (safety.canProgress) TodayTaskCard(state = state)

        if (perm.locationDenied || !perm.hasFineLocation) {
            PermissionHint(
                denied = perm.locationDenied,
                onOpenSettings = perm::openAppSettings,
            )
        }

        TodayStepsCard(
            todaySteps = achievementState.stats.todaySteps,
            dailyGoal = settings.dailyStepGoal,
        )

        MedalShowcaseCard(
            state = achievementState,
            onViewAll = onOpenMedals,
        )

        ExerciseTrendsCard(
            state = state,
            onSelectRange = vm::setRange,
        )
    }
}

@Composable
private fun TodayTaskCard(state: ExerciseHomeUiState) {
    StandardCard(contentPadding = 0.dp) {
        Row(verticalAlignment = Alignment.Bottom) {
            val task = state.todayExerciseTask
            Column(
                modifier = Modifier.weight(1f).padding(AppSpacing.cardPadding),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
            ) {
                Text(stringResource(R.string.hub_today_task_title), style = MaterialTheme.typography.titleMedium)
                if (task != null) {
                    Text(task.title, style = MaterialTheme.typography.headlineSmall)
                    task.targetValue?.let { v ->
                        Text(
                            stringResource(R.string.hub_today_task_minutes, v.toInt()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        stringResource(if (state.hasPlan) R.string.hub_today_task_rest else R.string.hub_today_task_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (task != null && LocalDensity.current.fontScale <= 1.2f) {
                TaskLandscape()
            }
        }
    }
}

/** A small decorative sunrise in the unused space beside the daily goal. */
@Composable
private fun TaskLandscape() {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxWidth(0.36f).height(108.dp)) {
        val w = size.width
        val h = size.height
        drawCircle(colors.tertiary, w * 0.15f, Offset(w * 0.63f, h * 0.34f))
        fun hill(start: Float, end: Float) = Path().apply {
            moveTo(start * w, h)
            cubicTo(w * 0.44f, h * end, w * 0.75f, h * (end + 0.35f), w, h * end)
            lineTo(w, h)
            close()
        }
        drawPath(hill(0f, 0.32f), colors.primaryContainer)
        drawPath(hill(0.06f, 0.47f), colors.primary.copy(alpha = 0.4f))
        drawPath(hill(0.26f, 0.65f), colors.primary)
        val trail = Path().apply {
            moveTo(0.48f * w, h)
            cubicTo(w, h * 0.8f, w * 0.28f, h * 0.88f, w * 0.62f, h * 0.7f)
        }
        drawPath(trail, colors.onPrimary, style = Stroke(width = 3.dp.toPx()))
    }
}

/** Entry card for logging a gym-machine workout from a console photo (OCR). */
@Composable
private fun MachineCaptureCard(onClick: () -> Unit) {
    StandardCard(onClick = onClick, contentPadding = AppSpacing.compactCardPadding) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PhotoCamera,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.machine_card_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(R.string.machine_card_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Selection is independent of the start action. */
@Composable
private fun CardioKindGrid(selected: ActivityKind, onSelect: (ActivityKind) -> Unit) {
    // Explicit order to match the design: 步行 / 健走 / 跑步 / 腳踏車.
    val kinds = listOf(
        ActivityKind.Walking,
        ActivityKind.BriskWalking,
        ActivityKind.Running,
        ActivityKind.Cycling,
    )
    val columns = if (LocalDensity.current.fontScale > 1.25f) 1 else 2
    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        kinds.chunked(columns).forEach { rowKinds ->
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                rowKinds.forEach { kind ->
                    CardioKindTile(
                        kind = kind,
                        selected = selected == kind,
                        onClick = { onSelect(kind) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CardioKindTile(
    kind: ActivityKind,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalSilverBpColors.current
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val container by animateColorAsState(
        targetValue = if (selected) palette.normalContainer else colors.surfaceVariant,
        animationSpec = AppMotion.springDefault(),
        label = "cardioTileContainer",
    )
    Box(
        modifier = modifier
            .fillMaxHeight()
            .heightIn(min = 65.dp)
            .clip(shape)
            .background(container)
            .then(if (selected) Modifier.border(2.dp, palette.normal, shape) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = AppSpacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            Icon(
                iconForKind(kind),
                contentDescription = null,
                tint = if (selected) palette.normal else colors.primary,
                modifier = Modifier.size(28.dp),
            )
            Text(
                stringResource(labelResForKind(kind)),
                color = if (selected) palette.normal else colors.onSurface,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (selected) {
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).size(16.dp),
                tint = palette.normal,
            )
        }
    }
}

@Composable
private fun BpInsightsButton(onClick: () -> Unit) {
    ExpressiveSecondaryButton(
        text = stringResource(R.string.bpworkout_insights_title),
        icon = Icons.Filled.BarChart,
        fillWidth = true,
        onClick = onClick,
    )
}

@Composable
private fun HistorySection(
    state: ExerciseHomeUiState,
    onStartStrengthSession: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenHistory: () -> Unit,
    onMeasureBp: () -> Unit,
    onOpenBpInsights: () -> Unit,
) {
    val engine = rememberWorkoutBpEngine()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = AppSpacing.tabContentPadding,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                StrengthRecoveryCard(onStartStrengthSession, onMeasureBp)
                BpInsightsButton(onOpenBpInsights)
            }
        }
        item {
            Text(
                stringResource(R.string.hub_history_cardio),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        item {
            RecentSessionsCard(
                sessions = state.recent,
                onSessionClick = { onOpenDetail(it.id.toString()) },
            ) { session ->
                if (engine != null) SavedWorkoutBpContent(session.toBpSession(), engine, onMeasureBp)
            }
        }
        if (state.allCount > state.recent.size) {
            item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    TextButton(onClick = onOpenHistory, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                        Text(stringResource(R.string.exercise_history_view_all, state.allCount))
                    }
                }
            }
        }
        item {
            Text(
                stringResource(R.string.hub_history_strength),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        if (state.strengthSessions.isEmpty()) {
            item {
                StandardCard {
                    Text(stringResource(R.string.hub_history_empty), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        items(state.strengthSessions, key = { it.id }) { session ->
            StandardCard {
                StrengthSessionRow(session)
                if (engine != null) SavedWorkoutBpContent(session.toBpSession(), engine, onMeasureBp)
            }
        }
    }
}

@Composable
private fun StrengthSessionRow(session: StrengthWorkoutSession) {
    val fmt = DateTimeFormatter
        .ofPattern("MM/dd HH:mm", Locale.TAIWAN)
        .withZone(ZoneId.systemDefault())
    val durationMs = (session.endedAt - session.startedAt).coerceAtLeast(0L)
    session.templateNameSnapshot?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Icon(Icons.Filled.FitnessCenter, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(
            fmt.format(Instant.ofEpochMilli(session.startedAt)),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            ExerciseMath.formatDuration(durationMs),
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

internal fun iconForKind(kind: ActivityKind): ImageVector = when (kind) {
    ActivityKind.Walking -> Icons.AutoMirrored.Filled.DirectionsWalk
    ActivityKind.Running -> Icons.AutoMirrored.Filled.DirectionsRun
    ActivityKind.BriskWalking -> Icons.AutoMirrored.Filled.DirectionsWalk
    ActivityKind.Cycling -> Icons.AutoMirrored.Filled.DirectionsBike
    ActivityKind.Treadmill -> Icons.AutoMirrored.Filled.DirectionsRun
    ActivityKind.IndoorBike -> Icons.AutoMirrored.Filled.DirectionsBike
    ActivityKind.Elliptical -> Icons.Filled.FitnessCenter
    ActivityKind.Rower -> Icons.Filled.Rowing
    ActivityKind.StairClimber -> Icons.Filled.Stairs
}

internal fun labelResForKind(kind: ActivityKind): Int = when (kind) {
    ActivityKind.Walking -> R.string.exercise_kind_walking
    ActivityKind.Running -> R.string.exercise_kind_running
    ActivityKind.BriskWalking -> R.string.exercise_kind_brisk_walking
    ActivityKind.Cycling -> R.string.exercise_kind_cycling
    ActivityKind.Treadmill -> R.string.exercise_kind_treadmill
    ActivityKind.IndoorBike -> R.string.exercise_kind_indoor_bike
    ActivityKind.Elliptical -> R.string.exercise_kind_elliptical
    ActivityKind.Rower -> R.string.exercise_kind_rower
    ActivityKind.StairClimber -> R.string.exercise_kind_stair_climber
}

@Composable
private fun PermissionHint(denied: Boolean, onOpenSettings: () -> Unit) {
    StandardCard(title = stringResource(R.string.exercise_location_permission_title)) {
        Text(
            if (denied) stringResource(R.string.exercise_location_denied)
            else stringResource(R.string.exercise_location_permission_body),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (denied) {
            ExpressiveSecondaryButton(
                text = stringResource(R.string.exercise_settings_open_app_settings),
                onClick = onOpenSettings,
            )
        }
    }
}
