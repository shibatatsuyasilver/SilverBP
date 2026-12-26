package com.silverbp.android.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.silverbp.android.R
import com.silverbp.android.core.WeightCategory
import com.silverbp.android.ui.theme.LocalSilverBpColors

fun statusFor(category: WeightCategory): ReadingStatus = when (category) {
    WeightCategory.Underweight -> ReadingStatus.Low
    WeightCategory.Normal -> ReadingStatus.Normal
    WeightCategory.Overweight -> ReadingStatus.Caution
    WeightCategory.Obese -> ReadingStatus.High
}

@Composable
@ReadOnlyComposable
fun weightColorFor(category: WeightCategory): Color =
    statusFor(category).foreground(LocalSilverBpColors.current)

/** Localized label for a [WeightCategory] (Composable; uses the weight string set). */
@Composable
@ReadOnlyComposable
fun weightCategoryLabel(category: WeightCategory): String = stringResource(
    when (category) {
        WeightCategory.Underweight -> R.string.weight_category_underweight
        WeightCategory.Normal -> R.string.weight_category_normal
        WeightCategory.Overweight -> R.string.weight_category_overweight
        WeightCategory.Obese -> R.string.weight_category_obese
    },
)
