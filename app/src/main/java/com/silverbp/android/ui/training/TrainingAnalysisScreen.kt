package com.silverbp.android.ui.training

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.training.FeedbackSession
import com.silverbp.android.training.ModalityReport
import com.silverbp.android.training.TrainingConfidence
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.TrainingSnapshot
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroLabel
import com.silverbp.android.ui.components.HeroPulsePill
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
fun TrainingLink(open: () -> Unit) {
    ExpressiveSecondaryButton(
        stringResource(R.string.training_title), open, icon = Icons.Default.BarChart, fillWidth = true,
    )
}

/** A root destination above either tab. Editors share the owner snapshot with the analysis. */
@Composable
fun TrainingAnalysisScreen(
    onBack: () -> Unit,
    onMeasure: () -> Unit,
    onBpInsights: () -> Unit,
    onOpenSchedule: () -> Unit,
    vm: TrainingViewModel = viewModel(),
    onSettings: () -> Unit = {},
) {
    LifecycleResumeEffect(vm) {
        vm.start()
        onPauseOrDispose { vm.stop() }
    }
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val profile = vm.profileDraft
    val checkin = vm.checkinDraft
    val feedback = vm.feedbackDraft
    val title = when {
        profile != null -> R.string.training_profile
        checkin != null -> R.string.training_checkin
        feedback != null -> R.string.training_feedback
        else -> R.string.training_title
    }
    val editing = title != R.string.training_title
    val back = { if (!saving) { if (editing) vm.closeEditor() else onBack() } }
    BackHandler(enabled = editing || saving) { back() }
    Scaffold(topBar = {
        AppTopBar(stringResource(title), navigationIcon = {
            IconButton(onClick = back) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
            }
        })
    }) { padding ->
        key(title) {
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())
                    .padding(AppSpacing.screenH),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            ) {
                val state = snapshot
                when {
                    state == null && error -> {
                        Text(stringResource(R.string.training_unavailable))
                        ExpressivePrimaryButton(stringResource(R.string.retry), vm::retry)
                    }
                    state == null -> CircularProgressIndicator()
                    profile != null -> TrainingProfile(profile, state.report, saving, { vm.profileDraft = it }) {
                        vm.saveProfile(profile, vm::closeEditor)
                    }
                    checkin != null -> Checkin(checkin, saving, { vm.checkinDraft = it }) {
                        vm.checkin(checkin, vm::closeEditor)
                    }
                    feedback != null -> EditFeedback(feedback, saving, vm)
                    else -> Overview(state, vm, saving, onMeasure, onBpInsights, onOpenSchedule, onSettings)
                }
                if (error && state != null) Text(stringResource(R.string.training_save_error), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun Overview(
    state: TrainingSnapshot,
    vm: TrainingViewModel,
    saving: Boolean,
    onMeasure: () -> Unit,
    onBpInsights: () -> Unit,
    onOpenSchedule: () -> Unit,
    onSettings: () -> Unit,
) {
    val report = state.report
    val profile = state.profile
    val unconfirmed = profile.assessmentVersion == 0
    HeroCard {
        HeroLabel(stringResource(R.string.training_overview), icon = Icons.Default.BarChart)
        if (unconfirmed) {
            Text(stringResource(R.string.training_welcome), style = MaterialTheme.typography.bodyLarge)
        } else {
            Text(stringResource(R.string.training_pair, stringResource(R.string.training_cardio),
                stringResource(report.cardio.level.labelRes)), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.training_pair, stringResource(R.string.training_strength),
                stringResource(report.strength.level.labelRes)), style = MaterialTheme.typography.headlineMedium)
            if (profile.gentleMode) {
                HeroPulsePill(stringResource(R.string.training_gentle), icon = Icons.Default.Favorite)
                Text(stringResource(R.string.training_gentle_hint))
            }
            ExpressiveSecondaryButton(stringResource(R.string.schedule_title), onOpenSchedule, fillWidth = true)
        }
        ExpressiveSecondaryButton(
            stringResource(if (unconfirmed) R.string.training_start_setup else R.string.training_profile),
            onClick = {
                vm.profileDraft = if (unconfirmed) profile.answerExperience(true, profile.cardioExperienceMonths)
                    .answerExperience(false, profile.strengthExperienceMonths) else profile
            }, fillWidth = true,
        )
    }
    SafetyCard(state, onMeasure, onBpInsights) {
        vm.checkinDraft = state.checkin ?: TrainingCheckinEntity(
            profile.ownerId, state.today.toString(), state.zone.id, readinessRaw = "",
        )
    }
    LevelPrompts(state, saving) { cardio, accept, _ -> vm.respond(cardio, accept) }
    TrainingAiCard(state, state.currentPlan, onSettings)
    TrainingMetrics(state, onEdit = { vm.feedbackDraft = it })
    Text(stringResource(R.string.training_disclaimer), style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun LevelPrompts(state: TrainingSnapshot, saving: Boolean, respond: (Boolean, Boolean, String) -> Unit) {
    if (!state.safety.canProgress || state.report.safetyHold) return
    val report = state.report
    for (cardio in listOf(true, false)) {
        val modality = if (cardio) report.cardio else report.strength
        val suggested = modality.suggestedLevel ?: continue
        val name = stringResource(if (cardio) R.string.training_cardio else R.string.training_strength)
        StandardCard(title = stringResource(R.string.training_suggest, name, stringResource(suggested.labelRes))) {
            Text(stringResource(if (suggested > modality.level) R.string.training_upgrade else R.string.training_downgrade))
            ExpressivePrimaryButton(stringResource(R.string.training_accept), { respond(cardio, true, suggested.raw) }, enabled = !saving)
            ExpressiveSecondaryButton(stringResource(R.string.training_decline), { respond(cardio, false, suggested.raw) }, enabled = !saving)
        }
    }
}

@Composable
internal fun Estimate(modality: ModalityReport) {
    val confidence = when (modality.confidence) {
        TrainingConfidence.LOW -> R.string.training_low
        TrainingConfidence.MEDIUM -> R.string.training_medium
        TrainingConfidence.HIGH -> R.string.training_high
        TrainingConfidence.LONG_TERM -> R.string.training_long_term
    }
    Text(
        stringResource(R.string.training_estimate, stringResource(modality.estimatedLevel.labelRes),
            stringResource(confidence)), style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun SafetyCard(state: TrainingSnapshot, onMeasure: () -> Unit, onBpInsights: () -> Unit, onCheckin: () -> Unit) {
    val colors = LocalSilverBpColors.current
    val ok = state.safety == TrainingSafety.Allow && !state.report.safetyHold && !state.report.recoveryFlag
    val tint = when {
        ok -> colors.normal
        state.safety in setOf(TrainingSafety.Block, TrainingSafety.Emergency, TrainingSafety.Review) -> colors.danger
        else -> colors.caution
    }
    StandardCard(title = stringResource(R.string.training_safety), accent = tint) {
        if (state.safety == TrainingSafety.Emergency) {
            EmergencyWarning()
        } else Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap)) {
            Icon(if (ok) Icons.Default.CheckCircle else Icons.Default.Warning, null, tint = tint)
            val reason = state.safety.reasonRes ?: when {
                state.report.safetyHold -> R.string.training_recovery_rest
                state.report.recoveryFlag -> R.string.training_recovery_light
                else -> R.string.training_clear
            }
            Text(stringResource(reason), style = MaterialTheme.typography.bodyLarge)
        }
        if (state.safety.canSchedule && !state.safety.canProgress) Text(stringResource(R.string.training_light_only))
        if (state.safety != TrainingSafety.Allow && state.safety != TrainingSafety.Emergency) {
            ExpressiveSecondaryButton(stringResource(R.string.bpworkout_gate_measure), onMeasure, fillWidth = true)
        }
        Text(stringResource(R.string.training_pair, stringResource(R.string.training_readiness),
            stringResource(readiness.firstOrNull { it.first == state.checkin?.readinessRaw }?.second ?: R.string.training_unknown)))
        ExpressivePrimaryButton(stringResource(R.string.training_checkin), onCheckin, fillWidth = true)
        ExpressiveSecondaryButton(stringResource(R.string.bpworkout_insights_title), onBpInsights, fillWidth = true)
    }
}

private val readiness = listOf(
    "ready" to R.string.training_ready, "tired" to R.string.training_tired, "rest" to R.string.training_rest,
    "pain" to R.string.training_pain, "emergency" to R.string.training_emergency,
)

@Composable
private fun Checkin(
    draft: TrainingCheckinEntity,
    saving: Boolean,
    update: (TrainingCheckinEntity) -> Unit,
    save: () -> Unit,
) {
    StandardCard(title = draft.localDate) {
        Choices(R.string.training_readiness, readiness, draft.readinessRaw) { update(draft.copy(readinessRaw = it)) }
        if (draft.readinessRaw in setOf("pain", "emergency")) EmergencyWarning()
        Choices(R.string.training_sleep, listOf("good" to R.string.training_good, "poor" to R.string.training_poor),
            draft.sleepQualityRaw) { update(draft.copy(sleepQualityRaw = if (draft.sleepQualityRaw == it) null else it)) }
        RecoveryRatings(draft.fatigueLevel, draft.sorenessLevel) { fatigue, soreness ->
            update(draft.copy(fatigueLevel = fatigue, sorenessLevel = soreness))
        }
        ExpressivePrimaryButton(stringResource(R.string.save), save, enabled = !saving && draft.readinessRaw.isNotBlank(), fillWidth = true)
    }
}

@Composable
private fun EditFeedback(item: FeedbackSession, saving: Boolean, vm: TrainingViewModel) {
    var delete by rememberSaveable { mutableStateOf(false) }
    FeedbackForm(item.feedback) { vm.feedbackDraft = item.copy(feedback = it) }
    ExpressivePrimaryButton(
        stringResource(R.string.save), { vm.feedback(item.feedback, false, vm::closeEditor) },
        enabled = !saving && item.feedback.hasAnswers(), fillWidth = true,
    )
    if (item.rated) {
        ExpressiveSecondaryButton(stringResource(R.string.delete), { delete = true }, enabled = !saving)
        if (delete) AlertDialog(
            onDismissRequest = { delete = false },
            title = { Text(stringResource(R.string.training_delete)) },
            confirmButton = {
                TextButton(onClick = { delete = false; vm.feedback(item.feedback, true, vm::closeEditor) }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = { TextButton(onClick = { delete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
