package com.silverbp.android.ui.measurement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.Arm
import com.silverbp.android.core.Member
import com.silverbp.android.core.Posture
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.history.medicationLabel
import com.silverbp.android.ui.member.displayNameOrFallback
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
internal fun BpMeasurementChoice(
    resume: Boolean,
    onSingle: () -> Unit,
    onSession: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(AppSpacing.screenH),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            Text(stringResource(R.string.measure_bp), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium)
            ExpressivePrimaryButton(
                text = stringResource(R.string.bp_session_single),
                onClick = onSingle,
                icon = Icons.Filled.Favorite,
                fillWidth = true,
            )
            ExpressiveSecondaryButton(
                text = stringResource(if (resume) R.string.bp_session_resume else R.string.bp_session_title),
                onClick = onSession,
                icon = Icons.Filled.Timer,
                fillWidth = true,
            )
        }
    }
}

@Composable
internal fun BpSessionScreen(
    onBack: () -> Unit,
    onRecord: (manual: Boolean) -> Unit,
    onEdit: (String) -> Unit,
    vm: BpSessionViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val finish by vm.finish.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.bp_session_title),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                    }
                },
            )
        },
    ) { padding ->
        val scrollState = key(state::class) { rememberScrollState() }
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(scrollState)
                .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        ) {
            val record: (Boolean) -> Unit = { manual -> if (vm.prepareReading()) onRecord(manual) }
            when (val current = state) {
                BpSessionState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                BpSessionState.Error -> Text(stringResource(R.string.error_load_failed), color = MaterialTheme.colorScheme.error)
                BpSessionState.Removed -> {
                    Text(stringResource(R.string.bp_session_removed), style = MaterialTheme.typography.bodyLarge)
                    ExpressivePrimaryButton(stringResource(R.string.bp_session_done), onBack, fillWidth = true)
                }
                is BpSessionState.MemberChanged -> {
                    current.original?.let { SessionMember(it) }
                    ReadingStatusLabel(
                        text = stringResource(R.string.bp_session_confirm_member_changed),
                        status = ReadingStatus.Caution,
                        icon = Icons.Filled.Warning,
                    )
                }
                is BpSessionState.Crisis -> {
                    AlertDialog(
                        onDismissRequest = {},
                        icon = { Icon(Icons.Filled.Warning, null, tint = LocalSilverBpColors.current.danger) },
                        title = { Text(stringResource(R.string.bp_crisis_warning_title)) },
                        text = { Text(stringResource(R.string.bp_crisis_warning_body)) },
                        confirmButton = {
                            ExpressivePrimaryButton(
                                text = stringResource(R.string.confirm),
                                onClick = { vm.acknowledge(current.session.lastSequence) },
                            )
                        },
                    )
                }
                is BpSessionState.Setup -> {
                    SessionMember(current.member)
                    SessionSetup(current.settings, vm::configure)
                    RecordActions(first = true, onRecord = record)
                }
                is BpSessionState.Progress -> {
                    SessionMember(current.member)
                    SessionProgress(current, finish, record, vm::finishEarly)
                }
                is BpSessionState.Summary -> {
                    SessionMember(current.member)
                    BpSessionSummary(current, onEdit, onBack)
                }
            }
        }
    }
}

