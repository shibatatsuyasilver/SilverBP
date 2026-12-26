package com.silverbp.android.ui.strength

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.exercise.ExerciseMath
import com.silverbp.android.strength.DifficultyFeedback
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.HeroCard
import com.silverbp.android.ui.components.HeroPulsePill
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.exercise.PostWorkoutBpCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape

/**
 * System back deliberately stays unhandled here: it leaves the Finished
 * snapshot in the live store, and the strength library's resume dialog routes
 * the user back to this summary (via the session route's Finished forward).
 * Only 儲存/捨棄 clear the store. Known limitation: the snapshot is in-memory
 * only and lost on process death (cardio-style checkpoint is a v1.1 item).
 */
@Composable
fun WorkoutSummaryScreen(
    onSaved: () -> Unit,
    onDiscard: () -> Unit,
    onMeasureBp: () -> Unit = {},
    vm: WorkoutSummaryViewModel = viewModel(),
) {
    val saving by vm.saving.collectAsStateWithLifecycle()
    val hasRecentPostBp by vm.hasRecentPostBp.collectAsStateWithLifecycle()
    val live = vm.live
    var selected by remember { mutableStateOf<DifficultyFeedback?>(null) }

    LifecycleResumeEffect(Unit) {
        vm.refreshHasRecentPostBp()
        onPauseOrDispose { }
    }

    if (live == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.strength_session_empty))
        }
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        Text(
            stringResource(R.string.strength_summary_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        HeroCard {
            Text(
                stringResource(R.string.strength_summary_total_sets, live.completedSets),
                style = MaterialTheme.typography.headlineLarge,
            )
            HeroPulsePill(
                text = stringResource(
                    R.string.strength_summary_duration,
                    ExerciseMath.formatDuration(System.currentTimeMillis() - live.startedAtMillis),
                ),
                icon = Icons.Filled.Timer,
            )
        }

        StandardCard(title = stringResource(R.string.strength_summary_feeling)) {
            val options = listOf(
                DifficultyFeedback.TooEasy to stringResource(R.string.strength_summary_too_easy),
                DifficultyFeedback.JustRight to stringResource(R.string.strength_summary_just_right),
                DifficultyFeedback.TooHard to stringResource(R.string.strength_summary_too_hard),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            ) {
                options.forEach { (difficulty, label) ->
                    ExpressiveFilterChip(
                        label = label,
                        selected = selected == difficulty,
                        onClick = { selected = difficulty },
                    )
                }
            }
        }

        PostWorkoutBpCard(
            hasRecentPostBp = hasRecentPostBp,
            onMeasureBp = onMeasureBp,
        )

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            OutlinedButton(
                onClick = { vm.discard(onDiscard) },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = AppSpacing.buttonHeight),
                shape = PillShape,
                enabled = !saving,
            ) { Text(stringResource(R.string.strength_summary_discard)) }
            ExpressivePrimaryButton(
                text = stringResource(R.string.strength_summary_save),
                onClick = { selected?.let { vm.save(it, onSaved) } },
                modifier = Modifier.weight(1f),
                icon = Icons.Filled.Check,
                enabled = !saving && selected != null,
            )
        }
    }
}
