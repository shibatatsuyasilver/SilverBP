package com.silverbp.android.ui.exercise.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.PillShape
import java.text.NumberFormat
import java.util.Locale

/**
 * Lightweight today-progress card placed above [com.silverbp.android.ui
 * .exercise.components.MedalShowcaseCard]. Shows the current step count
 * and a progress bar toward the user's daily goal — gives the daily-step
 * medals a visible target on the home screen.
 */
@Composable
fun TodayStepsCard(
    todaySteps: Int,
    dailyGoal: Int,
    modifier: Modifier = Modifier,
) {
    val numberFormat = remember { NumberFormat.getIntegerInstance(Locale.getDefault()) }
    val progress = if (dailyGoal <= 0) 0f
        else (todaySteps.toFloat() / dailyGoal.toFloat()).coerceIn(0f, 1f)

    StandardCard(
        title = stringResource(R.string.exercise_today_steps),
        modifier = modifier,
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Text(
                numberFormat.format(todaySteps),
                style = MaterialTheme.typography.displaySmall,
                modifier = Modifier.alignByBaseline(),
            )
            Text(
                stringResource(R.string.medal_today_target, numberFormat.format(dailyGoal)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline(),
            )
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(PillShape),
            color = if (progress >= 1f) LocalSilverBpColors.current.normal else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}
