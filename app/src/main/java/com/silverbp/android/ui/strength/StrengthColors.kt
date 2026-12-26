package com.silverbp.android.ui.strength

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.silverbp.android.ui.theme.LocalSilverBpColors

val FavoriteTagColor: Color
    @Composable @ReadOnlyComposable get() = LocalSilverBpColors.current.caution
