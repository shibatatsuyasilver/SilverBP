package com.silverbp.android.ui.backup

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.silverbp.android.R
import com.silverbp.android.backup.MemberMapping
import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.backup.RestorePreview
import com.silverbp.android.backup.RestoreSummary
import com.silverbp.android.settings.PortableSettingsPolicy
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
internal fun RestoreLayout(
    @StringRes title: Int,
    onBack: () -> Unit,
    backEnabled: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(title),
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = backEnabled) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.backup_back))
                    }
                },
            )
        },
    ) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets).imePadding(),
            contentPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
            content = content,
        )
    }
}

@Composable
internal fun RestoreStatus(text: String, caution: Boolean = false) {
    val palette = LocalSilverBpColors.current
    val foreground = if (caution) palette.caution else palette.normal
    val background = if (caution) palette.cautionContainer else palette.normalContainer
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
            .background(background, MaterialTheme.shapes.medium).padding(AppSpacing.sectionGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Icon(
            imageVector = if (caution) Icons.Filled.Warning else Icons.Filled.CheckCircle,
            contentDescription = stringResource(if (caution) R.string.restore_caution else R.string.restore_verified),
            tint = foreground,
        )
        Text(text, color = foreground, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
internal fun GrantImpact(count: Int) {
    if (count > 0) {
        RestoreStatus(stringResource(R.string.restore_grant_impact, count), caution = true)
    } else {
        Text(stringResource(R.string.restore_no_grants), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun TrainingImpact(preview: RestorePreview) {
    if (preview.trainingRemovals > 0) {
        RestoreStatus(stringResource(R.string.restore_training_loss, preview.trainingRemovals), caution = true)
    }
    if (preview.trainingConflicts > 0) {
        RestoreStatus(stringResource(R.string.restore_training_conflicts, preview.trainingConflicts), caution = true)
    }
    if (preview.unmatchedTrainingLinks > 0) {
        RestoreStatus(stringResource(R.string.restore_training_unmatched, preview.unmatchedTrainingLinks), caution = true)
    }
    Text(stringResource(R.string.restore_training_consent), style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun CountLine(@StringRes label: Int, count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            stringResource(R.string.restore_number, count),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun SectionTitle(@StringRes title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.semantics { heading() },
    )
}

/** A mapping or unknown tag uses one lazy item, even for very large backup manifests. */
internal fun LazyListScope.memberMappings(mappings: List<MemberMapping>) {
    if (mappings.isEmpty()) return
    item { SectionTitle(R.string.restore_members) }
    items(mappings) { mapping ->
        val fallback = stringResource(if (mapping.isOwner) R.string.restore_self else R.string.restore_member)
        val source = mapping.sourceName?.takeIf { it.isNotBlank() } ?: fallback
        val target = mapping.targetName?.takeIf { it.isNotBlank() } ?: fallback
        val text = when {
            mapping.skipped -> stringResource(R.string.restore_skipped_member, source)
            mapping.legacy && mapping.replacesOwner -> stringResource(R.string.restore_legacy_replace)
            mapping.legacy -> stringResource(R.string.restore_legacy_owner, target)
            mapping.replacesOwner -> stringResource(R.string.restore_replace_owner, source)
            mapping.remapped -> stringResource(R.string.restore_remap_owner, source, target)
            mapping.newOwner -> stringResource(R.string.restore_new_owner, source)
            mapping.isOwner -> stringResource(R.string.restore_same_owner, source)
            else -> stringResource(R.string.restore_member_mapping, source, target)
        }
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

internal fun LazyListScope.recordDetails(
    summary: RestoreSummary,
    recordCounts: Map<SyncEntityType, Int>? = null,
) {
    val types = SyncEntityType.entries.filter {
        it in summary.counts || it in summary.removedByReplace || it in summary.cascadeDeletes ||
            recordCounts?.containsKey(it) == true
    }
    item {
        SectionTitle(if (recordCounts == null) R.string.restore_actual_details else R.string.restore_expected_details)
        Text(stringResource(R.string.restore_nonzero), style = MaterialTheme.typography.bodySmall)
    }
    items(types) { type ->
        StandardCard(title = stringResource(typeLabel(type)), contentPadding = AppSpacing.compactCardPadding) {
            if (recordCounts != null) {
                Text(
                    stringResource(R.string.restore_in_backup, recordCounts[type] ?: 0),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            DecisionCounts(
                summary.counts[type].orEmpty(),
                summary.removedByReplace[type] ?: 0,
                summary.cascadeDeletes[type] ?: 0,
            )
        }
    }
    if (summary.unknownRecords.isNotEmpty()) {
        item { SectionTitle(R.string.restore_unknown_types) }
        items(summary.unknownRecords.entries.toList()) { (tag, count) ->
            Text(stringResource(R.string.restore_unknown_tag, tag, count), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Wrap whole label/count pairs instead of clipping a wide diff table at larger font scales. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecisionCounts(counts: Map<RestoreDecision, Int>, removed: Int, cascaded: Int) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        RestoreDecision.entries.forEach { decision ->
            val count = counts[decision] ?: 0
            if (count > 0) DecisionMetric(decisionLabel(decision), count)
        }
        if (removed > 0) DecisionMetric(R.string.restore_removed, removed)
        if (cascaded > 0) DecisionMetric(R.string.restore_cascade, cascaded)
    }
}

@Composable
private fun DecisionMetric(@StringRes label: Int, count: Int) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
        Text(
            stringResource(R.string.restore_number, count),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@StringRes
internal fun decisionLabel(decision: RestoreDecision): Int = when (decision) {
    RestoreDecision.Insert -> R.string.restore_insert
    RestoreDecision.Update -> R.string.restore_update
    RestoreDecision.Delete -> R.string.restore_delete
    RestoreDecision.RecordTombstone -> R.string.restore_tombstone
    RestoreDecision.KeepNewerLocal -> R.string.restore_local_newer
    RestoreDecision.Duplicate -> R.string.restore_duplicate
    RestoreDecision.RemapOwner -> R.string.restore_remap
    RestoreDecision.SkipUnsupported -> R.string.restore_unsupported
    RestoreDecision.SkipInvalid -> R.string.restore_invalid
    RestoreDecision.Failed -> R.string.restore_failed
}

@StringRes
private fun typeLabel(type: SyncEntityType): Int = when (type) {
    SyncEntityType.BP_READING -> R.string.restore_type_bp
    SyncEntityType.USER_PROFILE -> R.string.restore_type_profile
    SyncEntityType.MEDICATION -> R.string.restore_type_medication
    SyncEntityType.MEDICATION_REVISION -> R.string.medication_changes
    SyncEntityType.MEDICATION_SCHEDULE -> R.string.restore_type_schedule
    SyncEntityType.TAG -> R.string.restore_type_tag
    SyncEntityType.READING_TAG -> R.string.restore_type_reading_tag
    SyncEntityType.EXERCISE_SESSION -> R.string.restore_type_exercise
    SyncEntityType.ROUTE_POINT -> R.string.restore_type_route
    SyncEntityType.ACHIEVEMENT -> R.string.restore_type_achievement
    SyncEntityType.DAILY_STEP_LOG -> R.string.restore_type_steps
    SyncEntityType.CHAT_SESSION -> R.string.restore_type_chat
    SyncEntityType.CHAT_MESSAGE -> R.string.restore_type_message
    SyncEntityType.COACH_PLAN -> R.string.restore_type_plan
    SyncEntityType.COACH_TASK -> R.string.restore_type_task
    SyncEntityType.SLEEP_LOG -> R.string.restore_type_sleep
    SyncEntityType.DIET_CHECK -> R.string.restore_type_diet
    SyncEntityType.MEDICATION_DOSE -> R.string.restore_type_dose
    SyncEntityType.EXERCISE_CATALOG_ITEM -> R.string.restore_type_catalog
    SyncEntityType.STRENGTH_WORKOUT_SESSION -> R.string.restore_type_strength
    SyncEntityType.STRENGTH_WORKOUT_TEMPLATE -> R.string.restore_type_strength_template
    SyncEntityType.STRENGTH_WORKOUT_TEMPLATE_ITEM -> R.string.restore_type_strength_template_item
    SyncEntityType.TRAINING_PROFILE -> R.string.restore_type_training_profile
    SyncEntityType.TRAINING_FEEDBACK -> R.string.restore_type_training_feedback
    SyncEntityType.TRAINING_WEEK -> R.string.restore_type_training_week
    SyncEntityType.TRAINING_TASK_DETAIL -> R.string.restore_type_training_task
    SyncEntityType.TRAINING_TASK_SESSION -> R.string.restore_type_training_match
    SyncEntityType.TRAINING_CHECKIN -> R.string.restore_type_training_checkin
    SyncEntityType.SET_LOG -> R.string.restore_type_set
    SyncEntityType.BP_WORKOUT_ASSOCIATION -> R.string.restore_type_bp_workout
    SyncEntityType.FOOD_LOG -> R.string.restore_type_food
    SyncEntityType.MEMBER -> R.string.restore_type_member
    SyncEntityType.GLUCOSE_READING -> R.string.restore_type_glucose
    SyncEntityType.WEIGHT_LOG -> R.string.restore_type_weight
    SyncEntityType.CARE_SHARE -> R.string.restore_type_care
    SyncEntityType.SETTINGS_KV -> R.string.restore_type_settings
    SyncEntityType.BLOB_META -> R.string.restore_type_blob
}

/** Display which preferences change without exposing the values or credentials. */
@Composable
internal fun SettingGroups(keys: Set<String>) {
    keys.map { key ->
        when (key) {
            "user_nickname", "app_theme_mode" -> R.string.restore_settings_profile
            "glucose_unit", "weight_unit", "guideline", "enable_health_connect" -> R.string.restore_settings_health
            "gemini_api_key" -> R.string.restore_settings_api
            PortableSettingsPolicy.CHAT_INCLUDE_RECORDS,
            PortableSettingsPolicy.CHAT_HEALTH_POLICY -> R.string.restore_settings_chat_health
            PortableSettingsPolicy.COACH_HEALTH_POLICY -> R.string.restore_settings_coach_health
            "chat_persona", "system_prompt",
            "gemini_model", "selected_model_id", "model_downloaded", "max_num_tokens",
            "enable_speculative_decoding", "recognition_backend", "vision_backend_override",
            "allow_cellular_download" -> R.string.restore_settings_ai
            "auto_backup_frequency" -> R.string.restore_settings_backup
            else -> R.string.restore_settings_coach
        }
    }.distinct().forEach { label ->
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    }
}
