package com.silverbp.android.ui.theme

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp

object AppSpacing {
    val screenH = 16.dp
    val screenV = 16.dp
    val sectionGap = 12.dp
    val itemGap = 8.dp
    val tight = 4.dp
    val cardPadding = 16.dp
    val compactCardPadding = 14.dp
    val cardCorner = 20.dp
    val heroCorner = 26.dp
    val touchTarget = 48.dp
    val buttonHeight = 56.dp

    // The tab scaffold already accounts for the navigation bar and system insets.
    val fabClearance = buttonHeight + screenV * 2
    val tabContentPadding = PaddingValues(start = screenH, end = screenH, top = screenV, bottom = fabClearance)
}
