package com.silverbp.android.ui.exercise

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.ui.coach.ModuleKey
import com.silverbp.android.ui.theme.LocalSilverBpColors

@Composable
@ReadOnlyComposable
fun colorForModule(key: ModuleKey): Color = when (key) {
    ModuleKey.Exercise -> MaterialTheme.colorScheme.primary
    ModuleKey.Diet -> LocalSilverBpColors.current.glucose
    ModuleKey.Sleep -> LocalSilverBpColors.current.low
    ModuleKey.Medication -> LocalSilverBpColors.current.danger
}

/** Keep activity identities consistent between chart keys, routes and history. */
@Composable
@ReadOnlyComposable
fun colorForKind(kind: ActivityKind): Color = when (kind) {
    ActivityKind.Walking -> LocalSilverBpColors.current.normal
    ActivityKind.Running -> LocalSilverBpColors.current.danger
    ActivityKind.BriskWalking -> LocalSilverBpColors.current.glucose
    ActivityKind.Cycling -> LocalSilverBpColors.current.low
    ActivityKind.Treadmill -> LocalSilverBpColors.current.caution
    ActivityKind.IndoorBike -> MaterialTheme.colorScheme.primary
    ActivityKind.Elliptical -> LocalSilverBpColors.current.stage1
    ActivityKind.Rower -> LocalSilverBpColors.current.weight
    ActivityKind.StairClimber -> LocalSilverBpColors.current.crisis
}
