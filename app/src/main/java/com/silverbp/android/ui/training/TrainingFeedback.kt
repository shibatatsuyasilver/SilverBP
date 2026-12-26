package com.silverbp.android.ui.training

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.flow.MutableStateFlow

/** Held by the summary ViewModel while the user measures BP or rotates the device. */
class FeedbackDraft(
    type: String,
    difficulty: DifficultyFeedback? = null,
    private val persist: suspend (TrainingFeedbackEntity) -> Unit = { ServiceLocator.trainingRepository.saveFeedback(it) },
) {
    val value = MutableStateFlow(TrainingFeedbackEntity(type, "", difficultyRaw = difficulty?.raw))

    suspend fun saveFor(sessionId: String) {
        val input = value.value
        if (!input.hasAnswers()) return
        persist(input.copy(sessionId = sessionId, id = "${input.sessionType}:$sessionId"))
    }
}

internal fun TrainingFeedbackEntity.hasAnswers() = sessionRpe != null || difficultyRaw != null ||
    fatigueLevel != null || sorenessLevel != null || discomfortReported || !painNotes.isNullOrBlank()

@Composable
internal fun FeedbackCard(
    draft: FeedbackDraft,
    saving: Boolean,
    onDifficulty: (DifficultyFeedback?) -> Unit = {},
) {
    val input by draft.value.collectAsStateWithLifecycle()
    FeedbackForm(input) { next ->
        if (!saving) {
            if (input.difficultyRaw != next.difficultyRaw) {
                onDifficulty(next.difficultyRaw?.let(DifficultyFeedback::fromRaw))
            }
            draft.value.value = next
        }
    }
}

@Composable
internal fun FeedbackForm(input: TrainingFeedbackEntity, update: (TrainingFeedbackEntity) -> Unit) {
    StandardCard(title = stringResource(R.string.strength_summary_feeling)) {
        Text(stringResource(R.string.training_optional), style = MaterialTheme.typography.bodyMedium)
        Rating(R.string.training_rpe, input.sessionRpe) { update(input.copy(sessionRpe = it)) }
        Text(stringResource(R.string.training_rpe_scale), style = MaterialTheme.typography.bodyMedium)
        Choices(
            R.string.training_difficulty,
            listOf(
                DifficultyFeedback.TooEasy.raw to R.string.strength_summary_too_easy,
                DifficultyFeedback.JustRight.raw to R.string.strength_summary_just_right,
                DifficultyFeedback.TooHard.raw to R.string.strength_summary_too_hard,
            ), input.difficultyRaw,
        ) { update(input.copy(difficultyRaw = it.takeUnless { raw -> raw == input.difficultyRaw })) }
        Toggle(R.string.training_discomfort, input.discomfortReported) {
            update(input.copy(discomfortReported = it, painNotes = if (it) input.painNotes else null))
        }
        if (input.discomfortReported) {
            EmergencyWarning()
            OutlinedTextField(
                value = input.painNotes.orEmpty(),
                onValueChange = { update(input.copy(painNotes = it.take(500))) },
                label = { Text(stringResource(R.string.training_pain_notes)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        RecoveryRatings(input.fatigueLevel, input.sorenessLevel) { fatigue, soreness ->
            update(input.copy(fatigueLevel = fatigue, sorenessLevel = soreness))
        }
    }
}

@Composable
internal fun RecoveryRatings(fatigue: Int?, soreness: Int?, update: (Int?, Int?) -> Unit) {
    Text(stringResource(R.string.training_recovery_scale), style = MaterialTheme.typography.bodyMedium)
    Rating(R.string.training_fatigue, fatigue) { update(it, soreness) }
    Rating(R.string.training_soreness, soreness) { update(fatigue, it) }
}

@Composable
internal fun EmergencyWarning() {
    Row(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error)
        Text(
            stringResource(R.string.training_warning_emergency),
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun Rating(label: Int, value: Int?, update: (Int?) -> Unit) {
    val question = stringResource(label)
    Text(question, style = MaterialTheme.typography.titleSmall)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        for (n in 0..10) {
            ExpressiveFilterChip(
                n.toString(), n == value, { update(n.takeIf { it != value }) },
                modifier = Modifier.semantics { contentDescription = "$question, $n" },
            )
        }
    }
}

@Composable
internal fun <T> Choices(label: Int, options: List<Pair<T, Int>>, value: T?, select: (T) -> Unit) {
    Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        options.forEach { (option, text) ->
            ExpressiveFilterChip(stringResource(text), option == value, { select(option) })
        }
    }
}

@Composable
internal fun Toggle(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
            .toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
    }
}
