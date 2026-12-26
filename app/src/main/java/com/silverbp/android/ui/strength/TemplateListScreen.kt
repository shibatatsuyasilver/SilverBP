package com.silverbp.android.ui.strength

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.strength.TemplateHistory
import com.silverbp.android.strength.WorkoutTemplate
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.WorkoutBpGateDialog
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

@Composable
fun TemplateListScreen(
    onBack: () -> Unit,
    onEdit: (String?) -> Unit,
    onStartStrengthSession: () -> Unit,
    onMeasureBp: () -> Unit,
    vm: TemplateListViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // A newly inserted recovery card must stay reachable after returning from a lower list row.
    LaunchedEffect(live?.id) { if (live != null) list.scrollToItem(0) }
    var historyId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var startId by rememberSaveable { mutableStateOf<String?>(null) }
    var repeat by rememberSaveable { mutableStateOf(false) }

    val selected = state.templates.find { it.id == historyId }
    if (selected != null) {
        BackHandler { historyId = null }
        TemplateHistoryScreen(selected.name, state.history[selected.id]) { historyId = null }
        return
    }

    Scaffold(
        topBar = { TemplateTopBar(R.string.strength_templates_title, onBack) },
        snackbarHost = { TemplateNotice(notice, vm::noticeShown) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            state = list,
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            if (live != null) {
                item { StrengthRecoveryCard(onStartStrengthSession, onMeasureBp, store = vm.liveStore) }
            }
            item {
                ExpressiveSecondaryButton(
                    text = stringResource(R.string.template_new),
                    onClick = { onEdit(null) },
                    enabled = !busy,
                    icon = Icons.Filled.Add,
                    fillWidth = true,
                )
                TextButton(
                    onClick = { repeat = true },
                    enabled = !busy && live == null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
                ) {
                    Icon(Icons.Filled.Replay, null)
                    Text(stringResource(R.string.template_repeat), Modifier.padding(start = AppSpacing.itemGap))
                }
            }
            when {
                state.loading -> item { CircularProgressIndicator() }
                state.failed -> item { TemplateError(R.string.template_action_failed) }
                state.templates.isEmpty() -> item {
                    StandardCard { Text(stringResource(R.string.template_empty)) }
                }
            }
            items(state.templates, key = { it.id }) { template ->
                val copyName = stringResource(R.string.template_copy_name, template.name)
                TemplateCard(
                    template, state.history[template.id], busy, live == null,
                    onStart = { startId = template.id },
                    onHistory = { historyId = template.id },
                    onEdit = { onEdit(template.id) },
                    onDuplicate = { vm.duplicate(template.id, copyName) },
                    onDelete = { deletingId = template.id },
                )
            }
        }
    }

    state.templates.find { it.id == deletingId }?.let { template ->
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text(stringResource(R.string.template_delete_title, template.name)) },
            text = { Text(stringResource(R.string.template_delete_message)) },
            confirmButton = {
                TextButton(
                    onClick = { deletingId = null; vm.delete(template.id) },
                    modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                ) { Text(stringResource(R.string.delete), color = LocalSilverBpColors.current.danger) }
            },
            dismissButton = {
                TextButton(onClick = { deletingId = null }, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (startId != null || repeat) {
        WorkoutBpGateDialog(
            onProceed = { _, preId ->
                val id = startId
                startId = null
                repeat = false
                scope.launch {
                    if (vm.start(id, preId)) onStartStrengthSession()
                }
            },
            onMeasure = onMeasureBp,
            onDismiss = { startId = null; repeat = false },
        )
    }
}

@Composable
private fun TemplateCard(
    template: WorkoutTemplate,
    history: TemplateHistory?,
    busy: Boolean,
    canStart: Boolean,
    onStart: () -> Unit,
    onHistory: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val touch = Modifier.heightIn(min = AppSpacing.touchTarget)
    StandardCard(title = template.name, accent = MaterialTheme.colorScheme.primary) {
        Text(stringResource(R.string.template_counts, template.exercises.size, template.plannedSetsTotal))
        template.notes?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        val latest = history?.sessions?.firstOrNull()
        if (latest == null) {
            Text(stringResource(R.string.template_history_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(stringResource(R.string.template_last_date, completedDate(latest.endedAt)))
            SetProgress(latest.completedSets, latest.creditedSets, latest.plannedSets, latest.completionPercent)
        }
        ExpressivePrimaryButton(
            text = stringResource(R.string.strength_start_workout),
            onClick = onStart,
            enabled = !busy && canStart,
            icon = Icons.Filled.PlayArrow,
            fillWidth = true,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
            TextButton(onClick = onHistory, modifier = touch) {
                Icon(Icons.Filled.History, null)
                Text(stringResource(R.string.template_history), Modifier.padding(start = AppSpacing.tight))
            }
            TextButton(onClick = onEdit, enabled = !busy, modifier = touch) {
                Text(stringResource(R.string.template_edit))
            }
            TextButton(onClick = onDuplicate, enabled = !busy, modifier = touch) {
                Text(stringResource(R.string.template_duplicate))
            }
            TextButton(onClick = onDelete, enabled = !busy, modifier = touch) {
                Text(stringResource(R.string.delete), color = LocalSilverBpColors.current.danger)
            }
        }
    }
}

@Composable
private fun TemplateHistoryScreen(name: String, history: TemplateHistory?, onBack: () -> Unit) {
    Scaffold(topBar = { TemplateTopBar(R.string.template_history, onBack) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            item { Text(name, style = MaterialTheme.typography.headlineSmall) }
            if (history == null || history.sessions.isEmpty()) {
                item { Text(stringResource(R.string.template_history_empty)) }
                return@LazyColumn
            }
            item {
                StandardCard(
                    title = stringResource(R.string.template_history_total, history.sessions.size),
                    accent = MaterialTheme.colorScheme.primary,
                ) {
                    SetProgress(
                        history.completedSets, history.sessions.sumOf { it.creditedSets },
                        history.plannedSets, history.completionPercent,
                    )
                    VolumeAndExercises(history.volumeKg, history.exercisesCompleted, history.plannedExercises)
                    Text(stringResource(R.string.template_extra_sets_hint), style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(history.sessions, key = { it.sessionId }) { session ->
                StandardCard(title = completedDate(session.endedAt)) {
                    session.templateNameSnapshot?.takeIf { it != name }?.let { Text(it) }
                    SetProgress(session.completedSets, session.creditedSets, session.plannedSets, session.completionPercent)
                    VolumeAndExercises(session.volumeKg, session.exercisesCompleted, session.plannedExercises)
                    session.difficulty?.let {
                        val feedback = when (it) {
                            DifficultyFeedback.TooEasy -> R.string.strength_summary_too_easy
                            DifficultyFeedback.JustRight -> R.string.strength_summary_just_right
                            DifficultyFeedback.TooHard -> R.string.strength_summary_too_hard
                        }
                        Text(stringResource(feedback), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun completedDate(endedAt: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale).withZone(ZoneId.systemDefault())
    }
    return formatter.format(Instant.ofEpochMilli(endedAt))
}

@Composable
private fun VolumeAndExercises(volumeKg: Double, completed: Int, planned: Int) {
    if (planned > 0) {
        Text(stringResource(R.string.strength_summary_exercises, completed, planned), style = MaterialTheme.typography.bodyLarge)
    }
    Text(stringResource(R.string.strength_summary_volume, volumeKg), style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun SetProgress(completed: Int, credited: Int, planned: Int, percent: Int) {
    if (planned == 0 || completed != credited) {
        Text(stringResource(R.string.strength_summary_total_sets, completed), style = MaterialTheme.typography.bodyLarge)
    }
    if (planned == 0) return
    val done = credited >= planned
    val tint = if (done) LocalSilverBpColors.current.normal else LocalSilverBpColors.current.caution
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        Icon(if (done) Icons.Filled.CheckCircle else Icons.Filled.Timelapse, null, tint = tint)
        Text(
            stringResource(R.string.strength_summary_adherence, credited, planned, percent),
            color = tint,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun TemplateTopBar(@StringRes title: Int, onBack: () -> Unit) {
    AppTopBar(
        title = stringResource(title),
        navigationIcon = {
            IconButton(onClick = onBack, modifier = Modifier.size(AppSpacing.touchTarget)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
            }
        },
    )
}

@Composable
internal fun TemplateNotice(@StringRes notice: Int?, onShown: () -> Unit) {
    val host = remember { SnackbarHostState() }
    SnackbarHost(host)
    notice?.let {
        val message = stringResource(it)
        LaunchedEffect(message) {
            host.showSnackbar(message)
            onShown()
        }
    }
}

@Composable
internal fun TemplateError(@StringRes message: Int) {
    val tint = LocalSilverBpColors.current.danger
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        Icon(Icons.Filled.ErrorOutline, null, tint = tint)
        Text(stringResource(message), color = tint)
    }
}
