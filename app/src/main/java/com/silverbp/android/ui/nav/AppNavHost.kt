package com.silverbp.android.ui.nav

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exercise.RunState
import com.silverbp.android.legal.CURRENT_PRIVACY_POLICY_VERSION
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.ui.achievements.MedalsScreen
import com.silverbp.android.ui.backup.BackupScreen
import com.silverbp.android.ui.backup.BackupViewModel
import com.silverbp.android.ui.backup.RestorePreviewScreen
import com.silverbp.android.ui.backup.RestoreResultScreen
import com.silverbp.android.ui.calendar.MeasurementCalendarScreen
import com.silverbp.android.ui.capture.CaptureScreen
import com.silverbp.android.ui.capture.GlucoseCaptureScreen
import com.silverbp.android.ui.capture.WeightCaptureScreen
import com.silverbp.android.ui.care.CareDashboardScreen
import com.silverbp.android.ui.care.FamilyCareScreen
import com.silverbp.android.ui.chat.ChatScreen
import com.silverbp.android.ui.coach.CoachLogDietScreen
import com.silverbp.android.ui.coach.CoachLogMedicationScreen
import com.silverbp.android.ui.coach.CoachLogSleepScreen
import com.silverbp.android.ui.coach.CoachScreen
import com.silverbp.android.ui.coach.CoachVoiceScreen
import com.silverbp.android.ui.coach.CoachWeeklyPlanScreen
import com.silverbp.android.ui.coach.CoachWeeklyReportScreen
import com.silverbp.android.ui.coach.MedicationEditScreen
import com.silverbp.android.ui.coach.MedicationManageScreen
import com.silverbp.android.ui.coach.MedicationTimelineScreen
import com.silverbp.android.ui.coach.rememberCoachVoiceEntry
import com.silverbp.android.ui.confirm.ConfirmGlucoseScreen
import com.silverbp.android.ui.confirm.ConfirmReadingScreen
import com.silverbp.android.ui.confirm.ConfirmReadingViewModel
import com.silverbp.android.ui.confirm.ConfirmWeightScreen
import com.silverbp.android.ui.confirm.MeasurementBackfill
import com.silverbp.android.ui.data.DataHubScreen
import com.silverbp.android.ui.exchange.CsvExportScreen
import com.silverbp.android.ui.exchange.CsvImportScreen
import com.silverbp.android.ui.exercise.ExerciseDetailScreen
import com.silverbp.android.ui.exercise.ExerciseHistoryScreen
import com.silverbp.android.ui.exercise.ExerciseHomeScreen
import com.silverbp.android.ui.exercise.ExerciseSessionScreen
import com.silverbp.android.ui.exercise.ExerciseSummaryScreen
import com.silverbp.android.ui.exercise.ExerciseSummaryViewModel
import com.silverbp.android.ui.exercise.POST
import com.silverbp.android.ui.exercise.WorkoutBpDraft
import com.silverbp.android.ui.exercise.WorkoutBpInsightsScreen
import com.silverbp.android.ui.exercise.machine.MachineCaptureScreen
import com.silverbp.android.ui.exercise.machine.MachineConfirmScreen
import com.silverbp.android.ui.history.DateRange
import com.silverbp.android.ui.member.MemberManagementScreen
import com.silverbp.android.ui.measurement.BpSessionScreen
import com.silverbp.android.ui.measurement.BpSessionViewModel
import com.silverbp.android.ui.nutrition.BarcodeScanScreen
import com.silverbp.android.ui.nutrition.NutritionConfirmScreen
import com.silverbp.android.ui.nutrition.NutritionScreen
import com.silverbp.android.ui.onboarding.LinkAccountScreen
import com.silverbp.android.ui.onboarding.OnboardingModelScreen
import com.silverbp.android.ui.onboarding.OnboardingNicknameScreen
import com.silverbp.android.ui.settings.SettingsScreen
import com.silverbp.android.ui.strength.TemplateEditorScreen
import com.silverbp.android.ui.strength.TemplateListScreen
import com.silverbp.android.ui.strength.WorkoutSessionScreen
import com.silverbp.android.ui.strength.WorkoutSummaryScreen
import com.silverbp.android.ui.strength.WorkoutSummaryViewModel
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.FabShape
import com.silverbp.android.ui.today.TodayScreen
import java.time.LocalDate

private fun confirmationArguments(idArg: String) = listOf(
    navArgument(idArg) { type = NavType.StringType },
    navArgument(Routes.ARG_BACKFILL_DATE) { type = NavType.StringType; nullable = true },
    navArgument(Routes.ARG_BACKFILL_MEMBER) { type = NavType.StringType; nullable = true },
)

private fun NavBackStackEntry.backfill(id: String?) = MeasurementBackfill.fromArgs(
    id,
    arguments?.getString(Routes.ARG_BACKFILL_DATE),
    arguments?.getString(Routes.ARG_BACKFILL_MEMBER),
)

/** Return to the originating day or session when editing its raw readings. */
private fun NavHostController.finishMeasurement() {
    when (previousBackStackEntry?.destination?.route) {
        Routes.MEASUREMENT_CALENDAR, Routes.BP_SESSION -> popBackStack()
        else -> popBackStack(Routes.HOME, inclusive = false)
    }
}

/** Analysis, schedule and review can link back to the screen that opened them. */
private fun NavHostController.openTraining(route: String) {
    if (previousBackStackEntry?.destination?.route == route) popBackStack() else navigate(route)
}

private fun NavHostController.openCoachVoice() = navigate(Routes.COACH_VOICE) { launchSingleTop = true }
private fun NavHostController.openXaiSettings() = navigate(Routes.SETTINGS_XAI) { launchSingleTop = true }

private const val WORKOUT_BP_RESULT = "workoutBpReadingId"

