package com.silverbp.android.ui.exercise

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import com.silverbp.android.R
import com.silverbp.android.analytics.WorkoutBpComparison
import com.silverbp.android.analytics.WorkoutBpComparisonEngine
import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.analytics.WorkoutBpValue
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
private fun Instant.localTimeLabel(): String {
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    val format = remember(locale, zone) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(locale).withZone(zone)
    }
    return format.format(this)
}

private fun WorkoutBpSession.canMeasurePost(now: Instant = Instant.now()) =
    now >= endedAt && now <= endedAt.plusSeconds(WorkoutBpComparisonEngine.WINDOW_MINUTES * 60)

@Composable
internal fun WorkoutBpSummaryCard(draft: WorkoutBpDraft, onMeasureBp: () -> Unit, saving: Boolean) {
    val state by draft.state.collectAsStateWithLifecycle(initialValue = null)
    val current = state ?: return
    val comparison = current.comparison
    var editing by rememberSaveable { mutableStateOf(false) }
    StandardCard(title = stringResource(R.string.bpworkout_pair_title)) {
        Text(
            stringResource(R.string.bpworkout_draft_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (current.invalidPre || current.invalidPost) PairingWarning()
        WorkoutBpComparisonContent(comparison, enabled = !saving) { editing = true }
        if (!saving && comparison.post == null && comparison.workout.canMeasurePost()) {
            MeasurePostButton(onMeasureBp)
        }
    }
    if (editing) {
        WorkoutBpPairingSheet(
            current, onSelect = draft::select, onMeasureBp = onMeasureBp,
            onDismiss = { editing = false }, draft = true,
        )
    }
}

/** One observer per screen, even when the history contains many workouts. */
@Composable
internal fun rememberWorkoutBpEngine(): WorkoutBpComparisonEngine? {
    val engine by remember { observeWorkoutBpEngine() }.collectAsStateWithLifecycle(initialValue = null)
    return engine
}

@Composable
internal fun SavedWorkoutBpContent(
    workout: WorkoutBpSession,
    engine: WorkoutBpComparisonEngine,
    onMeasureBp: () -> Unit,
) {
    var editing by rememberSaveable(workout.id) { mutableStateOf(false) }
    WorkoutBpComparisonContent(engine.compare(workout)) { editing = true }
    if (editing) SavedWorkoutBpPairingSheet(workout, onMeasureBp) { editing = false }
}

@Composable
internal fun WorkoutBpComparisonContent(
    comparison: WorkoutBpComparison,
    enabled: Boolean = true,
    onEdit: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
        ReadingLine(PRE, comparison.pre, comparison.preOffsetMinutes)
        ReadingLine(POST, comparison.post, comparison.postOffsetMinutes)
        if (comparison.spanMinutes != null) {
            HorizontalDivider()
            Text(
                stringResource(
                    R.string.bpworkout_delta, requireNotNull(comparison.deltaSystolic),
                    requireNotNull(comparison.deltaDiastolic),
                ),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            comparison.deltaPulse?.let {
                Text(stringResource(R.string.bpworkout_delta_pulse, it), style = MaterialTheme.typography.bodyLarge)
            }
            Text(
                stringResource(R.string.bpworkout_span, comparison.spanMinutes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ExpressiveSecondaryButton(
            text = stringResource(
                if (comparison.pre == null && comparison.post == null) R.string.bpworkout_pair
                else R.string.bpworkout_edit,
            ),
            icon = Icons.Filled.Link,
            onClick = onEdit,
            enabled = enabled,
            fillWidth = true,
        )
    }
}

@Composable
private fun ReadingLine(role: String, value: WorkoutBpValue?, offset: Long?, showTime: Boolean = false) {
    val before = role == PRE
    val label = if (offset == null) {
        stringResource(if (before) R.string.bpworkout_pre_missing else R.string.bpworkout_post_missing)
    } else {
        stringResource(if (before) R.string.bpworkout_pre_offset else R.string.bpworkout_post_offset, offset)
    }
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.tight)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (value != null) WorkoutBpReading(value, showTime)
    }
}

@Composable
internal fun WorkoutBpReading(value: WorkoutBpValue, showTime: Boolean = true) {
    if (showTime) Text(value.timestamp.localTimeLabel(), style = MaterialTheme.typography.bodyMedium)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.bpworkout_value, value.systolic, value.diastolic),
            style = MaterialTheme.typography.titleMedium,
        )
        value.pulse?.let { Text(stringResource(R.string.bp_session_pulse, it), style = MaterialTheme.typography.bodyMedium) }
        if (value.count > 1) {
            ReadingStatusLabel(
                text = stringResource(R.string.bpworkout_average, value.count),
                status = null, pill = true,
            )
        }
    }
}

