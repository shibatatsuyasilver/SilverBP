package com.silverbp.android.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.silverbp.android.R
import com.silverbp.android.core.search.ReadingCriteria
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape

/** The app bar keeps search reachable even after scrolling far down the timeline. */
@Composable
internal fun ReadingSearchAction(vm: UnifiedHistoryViewModel, onClick: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val keyword by vm.search.keyword.collectAsStateWithLifecycle()
    IconButton(onClick = onClick, modifier = Modifier.size(AppSpacing.touchTarget)) {
        BadgedBox(badge = { if (state.hasFilters(keyword)) Badge(containerColor = MaterialTheme.colorScheme.primary) }) {
            Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.history_search_notes))
        }
    }
}

internal fun UnifiedHistoryUiState.hasFilters(keyword: String): Boolean =
    keyword.isNotBlank() || range != DateRange.All || criteria != ReadingCriteria()

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadingSearchBar(
    state: UnifiedHistoryUiState,
    keyword: String,
    search: UnifiedHistorySearch,
    focusRequested: Boolean,
    onFocused: () -> Unit,
    onCalendar: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val requester = remember { FocusRequester() }
    var showDates by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    val details = state.criteria.summaryLabels(state.glucoseUnit, state.weightUnit)
    val filters = details.size + listOf(
        state.range != DateRange.All,
        state.criteria.types.size != ReadingType.entries.size,
        keyword.isNotBlank(),
    ).count { it }

    LaunchedEffect(focusRequested) {
        if (focusRequested) {
            requester.requestFocus()
            onFocused()
        }
    }

    StandardCard(contentPadding = AppSpacing.sectionGap) {
        OutlinedTextField(
            value = keyword,
            shape = MaterialTheme.shapes.small,
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
            ),
            onValueChange = search::setKeyword,
            modifier = Modifier.fillMaxWidth().focusRequester(requester),
            label = { Text(stringResource(R.string.history_search_notes)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (keyword.isNotEmpty()) {
                    IconButton(onClick = { search.setKeyword("") }) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.history_search_clear_keyword))
                    }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            Box {
                ExpressiveFilterChip(
                    label = if (state.range == DateRange.All) stringResource(R.string.history_search_all_dates)
                        else state.range.label(),
                    selected = state.range != DateRange.All,
                    onClick = {
                        focus.clearFocus()
                        showDates = true
                    },
                )
                DateRangeMenu(showDates, { showDates = false }, state.range, search::setRange)
            }
            TypeFilter(state.criteria.types) { types -> search.apply(state.criteria.copy(types = types)) }
            ExpressiveFilterChip(
                label = stringResource(R.string.history_search_more),
                selected = details.isNotEmpty(),
                onClick = {
                    focus.clearFocus()
                    showAdvanced = true
                },
            )
        }
        if (details.isNotEmpty()) {
            Text(
                details.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                if (filters > 0) {
                    Text(
                        pluralStringResource(R.plurals.history_search_filters, filters, filters),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.background(MaterialTheme.colorScheme.primaryContainer, PillShape)
                            .padding(horizontal = AppSpacing.itemGap, vertical = AppSpacing.tight),
                    )
                }
                if (!state.isLoading && !state.error) {
                    Text(
                        pluralStringResource(R.plurals.history_search_count, state.count, state.count),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            TextButton(
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                onClick = onCalendar,
            ) {
                Icon(Icons.Filled.CalendarMonth, contentDescription = null)
                Text(stringResource(R.string.calendar_entry), modifier = Modifier.padding(start = AppSpacing.tight))
            }
            if (filters > 0) {
                TextButton(
                    modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
                    onClick = {
                        focus.clearFocus()
                        search.clearAll()
                    },
                ) { Text(stringResource(R.string.history_search_clear_all)) }
            }
        }
    }
    if (showAdvanced) {
        AdvancedFilterSheet(
            criteria = state.criteria,
            glucoseUnit = state.glucoseUnit,
            weightUnit = state.weightUnit,
            onDismiss = { showAdvanced = false },
            onApply = {
                search.apply(it)
                showAdvanced = false
            },
        )
    }
}

@Composable
private fun TypeFilter(types: Set<ReadingType>, onChange: (Set<ReadingType>) -> Unit) {
    val focus = LocalFocusManager.current
    var expanded by remember { mutableStateOf(false) }
    val all = types.size == ReadingType.entries.size
    val allLabel = stringResource(R.string.history_search_all_types)
    Box {
        ExpressiveFilterChip(
            label = if (all) allLabel else types.map { it.label() }.joinToString(" / "),
            selected = !all,
            onClick = {
                focus.clearFocus()
                expanded = true
            },
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = MaterialTheme.shapes.medium,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            DropdownMenuItem(
                modifier = Modifier.heightIn(min = AppSpacing.touchTarget).semantics { selected = all },
                text = { Text(allLabel) },
                leadingIcon = { Checkbox(checked = all, onCheckedChange = null) },
                onClick = {
                    onChange(ReadingType.entries.toSet())
                    expanded = false
                },
            )
            for (type in ReadingType.entries) {
                val checked = !all && type in types
                DropdownMenuItem(
                    modifier = Modifier.heightIn(min = AppSpacing.touchTarget).semantics { selected = checked },
                    text = { Text(type.label()) },
                    leadingIcon = { Checkbox(checked = checked, onCheckedChange = null) },
                    onClick = {
                        val next = when {
                            all -> setOf(type)
                            checked -> types - type
                            else -> types + type
                        }
                        onChange(next.ifEmpty { ReadingType.entries.toSet() })
                    },
                )
            }
        }
    }
}
