package com.silverbp.android.ui.confirm

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Event
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.core.Member
import com.silverbp.android.ui.components.CalendarDatePicker
import com.silverbp.android.ui.components.SegmentedControl
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.member.MemberPalette
import com.silverbp.android.ui.member.displayNameOrFallback
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TimestampRow(
    saveLabel: String,
    timestamp: Instant,
    onSetTimestamp: (Instant) -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    val fmt = remember {
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.TAIWAN).withZone(zone)
    }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }
    var pendingDate by remember { mutableStateOf<LocalDate?>(null) }

    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.tight),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.confirm_reading_timestamp_label),
            modifier = Modifier.padding(end = AppSpacing.itemGap),
            style = MaterialTheme.typography.bodyLarge,
        )
        OutlinedButton(
            onClick = { showDate = true },
            modifier = Modifier.heightIn(min = AppSpacing.touchTarget),
        ) {
            Icon(Icons.Filled.Event, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(AppSpacing.tight))
            Text(fmt.format(timestamp))
        }
    }

    if (showDate) {
        CalendarDatePicker(timestamp.atZone(zone).toLocalDate(), onDismiss = { showDate = false }) {
            pendingDate = it
            showDate = false
            showTime = true
        }
    }

    if (showTime) {
        val current = remember { timestamp.atZone(zone).toLocalTime() }
        val state = rememberTimePickerState(
            initialHour = current.hour,
            initialMinute = current.minute,
            is24Hour = true,
        )
        androidx.compose.ui.window.Dialog(onDismissRequest = { showTime = false }) {
            StandardCard(contentPadding = AppSpacing.itemGap) {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TimePicker(state = state)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = { showTime = false }) {
                            Text(stringResource(R.string.cancel))
                        }
                        TextButton(onClick = {
                            val date = pendingDate ?: timestamp.atZone(zone).toLocalDate()
                            val newTs = LocalDateTime.of(date, LocalTime.of(state.hour, state.minute))
                                .atZone(zone)
                                .toInstant()
                            onSetTimestamp(newTs)
                            showTime = false
                            pendingDate = null
                        }) { Text(saveLabel) }
                    }
                }
            }
        }
    }
}

/** An empty member id has the same owner fallback as the save flow. */
internal fun List<Member>.readingOwner(id: String): Member? =
    firstOrNull { if (id.isBlank()) it.isOwner else it.id.toString() == id }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemberAttributionRow(
    members: List<Member>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val owner = members.readingOwner(selectedId)
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        members.forEach { member ->
            val selected = member == owner
            val name = displayNameOrFallback(member)
            Row(
                modifier = Modifier.clip(PillShape)
                    .background(if (selected) colors.primaryContainer else colors.surface)
                    .border(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outline, PillShape)
                    .selectable(selected, role = Role.RadioButton, onClick = { onSelect(member.id.toString()) })
                    .heightIn(min = AppSpacing.touchTarget)
                    .padding(start = 8.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(30.dp).background(MemberPalette.colorFor(member.colorIndex), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(Icons.Filled.Check, contentDescription = null, tint = MemberPalette.onColor)
                    } else {
                        Text(name.take(1).uppercase(), color = MemberPalette.onColor, style = MaterialTheme.typography.labelMedium)
                    }
                }
                Text(
                    name,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                )
            }
        }
    }
}

/** Keep both units together and let the pair wrap below its label at larger sizes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> UnitToggleRow(
    label: String,
    options: List<Pair<T, String>>,
    unit: T,
    onSelect: (T) -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.tight),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.padding(end = AppSpacing.itemGap), style = MaterialTheme.typography.bodyLarge)
        SegmentedControl(
            options = options.map { it.second },
            selectedIndex = options.indexOfFirst { it.first == unit }.coerceAtLeast(0),
            onSelect = { idx -> onSelect(options[idx].first) },
            modifier = Modifier.width(216.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
        )
    }
}