/** A measured post reading takes precedence over a previous draft selection, including an unlink. */
@Composable
private fun ConsumePostMeasurement(entry: NavBackStackEntry, pairing: WorkoutBpDraft?) {
    val result by entry.savedStateHandle.getStateFlow<String?>(WORKOUT_BP_RESULT, null).collectAsStateWithLifecycle()
    LaunchedEffect(result) {
        result?.let {
            pairing?.select(POST, it)
            entry.savedStateHandle[WORKOUT_BP_RESULT] = null
        }
    }
}

@Composable
fun AppNavHost() {
    val rootNav = rememberNavController()
    val context = LocalContext.current
    fun finishWorkout(pairing: WorkoutBpDraft?) {
        if (pairing?.pairingSkipped == true) {
            Toast.makeText(context, R.string.bpworkout_pairing_skipped, Toast.LENGTH_LONG).show()
        }
        // Return to the launching routine or schedule so the new credit is visible.
        val destination = when (val route = rootNav.previousBackStackEntry?.destination?.route) {
            Routes.STRENGTH_TEMPLATES, Routes.TRAINING_SCHEDULE -> route
            else -> Routes.HOME
        }
        rootNav.popBackStack(destination, inclusive = false)
    }

    val rootSettings by ServiceLocator.userSettings.flow.collectAsStateWithLifecycle(initialValue = null)

    // First-launch gate: when DataStore reports didOnboard == false OR the user
    // hasn't accepted the current privacy policy version, push the onboarding
    // screen on top of HOME and clear HOME so back-press exits the app instead
    // of revealing an un-onboarded HOME. Once both flags are satisfied,
    // nothing happens here on re-launch.
    val needsOnboarding: Boolean? = rootSettings?.let {
        !it.didOnboard || it.acceptedPolicyVersion < CURRENT_PRIVACY_POLICY_VERSION
    }
    LaunchedEffect(needsOnboarding) {
        if (needsOnboarding == true) {
            rootNav.navigate(Routes.ONBOARDING) {
                popUpTo(Routes.HOME) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    // Chained second gate: once onboarding is satisfied, let the user pick how AI
    // photo-reading runs (on-device / cloud / AICore), pre-selecting what suits
    // this phone. One-time — the picker's escape hatch also sets pickedAiBackend,
    // so this never re-fires. Chained AFTER needsOnboarding so it never fires
    // while still un-onboarded.
    val needsModelChoice: Boolean? = rootSettings?.let {
        needsOnboarding == false && !it.pickedAiBackend
    }
    LaunchedEffect(needsModelChoice) {
        if (needsModelChoice == true) {
            rootNav.navigate(Routes.ONBOARDING_MODEL) {
                popUpTo(Routes.HOME) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    // Chained third gate (Phase 5): once onboarding AND the AI picker are
    // satisfied, prompt for a linked Google account so data is backed up to
    // Drive. Soft gate — a user who can't or won't sign in can tap 「稍後再說」,
    // which sets skippedGoogleLink so this never re-fires. Chained AFTER the
    // model choice so it never fires before the picker; once googleAccountEmail
    // is set it becomes false.
    val needsGoogleSignIn: Boolean? = rootSettings?.let {
        needsOnboarding == false && it.pickedAiBackend &&
            it.googleAccountEmail.isBlank() && !it.skippedGoogleLink
    }
    LaunchedEffect(needsGoogleSignIn) {
        if (needsGoogleSignIn == true) {
            rootNav.navigate(Routes.ONBOARDING_LINK) {
                popUpTo(Routes.HOME) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    // Gate precedence (issue #32): deep-link handling and the live-session
    // redirect below must yield to the onboarding / model-choice / Google-link
    // gates above so a gate is never bypassed or trapped. A gate is "pending"
    // while settings are still loading (rootSettings == null) or any gate wants
    // to navigate. While pending we neither collect deep links nor honour the
    // redirect; DeepLinkBus.replay = 1 retains a deep link that arrived during a
    // gate so the collector picks it up the moment gates clear.
    val gatePending: Boolean = rootSettings == null ||
        needsOnboarding == true ||
        needsModelChoice == true ||
        needsGoogleSignIn == true

    // Notification tap → navigate root-level sub-routes here; tab routes are
    // handled inside HomeWithTabs (inner nav). DeepLinkBus is a SharedFlow so
    // both layers receive each event. Keyed on gatePending: while a gate is
    // pending we don't subscribe at all (so the retained route stays buffered);
    // once gates clear the collector starts and the replayed route fires.
    LaunchedEffect(gatePending) {
        if (gatePending) return@LaunchedEffect
        DeepLinkBus.routes.collect { route ->
            when (route) {
                Routes.COACH_WEEKLY_REPORT,
                Routes.TRAINING_REVIEW,
                Routes.COACH_LOG_DIET,
                Routes.COACH_LOG_SLEEP,
                Routes.COACH_LOG_MEDICATION,
                Routes.EXERCISE_SESSION,
                Routes.EXERCISE_SUMMARY -> {
                    // Pop back to home first so the new screen overlays cleanly
                    // even if the user was deep in another modal.
                    rootNav.popBackStack(Routes.HOME, inclusive = false)
                    rootNav.navigate(route)
                    // Clear the retained route so a config-change re-subscribe
                    // doesn't replay and re-navigate to it.
                    DeepLinkBus.consume()
                }
            }
        }
    }

    // Reopening the app mid-run must land back on the live tracking map, not on
    // whatever tab the back stack happened to hold. Observe the *process* (not
    // per-activity) foreground transition via ProcessLifecycleOwner: on each
    // app-foreground, if a non-Finished session is live in the store and we're
    // not already on it, route there. A user with an active GPS session has long
    // since finished onboarding, so no gate check is needed. Cold start after a
    // kill is a no-op here (the store is empty until the notification deep-link
    // self-heals it), so this never fights the HOME start destination.
    // Hold the latest gatePending for the long-lived lifecycle observer below
    // (it's registered once on Unit, so a plain capture would go stale).
    val gatePendingForRedirect = rememberUpdatedState(gatePending)
    DisposableEffect(Unit) {
        val owner = ProcessLifecycleOwner.get()
        val observer = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_START) return@LifecycleEventObserver
            // Issue #32: never fight a pending gate — defer the redirect until
            // onboarding / model / Google-link gates are satisfied.
            if (gatePendingForRedirect.value) return@LifecycleEventObserver
            val live = ServiceLocator.exerciseLiveStore.flow.value ?: return@LifecycleEventObserver
            if (live.runState != RunState.Finished &&
                rootNav.currentDestination?.route != Routes.EXERCISE_SESSION
            ) {
                rootNav.popBackStack(Routes.HOME, inclusive = false)
                rootNav.navigate(Routes.EXERCISE_SESSION)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    NavHost(navController = rootNav, startDestination = Routes.HOME) {
        composable(Routes.HOME) { HomeWithTabs(rootNav, gatePending) }
        composable(
            Routes.MEASUREMENT_CALENDAR,
            arguments = listOf(
                navArgument(Routes.ARG_CALENDAR_TYPE) { type = NavType.StringType },
                navArgument(Routes.ARG_CALENDAR_WEEK) { type = NavType.BoolType; defaultValue = false },
                navArgument(Routes.ARG_CALENDAR_DAY) { type = NavType.StringType; nullable = true },
            ),
        ) { entry ->
            val args = requireNotNull(entry.arguments)
            MeasurementCalendarScreen(
                initialType = ReadingType.valueOf(requireNotNull(args.getString(Routes.ARG_CALENDAR_TYPE))),
                initialDate = args.getString(Routes.ARG_CALENDAR_DAY)?.let { LocalDate.parse(it) },
                thisWeek = args.getBoolean(Routes.ARG_CALENDAR_WEEK),
                onBack = { rootNav.popBackStack() },
                onManageMembers = { rootNav.navigate(Routes.MEMBER_MANAGE) },
                onAdd = { type, date, member ->
                    rootNav.navigate(Routes.measurementBackfill(type, date, member))
                },
                onEdit = { type, id ->
                    rootNav.navigate(
                        when (type) {
                            ReadingType.Bp -> Routes.confirmEdit(id)
                            ReadingType.Glucose -> Routes.glucoseConfirmEdit(id)
                            ReadingType.Weight -> Routes.weightConfirmEdit(id)
                        },
                    )
                },
            )
        }
        composable(Routes.ONBOARDING) {
            OnboardingNicknameScreen(
                onCompleted = {
                    rootNav.navigate(Routes.HOME) {
                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable(Routes.ONBOARDING_MODEL) {
            OnboardingModelScreen(
                onCompleted = {
                    rootNav.navigate(Routes.HOME) {
                        popUpTo(Routes.ONBOARDING_MODEL) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable(Routes.ONBOARDING_LINK) {
            LinkAccountScreen(
                onLinked = {
                    rootNav.navigate(Routes.HOME) {
                        popUpTo(Routes.ONBOARDING_LINK) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }
        composable(
            Routes.BP_SESSION,
            arguments = listOf(navArgument(Routes.ARG_BP_SESSION_MEMBER) { type = NavType.StringType }),
        ) { entry ->
            BpSessionScreen(
                onBack = { rootNav.popBackStack() },
                onRecord = { manual ->
                    if (rootNav.currentBackStackEntry == entry) {
                        rootNav.navigate(if (manual) Routes.bpSessionConfirm(false) else Routes.BP_SESSION_CAPTURE)
                    }
                },
                onEdit = { id -> rootNav.navigate(Routes.confirmEdit(id)) },
            )
        }
        // Keep the step on the session entry. Navigation restores that entry and its
        // SavedStateHandle even if Android restarts directly in capture or confirmation.
        composable(Routes.BP_SESSION_CAPTURE) { entry ->
            val parent = remember(entry) { rootNav.getBackStackEntry(Routes.BP_SESSION) }
            val session = viewModel<BpSessionViewModel>(parent)
            val step = session.pendingStep
            if (step == null) {
                LaunchedEffect(entry) { rootNav.popBackStack(Routes.BP_SESSION, false) }
            } else {
                fun confirm(draft: Boolean) {
                    if (rootNav.currentBackStackEntry == entry) rootNav.navigate(Routes.bpSessionConfirm(draft))
                }
                CaptureScreen(
                    sessionStep = step,
                    onCaptured = { confirm(true) },
                    onManualEntry = { confirm(false) },
                    onClose = { rootNav.popBackStack() },
                )
            }
        }
        composable(
            Routes.BP_SESSION_CONFIRM,
            arguments = listOf(navArgument(Routes.ARG_READING_ID) { type = NavType.StringType }),
        ) { entry ->
            val parent = remember(entry) { rootNav.getBackStackEntry(Routes.BP_SESSION) }
            val session = viewModel<BpSessionViewModel>(parent)
            val step = session.pendingStep
            if (step == null) {
                LaunchedEffect(entry) { rootNav.popBackStack(Routes.BP_SESSION, false) }
            } else {
                ConfirmReadingScreen(
                    readingIdArg = entry.arguments?.getString(Routes.ARG_READING_ID),
                    sessionStep = step,
                    onSaved = {
                        session.acknowledge(step.sequence)
                        rootNav.popBackStack(Routes.BP_SESSION, false)
                    },
                    onCancel = { rootNav.popBackStack() },
                )
            }
        }
        // Keep the originating workout entry and the family switcher untouched.
        composable(Routes.WORKOUT_BP_CAPTURE) { entry ->
            fun confirm(draft: Boolean) {
                if (rootNav.currentBackStackEntry == entry) rootNav.navigate(Routes.workoutBpConfirm(draft))
            }
            CaptureScreen(
                workout = true,
                onCaptured = { confirm(true) },
                onManualEntry = { confirm(false) },
                onClose = { rootNav.popBackStack() },
            )
        }
        composable(
            Routes.WORKOUT_BP_CONFIRM,
            arguments = listOf(navArgument(Routes.ARG_READING_ID) { type = NavType.StringType }),
        ) { entry ->
            val vm: ConfirmReadingViewModel = viewModel()
            ConfirmReadingScreen(
                readingIdArg = entry.arguments?.getString(Routes.ARG_READING_ID),
                vm = vm,
                workout = true,
                onSaved = {
                    if (rootNav.currentBackStackEntry == entry) {
                        val id = vm.savedWorkoutReadingId
                        rootNav.popBackStack(Routes.WORKOUT_BP_CAPTURE, inclusive = true)
                        val origin = rootNav.currentBackStackEntry
                        if (origin != null && origin.destination.route in
                            listOf(Routes.EXERCISE_SUMMARY, Routes.STRENGTH_SUMMARY)
                        ) {
                            origin.savedStateHandle[WORKOUT_BP_RESULT] = id
                        }
                    }
                },
                onCancel = { rootNav.popBackStack() },
            )
        }
        composable(Routes.CAPTURE) {
            CaptureScreen(
                onCaptured = { readingId -> rootNav.navigate(Routes.confirmEdit(readingId)) },
                onManualEntry = { rootNav.navigate(Routes.CONFIRM_NEW) },
                onClose = { rootNav.popBackStack() }
            )
        }
        composable(
            Routes.confirmationPattern(Routes.CONFIRM, Routes.ARG_READING_ID),
            arguments = confirmationArguments(Routes.ARG_READING_ID),
        ) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_READING_ID)
            ConfirmReadingScreen(
                readingIdArg = id,
                backfill = entry.backfill(id),
                onSaved = rootNav::finishMeasurement,
                onCancel = { rootNav.popBackStack() }
            )
        }
        // Blood-glucose capture → confirm (v19). Mirrors the BP CAPTURE/CONFIRM
        // pair: a single confirm pattern handles "new" (manual), "draft" (staged
        // camera read), and an existing-id edit; the screen's initWith routes them.
        composable(Routes.GLUCOSE_CAPTURE) {
            GlucoseCaptureScreen(
                onAnalyzed = {
                    rootNav.navigate(Routes.GLUCOSE_CONFIRM_DRAFT) {
                        popUpTo(Routes.GLUCOSE_CAPTURE) { inclusive = true }
                    }
                },
                onBack = { rootNav.popBackStack() },
            )
        }
        composable(
            Routes.confirmationPattern(Routes.GLUCOSE_CONFIRM, Routes.ARG_GLUCOSE_ID),
            arguments = confirmationArguments(Routes.ARG_GLUCOSE_ID),
        ) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_GLUCOSE_ID)
            ConfirmGlucoseScreen(
                readingIdArg = id,
                backfill = entry.backfill(id),
                onSaved = rootNav::finishMeasurement,
                onCancel = { rootNav.popBackStack() },
            )
        }
        // Body-weight scale-display capture → confirm (Phase 3). Mirrors the glucose
        // CAPTURE/CONFIRM pair: the camera/gallery shot is OCR'd, a draft staged in
        // WeightCaptureSessionHolder, then onAnalyzed opens WEIGHT_CONFIRM_DRAFT to
        // consume it. The manual fallback (camera unavailable / OCR fails / emulator)
        // opens a blank WEIGHT_CONFIRM_NEW form — manual entry is always available.
        composable(Routes.WEIGHT_CAPTURE) {
            WeightCaptureScreen(
                onAnalyzed = {
                    rootNav.navigate(Routes.WEIGHT_CONFIRM_DRAFT) {
                        popUpTo(Routes.WEIGHT_CAPTURE) { inclusive = true }
                    }
                },
                onBack = { rootNav.popBackStack() },
                onManual = { rootNav.navigate(Routes.WEIGHT_CONFIRM_NEW) },
            )
        }
        // Body-weight confirm (Phase 2). One route handles "new" (manual), "draft"
        // (staged camera read), and an existing-id edit — the {weightId} arg captures
        // "new"/"draft"/<uuid> and the VM's initWith routes them.
        composable(
            Routes.confirmationPattern(Routes.WEIGHT_CONFIRM, Routes.ARG_WEIGHT_ID),
            arguments = confirmationArguments(Routes.ARG_WEIGHT_ID),
        ) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_WEIGHT_ID)
            ConfirmWeightScreen(
                readingIdArg = id,
                backfill = entry.backfill(id),
                onSaved = rootNav::finishMeasurement,
                onCancel = { rootNav.popBackStack() },
            )
        }
        composable(Routes.TRAINING_ANALYSIS) {
            com.silverbp.android.ui.training.TrainingAnalysisScreen(
                onSettings = { rootNav.navigate(Routes.SETTINGS) },
                onBack = { rootNav.popBackStack() },
                onMeasure = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
                onBpInsights = { rootNav.navigate(Routes.WORKOUT_BP_INSIGHTS) },
                onOpenSchedule = { rootNav.openTraining(Routes.TRAINING_SCHEDULE) },
            )
        }
        composable(Routes.TRAINING_SCHEDULE) {
            com.silverbp.android.ui.training.WeeklyScheduleScreen(
                onSettings = { rootNav.navigate(Routes.SETTINGS) },
                onBack = { rootNav.popBackStack() },
                onMeasure = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
                onTraining = { rootNav.openTraining(Routes.TRAINING_ANALYSIS) },
                onOpenReview = { rootNav.openTraining(Routes.TRAINING_REVIEW) },
                onStartExercise = { rootNav.navigate(Routes.EXERCISE_SESSION) },
                onStartStrengthSession = { rootNav.navigate(Routes.STRENGTH_SESSION) },
            )
        }
        composable(Routes.TRAINING_REVIEW) {
            com.silverbp.android.ui.training.WeeklyReviewScreen(
                onSettings = { rootNav.navigate(Routes.SETTINGS) },
                onBack = { rootNav.popBackStack() },
                onMeasure = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
                onTraining = { rootNav.openTraining(Routes.TRAINING_ANALYSIS) },
                onOpenSchedule = { rootNav.openTraining(Routes.TRAINING_SCHEDULE) },
            )
        }
        composable(Routes.EXERCISE_SESSION) {
            ExerciseSessionScreen(
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
                onFinished = {
                    rootNav.navigate(Routes.EXERCISE_SUMMARY) {
                        popUpTo(Routes.EXERCISE_SESSION) { inclusive = true }
                    }
                },
                onClose = { rootNav.popBackStack() },
            )
        }
        composable(Routes.WORKOUT_BP_INSIGHTS) {
            WorkoutBpInsightsScreen(
                onBack = { rootNav.popBackStack() },
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
            )
        }
        composable(Routes.EXERCISE_SUMMARY) { entry ->
            val vm: ExerciseSummaryViewModel = viewModel()
            ConsumePostMeasurement(entry, vm.pairing)
            ExerciseSummaryScreen(
                vm = vm,
                onSaved = { finishWorkout(vm.pairing) },
                onDiscard = { finishWorkout(null) },
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
            )
        }
        composable(Routes.MACHINE_CAPTURE) {
            MachineCaptureScreen(
                onAnalyzed = {
                    rootNav.navigate(Routes.MACHINE_CONFIRM_NEW) {
                        popUpTo(Routes.MACHINE_CAPTURE) { inclusive = true }
                    }
                },
                onBack = { rootNav.popBackStack() },
            )
        }
        composable(Routes.MACHINE_CONFIRM_NEW) {
            MachineConfirmScreen(
                onSaved = { rootNav.popBackStack(Routes.HOME, inclusive = false) },
                onCancel = { rootNav.popBackStack(Routes.HOME, inclusive = false) },
            )
        }
        composable(Routes.STRENGTH_TEMPLATES) {
            TemplateListScreen(
                onBack = { rootNav.popBackStack() },
                onEdit = { rootNav.navigate(Routes.strengthTemplateEditor(it)) },
                onStartStrengthSession = { rootNav.navigate(Routes.STRENGTH_SESSION) },
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
            )
        }
        composable(
            Routes.STRENGTH_TEMPLATE_EDITOR,
            arguments = listOf(
                navArgument(Routes.ARG_TEMPLATE_ID) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            TemplateEditorScreen(
                templateId = entry.arguments?.getString(Routes.ARG_TEMPLATE_ID),
                onBack = { rootNav.popBackStack() },
            )
        }
        composable(Routes.STRENGTH_SESSION) {
            WorkoutSessionScreen(
                onFinished = {
                    rootNav.navigate(Routes.STRENGTH_SUMMARY) {
                        popUpTo(Routes.STRENGTH_SESSION) { inclusive = true }
                    }
                },
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
                onClose = { rootNav.popBackStack() },
            )
        }
        composable(Routes.STRENGTH_SUMMARY) { entry ->
            val vm: WorkoutSummaryViewModel = viewModel()
            ConsumePostMeasurement(entry, vm.pairing)
            WorkoutSummaryScreen(
                vm = vm,
                onSaved = { finishWorkout(vm.pairing) },
                onDiscard = { finishWorkout(null) },
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
            )
        }
        composable(
            Routes.EXERCISE_DETAIL_PATTERN,
            arguments = listOf(navArgument(Routes.ARG_EXERCISE_ID) { type = NavType.StringType }),
        ) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_EXERCISE_ID) ?: return@composable
            ExerciseDetailScreen(
                sessionId = id,
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
                onBack = { rootNav.popBackStack() },
                onDeleted = { rootNav.popBackStack() },
            )
        }
        composable(Routes.EXERCISE_HISTORY) {
            ExerciseHistoryScreen(
                onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
                onBack = { rootNav.popBackStack() },
                onOpenDetail = { id -> rootNav.navigate(Routes.exerciseDetail(id)) },
            )
        }
        composable(Routes.MEDALS) {
            MedalsScreen(onBack = { rootNav.popBackStack() })
        }
        // Settings + Report live at the root NavHost so the bottom NavigationBar
        // disappears when they're active — matching iOS sheet/push behavior.
        // popBackStack(HOME, inclusive=false) keeps us safe from accidental app-exit
        // if either route ever gets launched as the start destination.
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onClose = { rootNav.popBackStack(Routes.HOME, inclusive = false) },
                onOpenSyncPairing = { rootNav.navigate(Routes.SYNC_PAIRING) },
                onOpenBackup = { rootNav.navigate(Routes.BACKUP) },
                onOpenAdvanced = { rootNav.navigate(Routes.SETTINGS_ADVANCED) },
                onOpenManageMembers = { rootNav.navigate(Routes.MEMBER_MANAGE) },
                onOpenFamilyCare = { rootNav.navigate(Routes.FAMILY_CARE) },
            )
        }
        composable(Routes.FAMILY_CARE) {
            FamilyCareScreen(
                onClose = { rootNav.popBackStack() },
                onPairDevice = { rootNav.navigate(Routes.SYNC_PAIRING) },
                onOpenDashboard = { grantId -> rootNav.navigate(Routes.careDashboard(grantId)) { launchSingleTop = true } },
            )
        }
        composable(
            Routes.CARE_DASHBOARD,
            arguments = listOf(navArgument(Routes.ARG_CARE_GRANT_ID) { type = NavType.StringType; nullable = true }),
        ) { entry ->
            CareDashboardScreen(
                onClose = { rootNav.popBackStack() },
                grantId = Routes.careDashboardGrantId(entry.arguments?.getString(Routes.ARG_CARE_GRANT_ID)),
            )
        }
        composable(Routes.MEMBER_MANAGE) {
            MemberManagementScreen(onClose = { rootNav.popBackStack() })
        }
        composable(Routes.SETTINGS_XAI) {
            com.silverbp.android.ui.settings.AdvancedSettingsScreen(
                onClose = { rootNav.popBackStack() },
                browseXai = true,
            )
        }
        composable(
            "${Routes.SETTINGS_ADVANCED}?provider={provider}",
            arguments = listOf(navArgument("provider") { type = NavType.StringType; nullable = true }),
        ) { entry ->
            com.silverbp.android.ui.settings.AdvancedSettingsScreen(
                onClose = { rootNav.popBackStack() },
                browseProvider = entry.arguments?.getString("provider")?.let(RecognitionBackend::fromRaw),
            )
        }
        composable(Routes.BACKUP) { entry ->
            BackupScreen(
                onBack = { rootNav.popBackStack() },
                onCsvImport = { rootNav.navigate(Routes.CSV_IMPORT) },
                onCsvExport = { rootNav.navigate(Routes.CSV_EXPORT) },
                onPreview = {
                    if (rootNav.currentBackStackEntry == entry) rootNav.navigate(Routes.RESTORE_PREVIEW)
                },
            )
        }
        composable(Routes.CSV_IMPORT) {
            CsvImportScreen(onBack = { rootNav.popBackStack() })
        }
        composable(Routes.CSV_EXPORT) {
            CsvExportScreen(onBack = { rootNav.popBackStack() })
        }
        // Keep the source, recovery code and summaries in memory on the backup entry only.
        composable(Routes.RESTORE_PREVIEW) { entry ->
            val parent = remember(entry) { rootNav.getBackStackEntry(Routes.BACKUP) }
            RestorePreviewScreen(
                vm = viewModel<BackupViewModel>(parent),
                onBack = { rootNav.popBackStack(Routes.BACKUP, false) },
                onResult = {
                    if (rootNav.currentBackStackEntry == entry) {
                        rootNav.navigate(Routes.RESTORE_RESULT) { popUpTo(Routes.BACKUP) }
                    }
                },
            )
        }
        composable(Routes.RESTORE_RESULT) { entry ->
            val parent = remember(entry) { rootNav.getBackStackEntry(Routes.BACKUP) }
            RestoreResultScreen(
                vm = viewModel<BackupViewModel>(parent),
                onBack = { rootNav.popBackStack(Routes.BACKUP, false) },
            )
        }
        reportRoutes(rootNav)
        composable(Routes.PREMIUM) {
            com.silverbp.android.ui.premium.PremiumScreen(onClose = { rootNav.popBackStack() })
        }
        composable(Routes.CHAT) {
            val voice = rememberCoachVoiceEntry(rootNav::openCoachVoice, rootNav::openXaiSettings)
            ChatScreen(
                onBack = { rootNav.popBackStack() },
                onVoiceCoach = voice?.onClick,
                onProviders = { provider ->
                    val route = provider?.let { "${Routes.SETTINGS_ADVANCED}?provider=${it.raw}" }
                        ?: Routes.SETTINGS_ADVANCED
                    rootNav.navigate(route) { launchSingleTop = true }
                },
            )
        }
        composable(Routes.NUTRITION_CONFIRM_NEW) {
            NutritionConfirmScreen(
                idArg = null,
                onSaved = { rootNav.popBackStack(Routes.HOME, inclusive = false) },
                onCancel = { rootNav.popBackStack() },
            )
        }
        composable(
            Routes.NUTRITION_CONFIRM_PATTERN,
            arguments = listOf(navArgument(Routes.ARG_FOOD_LOG_ID) { type = NavType.StringType }),
        ) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_FOOD_LOG_ID)
            NutritionConfirmScreen(
                idArg = id,
                onSaved = { rootNav.popBackStack() },
                onCancel = { rootNav.popBackStack() },
            )
        }
        composable(Routes.NUTRITION_BARCODE) {
            BarcodeScanScreen(
                onResult = {
                    rootNav.navigate(Routes.NUTRITION_CONFIRM_NEW) {
                        popUpTo(Routes.NUTRITION_BARCODE) { inclusive = true }
                    }
                },
                onClose = { rootNav.popBackStack() },
            )
        }
        composable(Routes.SYNC_PAIRING) {
            com.silverbp.android.ui.sync.PairingScreen(
                onBack = { rootNav.popBackStack() },
            )
        }
        // Coach sub-routes — modal-style, hide bottom bar like Settings/Report.
        composable(Routes.COACH_VOICE) { entry ->
            CoachVoiceScreen(
                onClose = { if (rootNav.currentBackStackEntry == entry) rootNav.popBackStack() },
                onSettings = {
                    if (rootNav.currentBackStackEntry == entry) {
                        rootNav.navigate(Routes.SETTINGS_XAI) { popUpTo(Routes.COACH_VOICE) { inclusive = true } }
                    }
                },
            )
        }
        composable(Routes.COACH_WEEKLY_REPORT) {
            CoachWeeklyReportScreen(onClose = { rootNav.popBackStack() })
        }
        composable(Routes.COACH_WEEKLY_PLAN) {
            CoachWeeklyPlanScreen(onClose = { rootNav.popBackStack() })
        }
        composable(Routes.COACH_LOG_DIET) {
            CoachLogDietScreen(onClose = { rootNav.popBackStack() })
        }
        composable(Routes.COACH_LOG_SLEEP) {
            CoachLogSleepScreen(onClose = { rootNav.popBackStack() })
        }
        composable(Routes.COACH_LOG_MEDICATION) {
            CoachLogMedicationScreen(
                onClose = { rootNav.popBackStack() },
                onManage = { rootNav.navigate(Routes.COACH_MANAGE_MEDICATIONS) },
            )
        }
        composable(Routes.COACH_MANAGE_MEDICATIONS) {
            MedicationManageScreen(
                onClose = { rootNav.popBackStack() },
                onAddNew = { rootNav.navigate(Routes.COACH_EDIT_MEDICATION_NEW) },
                onEdit = { id -> rootNav.navigate(Routes.coachEditMedication(id)) },
                onTimeline = { id -> rootNav.navigate(Routes.medicationTimeline(id)) },
            )
        }
        composable(
            Routes.MEDICATION_TIMELINE,
            arguments = listOf(navArgument(Routes.ARG_MEDICATION_ID) { type = NavType.StringType }),
        ) {
            MedicationTimelineScreen(
                onClose = { rootNav.popBackStack() },
            )
        }
        composable(Routes.COACH_EDIT_MEDICATION_NEW) {
            MedicationEditScreen(
                medicationId = null,
                onSaved = { rootNav.popBackStack() },
                onCancel = { rootNav.popBackStack() },
            )
        }
        composable(
            Routes.COACH_EDIT_MEDICATION_PATTERN,
            arguments = listOf(navArgument(Routes.ARG_MEDICATION_ID) { type = NavType.StringType }),
        ) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_MEDICATION_ID)
            MedicationEditScreen(
                medicationId = id,
                onSaved = { rootNav.popBackStack() },
                onCancel = { rootNav.popBackStack() },
            )
        }
    }
}

@Composable
private fun HomeWithTabs(rootNav: NavHostController, gatePending: Boolean) {
    val tabsNav = rememberNavController()
    val backstack by tabsNav.currentBackStackEntryAsState()
    val currentRoute = backstack?.destination?.route ?: TabDestination.Today.route
    val settings by ServiceLocator.userSettings.flow.collectAsStateWithLifecycle(initialValue = null)
    // Coach tab is gated on the master toggle; History (紀錄) now lives under the
    // always-visible Data tab, so hiding Coach when disabled is safe again.
    // settings == null on cold start: show every tab (matches Coach default-true).
    val visibleTabs = TabDestination.all.filter { tab ->
        tab !is TabDestination.Coach || (settings?.enableCoach ?: true)
    }

    // Notification tap → switch to Coach tab. Sub-routes are handled by the
    // outer NavHost; here we only honour the tab route. Keyed on gatePending so
    // the tab-switch deep link also yields to the onboarding gates (issue #32);
    // DeepLinkBus.replay = 1 keeps the route until gates clear.
    LaunchedEffect(gatePending) {
        if (gatePending) return@LaunchedEffect
        DeepLinkBus.routes.collect { route ->
            if (route == TabDestination.Coach.route) {
                tabsNav.navigate(TabDestination.Coach.route) {
                    popUpTo(TabDestination.Today.route) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
                // Clear the retained route so a config-change re-subscribe
                // doesn't replay and re-switch tabs.
                DeepLinkBus.consume()
            }
        }
    }

    // If Coach is turned off while the user is sitting on the Coach tab, its
    // bottom-nav item disappears (see visibleTabs) and they'd be stranded on a
    // route with no matching tab. Redirect back to Today.
    LaunchedEffect(settings?.enableCoach) {
        if (settings?.enableCoach == false && currentRoute == TabDestination.Coach.route) {
            tabsNav.navigate(TabDestination.Today.route) {
                popUpTo(TabDestination.Today.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    // Collapse the assistant to its icon on scroll down and expand on scroll up.
    var fabExpanded by remember { mutableStateOf(true) }
    val fabScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -1f) fabExpanded = false
                else if (available.y > 1f) fabExpanded = true
                return Offset.Zero
            }
        }
    }

    Scaffold(
        bottomBar = {
            HomeNavigationBar(visibleTabs, currentRoute) { tab ->
                tabsNav.navigate(tab.route) {
                    popUpTo(TabDestination.Today.route) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        },
        floatingActionButton = {
            val assistantLabel = stringResource(R.string.chat_fab_label)
            ExtendedFloatingActionButton(
                onClick = { rootNav.navigate(Routes.CHAT) { launchSingleTop = true } },
                modifier = Modifier.sizeIn(
                    minWidth = AppSpacing.buttonHeight,
                    minHeight = AppSpacing.buttonHeight,
                ),
                expanded = fabExpanded,
                shape = FabShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                // The icon carries the accessible name in both expansion states.
                icon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = assistantLabel) },
                text = { Text(assistantLabel, style = MaterialTheme.typography.labelLarge) },
            )
        },
    ) { padding ->
        // consumeWindowInsets stops nested Scaffolds (e.g. ChatScreen) from
        // re-applying the system-bar insets the outer Scaffold already padded for.
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .nestedScroll(fabScroll)
        ) {
            NavHost(navController = tabsNav, startDestination = TabDestination.Today.route) {
                tabsGraph(rootNav, tabsNav)
            }
        }
    }
}

@Composable
private fun HomeNavigationBar(
    visibleTabs: List<TabDestination>,
    currentRoute: String,
    onSelect: (TabDestination) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = colors.onPrimaryContainer,
        selectedTextColor = colors.primary,
        indicatorColor = colors.primaryContainer,
        unselectedIconColor = colors.onSurfaceVariant,
        unselectedTextColor = colors.onSurfaceVariant,
    )
    Column {
        HorizontalDivider(color = colors.outlineVariant)
        NavigationBar(containerColor = colors.surface, tonalElevation = 0.dp) {
            visibleTabs.forEach { tab ->
                val selected = currentRoute == tab.route
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelect(tab) },
                    // Keep first lines aligned when labels wrap at larger font scales.
                    modifier = Modifier.alignByBaseline(),
                    icon = { Icon(tab.icon, contentDescription = null) },
                    label = {
                        Text(
                            text = stringResource(tab.labelRes),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                        )
                    },
                    alwaysShowLabel = true,
                    colors = itemColors,
                )
            }
        }
    }
}

private fun NavGraphBuilder.tabsGraph(rootNav: NavHostController, tabsNav: NavHostController) {
    composable(TabDestination.Today.route) {
        // "今天 N 筆" jumps to the Data tab's unified history (紀錄) — same bottom-tab
        // switch the NavigationBar performs, so the day's combined BP+glucose record
        // is right there. Unified history isn't type-filterable (it's one combined
        // list), so both section affordances land on the same place.
        val openHistory: () -> Unit = {
            // Issue #30: a "今天 N 筆" tap should open the Data tab already scoped
            // to today, so set the shared 紀錄/分析 range to Today before switching
            // tabs (the UnifiedHistory + 分析 view-models read this store live).
            ServiceLocator.dataRangeFilterStore.set(DateRange.Today)
            tabsNav.navigate(TabDestination.Data.route) {
                popUpTo(TabDestination.Today.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        TodayScreen(
            onCaptureBp = { rootNav.navigate(Routes.CAPTURE) },
            onBpSession = { memberId -> rootNav.navigate(Routes.bpSession(memberId)) { launchSingleTop = true } },
            onCaptureGlucose = { rootNav.navigate(Routes.GLUCOSE_CAPTURE) },
            onAddManual = { rootNav.navigate(Routes.CONFIRM_NEW) },
            onOpenSettings = { rootNav.navigate(Routes.SETTINGS) },
            onOpenPremium = { rootNav.navigate(Routes.PREMIUM) },
            onManageMembers = { rootNav.navigate(Routes.MEMBER_MANAGE) },
            // Tapping a reading in the unified Today card edits it via the
            // existing Confirm flows (BP ConfirmReading / glucose ConfirmGlucose).
            onEditBp = { id -> rootNav.navigate(Routes.confirmEdit(id)) },
            onEditGlucose = { id -> rootNav.navigate(Routes.glucoseConfirmEdit(id)) },
            // Weight (Phase 3): + opens the scale-photo capture flow, which OCRs the
            // display and offers manual entry as the always-available fallback;
            // tapping the card edits the shown reading. (Weight history joins the
            // Data hub later.)
            onLogWeight = { rootNav.navigate(Routes.WEIGHT_CAPTURE) },
            onEditWeight = { id -> rootNav.navigate(Routes.weightConfirmEdit(id)) },
            // The weight card's "查看全部" opens the member-scoped weight history.
            onViewWeightHistory = openHistory,
            onOpenCalendar = { type -> rootNav.navigate(Routes.measurementCalendar(type, thisWeek = true)) },
            // Both "今天 N 筆" affordances open the unified Data-tab history.
            onViewBpHistory = openHistory,
            onViewGlucoseHistory = openHistory,
            // Medication card: "管理" opens the manage list; the first-run empty
            // CTA jumps straight to the new-medication editor.
            onManageMedications = { rootNav.navigate(Routes.COACH_MANAGE_MEDICATIONS) },
            onAddMedication = { rootNav.navigate(Routes.COACH_EDIT_MEDICATION_NEW) },
        )
    }
    composable(TabDestination.Coach.route) {
        CoachScreen(
            onVoice = rootNav::openCoachVoice,
            onXaiSettings = rootNav::openXaiSettings,
            onMembers = { rootNav.navigate(Routes.MEMBER_MANAGE) },
            onTraining = { rootNav.navigate(Routes.TRAINING_ANALYSIS) },
            onOpenSchedule = { rootNav.navigate(Routes.TRAINING_SCHEDULE) },
            onOpenReview = { rootNav.navigate(Routes.TRAINING_REVIEW) },
            onStartStrengthSession = { rootNav.navigate(Routes.STRENGTH_SESSION) },
            onOpenWeeklyReport = { rootNav.navigate(Routes.COACH_WEEKLY_REPORT) },
            onOpenWeeklyPlan = { rootNav.navigate(Routes.COACH_WEEKLY_PLAN) },
            onOpenLogDiet = { rootNav.navigate(Routes.COACH_LOG_DIET) },
            onOpenLogSleep = { rootNav.navigate(Routes.COACH_LOG_SLEEP) },
            onOpenLogMedication = { rootNav.navigate(Routes.COACH_LOG_MEDICATION) },
            onStartExercise = { rootNav.navigate(Routes.EXERCISE_SESSION) },
            onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
        )
    }
    composable(TabDestination.Exercise.route) {
        ExerciseHomeScreen(
            onOpenSchedule = { rootNav.navigate(Routes.TRAINING_SCHEDULE) },
            onTraining = { rootNav.navigate(Routes.TRAINING_ANALYSIS) },
            onStartSession = { rootNav.navigate(Routes.EXERCISE_SESSION) },
            onStartStrengthSession = { rootNav.navigate(Routes.STRENGTH_SESSION) },
            onOpenTemplates = { rootNav.navigate(Routes.STRENGTH_TEMPLATES) },
            onCaptureMachine = { rootNav.navigate(Routes.MACHINE_CAPTURE) },
            onOpenDetail = { id -> rootNav.navigate(Routes.exerciseDetail(id)) },
            onOpenHistory = { rootNav.navigate(Routes.EXERCISE_HISTORY) },
            onOpenMedals = { rootNav.navigate(Routes.MEDALS) },
            // Finished 檢查點的還原路徑:跳過運動畫面,直接進摘要頁儲存。
            onOpenSummary = { rootNav.navigate(Routes.EXERCISE_SUMMARY) },
            onOpenBpInsights = { rootNav.navigate(Routes.WORKOUT_BP_INSIGHTS) },
            onMeasureBp = { rootNav.navigate(Routes.WORKOUT_BP_CAPTURE) },
        )
    }
    composable(TabDestination.Data.route) {
        DataHubScreen(
            onOpenCalendar = { type, day ->
                rootNav.navigate(
                    if (day == null) Routes.measurementCalendar(type) else Routes.measurementDay(type, day),
                )
            },
            onEditReading = { id -> rootNav.navigate(Routes.confirmEdit(id)) },
            onOpenReport = { rootNav.navigate(Routes.REPORT) },
            onManageMembers = { rootNav.navigate(Routes.MEMBER_MANAGE) },
            onEditGlucose = { id -> rootNav.navigate(Routes.glucoseConfirmEdit(id)) },
            onEditWeight = { id -> rootNav.navigate(Routes.weightConfirmEdit(id)) },
        )
    }
    composable(TabDestination.Nutrition.route) {
        NutritionScreen(
            onOpenConfirmNew = { rootNav.navigate(Routes.NUTRITION_CONFIRM_NEW) },
            onOpenConfirmEdit = { id -> rootNav.navigate(Routes.nutritionConfirmEdit(id)) },
            onOpenBarcode = { rootNav.navigate(Routes.NUTRITION_BARCODE) },
        )
    }
}
