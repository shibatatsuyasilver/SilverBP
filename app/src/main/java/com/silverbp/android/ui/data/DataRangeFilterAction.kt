package com.silverbp.android.ui.data

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.silverbp.android.R
import com.silverbp.android.ui.history.DateRange
import com.silverbp.android.ui.history.DateRangeMenu
import com.silverbp.android.ui.history.label

/** Analysis shares the date selection. Sorting and other filters stay in history. */
@Composable
fun DataRangeFilterAction(
    currentRange: DateRange,
    onRange: (DateRange) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val label = currentRange.label()
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { stateDescription = label },
        ) {
            Icon(
                Icons.Filled.FilterList,
                contentDescription = stringResource(R.string.a11y_filter_readings),
            )
        }
        DateRangeMenu(
            expanded = expanded,
            onDismiss = { expanded = false },
            currentRange = currentRange,
            onRange = onRange,
        )
    }
}
