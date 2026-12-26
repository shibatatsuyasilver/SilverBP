package com.silverbp.android.ui.data

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.silverbp.android.ui.history.DateRange
import com.silverbp.android.ui.history.DateRangeMenu
import com.silverbp.android.ui.history.RangeFilterButton

/** Analysis shares the date selection. Sorting and other filters stay in history. */
@Composable
fun DataRangeFilterAction(
    currentRange: DateRange,
    onRange: (DateRange) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        RangeFilterButton(currentRange) { expanded = true }
        DateRangeMenu(
            expanded = expanded,
            onDismiss = { expanded = false },
            currentRange = currentRange,
            onRange = onRange,
        )
    }
}