@Composable
private fun SessionMember(member: Member) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Person, null, tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.bp_session_confirm_owner, displayNameOrFallback(member)),
            style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SessionSetup(config: BpSessionSettings, onChange: (BpSessionSettings) -> Unit) {
    val counts = listOf(2, 3)
    val intervals = listOf(60, 90, 120)
    StandardCard {
        Text(stringResource(R.string.bp_quality_rest), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.bp_session_count), style = MaterialTheme.typography.titleSmall)
        SegmentedControl(
            options = counts.map { stringResource(R.string.bp_session_count_option, it) },
            selectedIndex = counts.indexOf(config.targetCount),
            onSelect = { onChange(config.copy(targetCount = counts[it])) },
        )
        Text(stringResource(R.string.bp_session_interval), style = MaterialTheme.typography.titleSmall)
        SegmentedControl(
            options = intervals.map { stringResource(R.string.bp_session_seconds, it) },
            selectedIndex = intervals.indexOf(config.intervalSeconds),
            onSelect = { onChange(config.copy(intervalSeconds = intervals[it])) },
        )
    }
    StandardCard {
        Text(stringResource(R.string.confirm_reading_tag_arm), style = MaterialTheme.typography.titleSmall)
        SegmentedControl(
            options = Arm.entries.map { it.label() },
            selectedIndex = config.arm.ordinal,
            onSelect = { onChange(config.copy(arm = Arm.entries[it])) },
        )
        Text(stringResource(R.string.confirm_reading_tag_posture), style = MaterialTheme.typography.titleSmall)
        SegmentedControl(
            options = Posture.entries.map { it.label() },
            selectedIndex = config.posture.ordinal,
            onSelect = { onChange(config.copy(posture = Posture.entries[it])) },
        )
        Text(stringResource(R.string.bp_session_medication), style = MaterialTheme.typography.titleSmall)
        SegmentedControl(
            options = listOf(medicationLabel(true), medicationLabel(false)),
            selectedIndex = if (config.beforeMedication) 0 else 1,
            onSelect = { onChange(config.copy(beforeMedication = it == 0)) },
        )
    }
}

@Composable
private fun RecordActions(first: Boolean, onRecord: (Boolean) -> Unit) {
    ExpressivePrimaryButton(
        text = stringResource(if (first) R.string.bp_session_start else R.string.bp_session_next),
        icon = Icons.Filled.CameraAlt,
        onClick = { onRecord(false) },
        fillWidth = true,
    )
    ExpressiveSecondaryButton(
        text = stringResource(R.string.manual_entry),
        icon = Icons.Filled.Edit,
        onClick = { onRecord(true) },
        fillWidth = true,
    )
}

@Composable
private fun SessionProgress(
    state: BpSessionState.Progress,
    finish: FinishStatus,
    onRecord: (Boolean) -> Unit,
    onFinish: () -> Unit,
) {
    val group = state.session
    SessionHero(
        title = stringResource(R.string.bp_session_progress, group.lastSequence, group.targetCount),
        systolic = group.latest.systolic,
        diastolic = group.latest.diastolic,
        pulse = group.latest.pulse,
    )
    if (group.differsTooMuch) SessionQualityHint()
    val seconds = state.remainingSeconds
    if (seconds > 0) {
        val description = stringResource(R.string.bp_session_remaining, seconds)
        StandardCard {
            ReadingStatusLabel(stringResource(R.string.bp_session_countdown), null, icon = Icons.Filled.Schedule)
            Text(
                text = stringResource(R.string.bp_session_clock, seconds / 60, seconds % 60),
                modifier = Modifier.align(Alignment.CenterHorizontally).clearAndSetSemantics {
                    contentDescription = description
                },
                style = MaterialTheme.typography.displayMedium,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = MaterialTheme.typography.headlineMedium.fontSize,
                    maxFontSize = MaterialTheme.typography.displayMedium.fontSize,
                ),
                color = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(R.string.bp_session_leave), style = MaterialTheme.typography.bodyMedium)
        }
    } else if (finish != FinishStatus.Saving) {
        ReadingStatusLabel(
            text = stringResource(R.string.bp_session_ready, group.lastSequence + 1, group.targetCount),
            status = ReadingStatus.Normal,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            icon = Icons.Filled.CheckCircle,
            pill = true,
        )
        RecordActions(first = false, onRecord = onRecord)
    }
    if (finish == FinishStatus.Failed) {
        Text(stringResource(R.string.bp_session_finish_failed), color = MaterialTheme.colorScheme.error)
    }
    ExpressiveSecondaryButton(
        text = stringResource(R.string.bp_session_finish_early),
        onClick = onFinish,
        enabled = finish != FinishStatus.Saving,
        icon = Icons.Filled.StopCircle,
        fillWidth = true,
    )
}
