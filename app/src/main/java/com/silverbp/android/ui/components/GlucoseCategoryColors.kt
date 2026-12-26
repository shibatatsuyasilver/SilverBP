package com.silverbp.android.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.core.GlucoseCategory
import com.silverbp.android.ui.theme.LocalSilverBpColors

fun statusFor(category: GlucoseCategory): ReadingStatus = when (category) {
    GlucoseCategory.VeryLow -> ReadingStatus.Crisis
    GlucoseCategory.Low -> ReadingStatus.Low
    GlucoseCategory.Normal -> ReadingStatus.Normal
    GlucoseCategory.Elevated -> ReadingStatus.Caution
    GlucoseCategory.High -> ReadingStatus.High
}

@Composable
@ReadOnlyComposable
fun glucoseColorFor(category: GlucoseCategory): Color =
    statusFor(category).foreground(LocalSilverBpColors.current)

/** Localized label for a [GlucoseCategory] (Composable; uses the glucose string set). */
@Composable
@ReadOnlyComposable
fun glucoseCategoryLabel(category: GlucoseCategory): String = stringResource(
    when (category) {
        GlucoseCategory.VeryLow -> R.string.category_verylow
        GlucoseCategory.Low -> R.string.category_low
        GlucoseCategory.Normal -> R.string.category_normal
        GlucoseCategory.Elevated -> R.string.category_elevated
        GlucoseCategory.High -> R.string.category_high
    },
)

/** Localized label for a [com.silverbp.android.core.MeasureContext]. */
@Composable
@ReadOnlyComposable
fun measureContextLabel(context: com.silverbp.android.core.MeasureContext): String = stringResource(
    when (context) {
        com.silverbp.android.core.MeasureContext.Fasting -> R.string.context_fasting
        com.silverbp.android.core.MeasureContext.BeforeMeal -> R.string.context_before_meal
        com.silverbp.android.core.MeasureContext.AfterMeal -> R.string.context_after_meal
        com.silverbp.android.core.MeasureContext.Bedtime -> R.string.context_bedtime
        com.silverbp.android.core.MeasureContext.Random -> R.string.context_random
    },
)

/** Localized label for a [com.silverbp.android.core.GlucoseUnit]. */
@Composable
@ReadOnlyComposable
fun glucoseUnitLabel(unit: com.silverbp.android.core.GlucoseUnit): String = stringResource(
    when (unit) {
        com.silverbp.android.core.GlucoseUnit.Mgdl -> R.string.glucose_unit_mgdl
        com.silverbp.android.core.GlucoseUnit.Mmol -> R.string.glucose_unit_mmol
    },
)

/**
 * Formats a canonical mg/dL value for display in [unit]: an integer for mg/dL
 * (the Taiwanese meter convention), one decimal place for mmol/L. mg/dL
 * **rounds** rather than truncates so display matches the value the user saved
 * (a stored 199.978 from a mmol round-trip shows as 200, not 199) — consistent
 * with [com.silverbp.android.ui.confirm.GlucoseDraft.Companion.formatValue].
 */
fun formatGlucoseValue(valueMgdl: Double, unit: com.silverbp.android.core.GlucoseUnit): String =
    when (unit) {
        com.silverbp.android.core.GlucoseUnit.Mgdl -> Math.round(valueMgdl).toString()
        com.silverbp.android.core.GlucoseUnit.Mmol ->
            "%.1f".format(com.silverbp.android.core.GlucoseUnit.mgdlToMmol(valueMgdl))
    }
