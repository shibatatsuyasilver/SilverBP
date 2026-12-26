package com.silverbp.android.ui.exercise

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseMath
import com.silverbp.android.exercise.RunState
import com.silverbp.android.exercise.SessionLive
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.components.StatsCard
import com.silverbp.android.ui.theme.AppSpacing

@Composable
fun ExerciseSessionScreen(
    onFinished: () -> Unit,
    onClose: () -> Unit,
    vm: ExerciseSessionViewModel = viewModel(),
    onMeasureBp: () -> Unit = {},
) {
    val live by vm.state.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val useCanvas by vm.liveMapUseCanvas.collectAsStateWithLifecycle()
    KeepScreenOn()

    if (error != null) {
        // Tracking aborted (e.g. location permission revoked at start) — explain
        // why instead of silently bouncing back to the home screen.
        SessionErrorScreen(onClose = { vm.clearError(); onClose() })
        return
    }

    if (live == null) {
        // No live session in memory. This is the notification deep-link landing
        // after a process kill cleared the singleton store — rehydrate from the
        // on-disk checkpoint and re-attach the service before bouncing. Only a
        // genuinely empty recovery (no checkpoint) falls through to onClose, so
        // tapping the ongoing-run notification reliably returns to the live map.
        var attempted by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            if (!attempted) {
                attempted = true
                vm.attemptRestoreFromCheckpoint(onNothing = onClose)
            }
        }
        SessionLoading()
        return
    }

    val current = live!!
    var confirmResume by rememberSaveable(current.id) { mutableStateOf(false) }
    if (confirmResume) {
        WorkoutBpGateDialog(
            activity = current.kind,
            resumeStartedAtMillis = current.startedAt.toEpochMilli(),
            previousPreId = current.preBpReadingId,
            onProceed = { clearance, _ ->
                confirmResume = false
                vm.resume(clearance, current)
            },
            onMeasure = onMeasureBp,
            onDismiss = { confirmResume = false },
        )
    }
    val background = if (useCanvas) Modifier.routeGrid() else Modifier.background(MaterialTheme.colorScheme.background)
    BoxWithConstraints(Modifier.fillMaxSize().then(background).safeDrawingPadding()) {
        val statsLimit = maxHeight * 0.45f
        Column(Modifier.fillMaxSize()) {
            // Bound the stats panel in landscape and at large font scales. The route,
            // map switch and pause/stop controls remain reachable as text grows.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = statsLimit)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.itemGap),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                GpsSignalBanner(live = current)
                StatsCard(
                    distance = ExerciseMath.formatDistance(current.accumulatedDistanceMeters),
                    distanceLabel = stringResource(R.string.exercise_distance),
                    duration = ExerciseMath.formatDuration(current.activeDurationMillis),
                    durationLabel = stringResource(R.string.exercise_duration),
                    pace = ExerciseMath.formatPace(current.paceSecPerKm),
                    paceLabel = stringResource(R.string.exercise_pace),
                    steps = (current.stepCount ?: 0).toString(),
                    stepsLabel = stringResource(R.string.exercise_steps),
                    showSteps = current.kind != ActivityKind.Cycling,
                    live = true,
                )
            }

            SessionMap(
                live = current,
                useCanvas = useCanvas,
                onToggleCanvas = vm::setLiveMapUseCanvas,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
            SessionControls(
                isPaused = current.runState != RunState.Running,
                onPause = vm::pause,
                onResume = {
                    // Freeze AutoPaused while confirming so motion cannot bypass the dialog.
                    if (current.runState == RunState.AutoPaused) vm.pause()
                    confirmResume = true
                },
                onStop = { if (vm.stop()) onFinished() },
                modifier = Modifier.padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            )
        }
    }
}

@Composable
private fun SessionErrorScreen(onClose: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(AppSpacing.screenH),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StandardCard {
            Text(
                stringResource(R.string.exercise_location_permission_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.exercise_location_denied),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ExpressiveSecondaryButton(
                text = stringResource(R.string.cancel),
                onClick = onClose,
                fillWidth = true,
            )
        }
    }
}

/** Faint banner shown when no fresh GPS fix has arrived for a while mid-run. */
@Composable
private fun GpsSignalBanner(live: SessionLive, modifier: Modifier = Modifier) {
    val stale by produceState(
        initialValue = false,
        live.lastSampleAtMillis,
        live.runState,
    ) {
        while (true) {
            value = live.runState == RunState.Running &&
                (System.currentTimeMillis() - live.lastSampleAtMillis) > GPS_STALE_THRESHOLD_MS
            kotlinx.coroutines.delay(2_000L)
        }
    }
    if (!stale) return
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
        tonalElevation = 4.dp,
    ) {
        Text(
            stringResource(R.string.exercise_gps_weak),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

private const val GPS_STALE_THRESHOLD_MS = 15_000L

@Composable
private fun SessionMap(
    live: SessionLive,
    useCanvas: Boolean,
    onToggleCanvas: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Live street map via Google Maps (maps-compose) — the same stack as the
    // post-workout summary map ([StaticRouteMap]). The toggle switches to a
    // GL-free, tiles-free route view ([RouteCanvasMap]): the safety net for the
    // new-renderer black-screen bug on some GPUs/ROMs (vivo / Android 16 /
    // Adreno) and for when there's no data signal. The choice is persisted
    // per-device by [ExerciseSessionViewModel], so a user who hits the black map
    // flips once and stays on the route view across sessions.
    Box(modifier) {
        if (useCanvas) {
            RouteCanvasMap(live, Modifier.fillMaxSize())
        } else {
            GoogleLiveRouteMap(live, Modifier.fillMaxSize())
        }
        SmallFloatingActionButton(
            onClick = { onToggleCanvas(!useCanvas) },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = AppSpacing.screenH, bottom = AppSpacing.itemGap)
                .size(54.dp),
            shape = MaterialTheme.shapes.small,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Icon(
                imageVector = if (useCanvas) Icons.Filled.Map else Icons.Filled.Timeline,
                contentDescription = stringResource(
                    if (useCanvas) R.string.exercise_show_map else R.string.exercise_show_route,
                ),
            )
        }
        if (!useCanvas && live.routePoints.isEmpty()) {
            Surface(
                modifier = Modifier.align(Alignment.Center),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.small,
                tonalElevation = 4.dp,
            ) {
                Text(
                    text = stringResource(R.string.exercise_waiting_gps),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** Centered spinner while we rehydrate an orphaned session from its checkpoint. */
@Composable
private fun SessionLoading() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun SessionControls(
    isPaused: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        val action = Modifier.weight(1f).heightIn(min = 66.dp)
        val padding = PaddingValues(horizontal = AppSpacing.itemGap, vertical = AppSpacing.sectionGap)
        Button(
            onClick = if (isPaused) onResume else onPause,
            modifier = action,
            shape = MaterialTheme.shapes.medium,
            contentPadding = padding,
        ) {
            Icon(if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause, null)
            Spacer(Modifier.size(AppSpacing.itemGap))
            Text(
                stringResource(if (isPaused) R.string.exercise_resume else R.string.exercise_pause),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
        }
        Button(
            onClick = onStop,
            modifier = action,
            shape = MaterialTheme.shapes.medium,
            contentPadding = padding,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
        ) {
            Icon(Icons.Filled.Stop, null)
            Spacer(Modifier.size(AppSpacing.itemGap))
            Text(
                stringResource(R.string.exercise_stop),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Set FLAG_KEEP_SCREEN_ON while the session is in foreground. */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}
