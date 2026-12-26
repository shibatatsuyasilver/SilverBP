package com.silverbp.android.ui.exchange

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.core.Member
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.exchange.CsvType
import com.silverbp.android.ui.member.displayNameOrFallback
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Resolve a local default without creating an owner or changing the app-wide selection. */
internal fun csvMembers(): Flow<Pair<List<Member>, String>> = combine(
    ServiceLocator.memberRepository.observeActive(),
    ServiceLocator.currentMemberStore.storedId,
) { active, id ->
    val initial = active.find { it.id.toString() == id } ?: active.find { it.isOwner }
    active to initial?.id?.toString().orEmpty()
}

@Composable
internal fun CsvType.label(): String = stringResource(
    when (this) {
        CsvType.Bp -> R.string.measure_bp
        CsvType.Glucose -> R.string.measure_glucose
        CsvType.Weight -> R.string.measure_weight
    },
)

@Composable
internal fun CsvMemberPicker(
    members: List<Member>,
    memberId: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    CsvChoice(
        label = stringResource(R.string.csv_member),
        options = members.map { displayNameOrFallback(it) },
        selected = members.indexOfFirst { it.id.toString() == memberId },
        enabled = enabled && members.isNotEmpty(),
        onSelect = { onSelect(members[it].id.toString()) },
    )
}

/** The index disambiguates columns with identical or empty headers. */
@Composable
internal fun CsvChoice(
    label: String,
    options: List<String>,
    selected: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget),
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                options.getOrNull(selected) ?: stringResource(R.string.csv_choose_member),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
    }
    if (open && enabled) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = {
                LazyColumn(
                    state = rememberLazyListState(initialFirstVisibleItemIndex = selected.coerceAtLeast(0)),
                    modifier = Modifier.heightIn(max = 420.dp).selectableGroup(),
                ) {
                    items(options.size) { index ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
                                .selectable(selected == index, role = Role.RadioButton) {
                                    open = false
                                    onSelect(index)
                                }.padding(vertical = AppSpacing.tight),
                            horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected == index, onClick = null)
                            Text(options[index], style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}