@Composable
private fun MeasurePostButton(onMeasureBp: () -> Unit) {
    ExpressiveSecondaryButton(
        text = stringResource(R.string.bpworkout_post_measure),
        onClick = onMeasureBp,
        icon = Icons.Filled.FavoriteBorder,
        fillWidth = true,
    )
}

@Composable
private fun PairingWarning() {
    Text(
        stringResource(R.string.bpworkout_invalid),
        color = LocalSilverBpColors.current.caution,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun SavedWorkoutBpPairingSheet(
    workout: WorkoutBpSession,
    onMeasureBp: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state by remember(workout) {
        observeWorkoutBpEngine().map { WorkoutBpPairingState.build(it, workout) }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    WorkoutBpPairingSheet(
        state = state ?: return,
        onSelect = { role, id ->
            if (!saving) {
                saving = true
                failed = false
                scope.launch {
                    try {
                        val repo = ServiceLocator.bpWorkoutAssociationRepository
                        if (id == null) repo.unlink(workout.id, role, workout.sessionType)
                        else failed = !repo.setAssociation(id, workout.id, workout.sessionType, role)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        saving = false
                    }
                }
            }
        },
        onMeasureBp = onMeasureBp,
        onDismiss = { if (!saving) onDismiss() },
        saving = saving,
        failed = failed,
    )
}

@Composable
internal fun WorkoutBpPairingSheet(
    state: WorkoutBpPairingState,
    onSelect: (role: String, id: String?) -> Unit,
    onMeasureBp: () -> Unit,
    onDismiss: () -> Unit,
    draft: Boolean = false,
    saving: Boolean = false,
    failed: Boolean = false,
) {
    val pair = state.comparison
    val workout = pair.workout
    var choosing by rememberSaveable(workout.id) { mutableStateOf<String?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.bpworkout_pair_title),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    TextButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.heightIn(min = AppSpacing.touchTarget)) {
                        Text(stringResource(R.string.bpworkout_done))
                    }
                }
                Text(
                    stringResource(
                        R.string.bpworkout_interval, workout.startedAt.localTimeLabel(), workout.endedAt.localTimeLabel(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(R.string.bpworkout_rules, WorkoutBpComparisonEngine.WINDOW_MINUTES),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (failed) {
                    Text(stringResource(R.string.bpworkout_failed), color = MaterialTheme.colorScheme.error)
                }
            }
            for (role in listOf(PRE, POST)) {
                val before = role == PRE
                val current = if (before) pair.pre else pair.post
                val invalid = if (before) state.invalidPre else state.invalidPost
                val expanded = choosing == role
                item(key = role) {
                    StandardCard {
                        ReadingLine(
                            role, current,
                            if (before) pair.preOffsetMinutes else pair.postOffsetMinutes,
                            showTime = true,
                        )
                        if (invalid) PairingWarning()
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
                            ExpressiveSecondaryButton(
                                text = stringResource(
                                    when {
                                        expanded -> R.string.bpworkout_hide
                                        current == null -> R.string.bpworkout_select
                                        else -> R.string.bpworkout_change
                                    },
                                ),
                                enabled = !saving,
                                onClick = { choosing = if (expanded) null else role },
                            )
                            if (current != null || invalid) {
                                TextButton(
                                    onClick = {
                                        choosing = null
                                        onSelect(role, null)
                                    },
                                    enabled = !saving,
                                    modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                                ) {
                                    Text(stringResource(R.string.bpworkout_unlink))
                                }
                            }
                        }
                    }
                }
                if (expanded) {
                    val candidates = if (before) state.preCandidates else state.postCandidates
                    if (candidates.isEmpty()) {
                        item { Text(stringResource(R.string.bpworkout_no_candidates)) }
                    }
                    items(candidates, key = { it.bpReadingId }) { value ->
                        val offset = if (before) Duration.between(value.timestamp, workout.startedAt)
                        else Duration.between(workout.endedAt, value.timestamp)
                        val selected = current?.bpReadingId == value.bpReadingId ||
                            (value.measurementSessionId != null && value.measurementSessionId == current?.measurementSessionId)
                        StandardCard(
                            onClick = if (saving || selected) null else {
                                {
                                    choosing = null
                                    onSelect(role, value.bpReadingId)
                                }
                            },
                            containerColor = if (selected) LocalSilverBpColors.current.normalContainer
                            else MaterialTheme.colorScheme.surface,
                        ) {
                            if (selected) {
                                ReadingStatusLabel(stringResource(R.string.bpworkout_selected), ReadingStatus.Normal)
                            }
                            ReadingLine(role, value, offset.toMinutes(), showTime = true)
                        }
                    }
                }
            }
            if (workout.canMeasurePost()) {
                item {
                    MeasurePostButton {
                        // Return to the post picker for explicit review on an already saved workout.
                        choosing = if (draft) null else POST
                        if (!saving) onMeasureBp()
                    }
                }
            }
        }
    }
}
