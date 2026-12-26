package com.silverbp.android.ui.care

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.care.CARE_STALE_DAYS
import com.silverbp.android.care.CareDashboardMember
import com.silverbp.android.care.CareDashboardState
import com.silverbp.android.care.CareFreshness
import com.silverbp.android.care.CareRecordPage
import com.silverbp.android.care.CareSnapshotSummary
import com.silverbp.android.care.CareValidity
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressiveSecondaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.components.categoryLabel
import com.silverbp.android.ui.components.measureContextLabel
import com.silverbp.android.ui.components.statusFor
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.PillShape
import kotlinx.coroutines.launch

@Composable
internal fun CareDashboardScreen(onClose: () -> Unit, grantId: String? = null) {
    val vm = viewModel { CareDashboardViewModel(grantId) }
    // Keep observing revocations while this composition is retained in the background.
    // Dropping the composition also drops the ViewModel's replay and decoded snapshots.
    val state = vm.state.collectAsState().value
    val selected = (state as? CareDashboardState.Ready)?.selected
    val back: () -> Unit = { if (selected == null) onClose() else vm.selectMember(null) }
    BackHandler(enabled = selected != null, onBack = back)
    Scaffold(topBar = {
        AppTopBar(
            title = selected?.displayName() ?: stringResource(R.string.care_dashboard_title),
            navigationIcon = {
                IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                }
            },
        )
    }) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (state) {
            CareDashboardState.Loading -> Box(modifier, contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            CareDashboardState.Error -> Box(modifier.padding(AppSpacing.screenH)) {
                StandardCard {
                    Text(stringResource(R.string.error_load_failed), color = MaterialTheme.colorScheme.error)
                    ExpressiveSecondaryButton(stringResource(R.string.retry), onClick = vm::retry)
                }
            }
            is CareDashboardState.Ready -> if (selected == null) {
                Overview(state, vm, modifier)
            } else key(selected.grant.id) {
                MemberDetail(selected, requireNotNull(state.page), state.selection.type, vm, modifier)
            }
        }
    }
}

private val dashboardPadding = PaddingValues(horizontal = AppSpacing.screenH, vertical = AppSpacing.screenV)

@Composable
private fun Overview(state: CareDashboardState.Ready, vm: CareDashboardViewModel, modifier: Modifier) {
    val filtered = state.selection.attentionOnly
    LazyColumn(
        modifier = modifier,
        contentPadding = dashboardPadding,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        if (state.selection.accessLost) item {
            ReadingStatusLabel(
                stringResource(R.string.care_dashboard_access_lost), ReadingStatus.High, icon = Icons.Filled.SyncProblem,
            )
        }
        item {
            ChoiceRow {
                ExpressiveFilterChip(
                    label = stringResource(R.string.care_dashboard_all, state.members.size),
                    selected = !filtered, onClick = { vm.showAttentionOnly(false) },
                )
                ExpressiveFilterChip(
                    label = stringResource(R.string.care_dashboard_attention, state.attentionCount),
                    selected = filtered, onClick = { vm.showAttentionOnly(true) },
                )
            }
        }
        if (state.visibleMembers.isEmpty()) item {
            StandardCard {
                Text(stringResource(if (state.members.isEmpty()) R.string.care_dashboard_empty
                    else R.string.care_dashboard_no_attention), style = MaterialTheme.typography.bodyLarge)
            }
        }
        items(state.visibleMembers, key = { it.grant.id }) { member ->
            MemberCard(member, open = { vm.selectMember(member.grant.id) })
        }
    }
}

@Composable
private fun CareDashboardMember.displayName(): String =
    grant.memberName.ifBlank { stringResource(R.string.care_member) }

@Composable
private fun MemberCard(member: CareDashboardMember, open: (() -> Unit)? = null) {
    val grant = member.grant
    val summary = member.summary
    StandardCard(
        title = member.displayName(),
        accent = if (member.needsAttention) LocalSilverBpColors.current.caution else MaterialTheme.colorScheme.primary,
    ) {
        SecondaryText(stringResource(R.string.care_received_from, member.deviceName.ifBlank { grant.sourceDeviceId }))
        ChoiceRow {
            when (member.freshness) {
                CareFreshness.Fresh -> ReadingStatusLabel(
                    stringResource(R.string.care_dashboard_fresh), ReadingStatus.Normal, pill = true,
                )
                CareFreshness.Stale -> ReadingStatusLabel(
                    stringResource(R.string.care_dashboard_stale, CARE_STALE_DAYS), ReadingStatus.Caution,
                    icon = Icons.Filled.Schedule, pill = true,
                )
                CareFreshness.NotSynced -> ReadingStatusLabel(
                    stringResource(R.string.care_dashboard_not_synced), ReadingStatus.Caution,
                    icon = Icons.Filled.SyncProblem, pill = true,
                )
                CareFreshness.NoMeasurements -> ReadingStatusLabel(
                    stringResource(R.string.care_dashboard_no_measurements), ReadingStatus.Caution,
                    icon = Icons.Filled.Schedule, pill = true,
                )
            }
            if (member.validity.expiringSoon) ReadingStatusLabel(
                stringResource(R.string.care_dashboard_expiring), ReadingStatus.Caution,
                icon = Icons.Filled.Schedule, pill = true,
            )
        }
        summary.latestAt?.let {
            Text(stringResource(R.string.care_dashboard_latest, dateTime(it)), style = MaterialTheme.typography.titleSmall)
        }
        if (summary.count > 0) {
            SecondaryText(member.lastSyncAt?.let { stringResource(R.string.care_dashboard_sync, dateTime(it)) }
                ?: stringResource(R.string.care_dashboard_sync_unknown))
        }
        HorizontalDivider()
        ChoiceRow {
            summary.countsByType.forEach { (type, count) ->
                Text(
                    stringResource(R.string.care_dashboard_type_count, stringResource(typeLabel(type)), count),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.background(MaterialTheme.colorScheme.primaryContainer, PillShape)
                        .padding(horizontal = AppSpacing.itemGap, vertical = AppSpacing.tight),
                )
            }
        }
        SecondaryText(stringResource(R.string.care_period, date(grant.from), date(grant.until - 1)))
        Text(remaining(member.validity), style = MaterialTheme.typography.titleSmall)
        if (open == null) {
            SecondaryText(stringResource(R.string.care_expires, dateTime(grant.expiresAt)))
        } else {
            if (summary.count > 0) {
                HorizontalDivider()
                Readings(summary, compact = true)
            }
            ExpressiveSecondaryButton(
                stringResource(R.string.care_dashboard_records, summary.count), onClick = open, fillWidth = true,
            )
        }
    }
}

@Composable
private fun remaining(validity: CareValidity): String = when {
    validity.days > 0 -> pluralStringResource(R.plurals.care_dashboard_days, validity.days.toInt(), validity.days)
    validity.hours > 0 -> pluralStringResource(R.plurals.care_dashboard_hours, validity.hours.toInt(), validity.hours)
    else -> stringResource(R.string.care_dashboard_under_hour)
}

@Composable
private fun Readings(summary: CareSnapshotSummary, compact: Boolean) {
    summary.bloodPressure?.let { bp ->
        ChoiceRow {
            Text(stringResource(R.string.care_dashboard_bp, bp.systolic, bp.diastolic),
                style = MaterialTheme.typography.titleMedium)
            ReadingStatusLabel(categoryLabel(bp.category), statusFor(bp.category), pill = true)
        }
        ChoiceRow {
            SecondaryText(dateTime(bp.latestAt))
            bp.pulse?.let { SecondaryText(stringResource(R.string.bp_session_pulse, it)) }
        }
        if (!compact) {
            Text(stringResource(R.string.care_dashboard_bp_average, bp.count, bp.averageSystolic, bp.averageDiastolic))
            SecondaryText(stringResource(R.string.care_dashboard_bp_range, bp.outOfRangeCount,
                stringResource(R.string.guideline_taiwan2022)))
        }
    }
    summary.glucose?.let { glucose ->
        if (!compact && summary.bloodPressure != null) HorizontalDivider()
        Text(stringResource(R.string.care_dashboard_glucose, glucose.valueMgdl),
            style = MaterialTheme.typography.titleMedium)
        ChoiceRow {
            SecondaryText(dateTime(glucose.latestAt))
            glucose.context?.let { SecondaryText(measureContextLabel(it)) }
        }
        if (!compact) {
            Text(stringResource(R.string.care_dashboard_glucose_average, glucose.count, glucose.averageMgdl))
        }
    }
    summary.weight?.let { weight ->
        if (!compact && (summary.bloodPressure != null || summary.glucose != null)) HorizontalDivider()
        Text(stringResource(R.string.care_dashboard_weight, weight.valueKg), style = MaterialTheme.typography.titleMedium)
        SecondaryText(stringResource(R.string.care_dashboard_count_latest, weight.count, dateTime(weight.latestAt)))
        if (!compact) {
            weight.deltaKg?.let { Text(stringResource(R.string.care_dashboard_weight_delta, it)) }
        }
    }
    summary.other.forEach { (type, value) ->
        Text(stringResource(R.string.care_dashboard_other, stringResource(typeLabel(type)), value.count,
            dateTime(value.latestAt)), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MemberDetail(
    member: CareDashboardMember,
    page: CareRecordPage,
    filter: CareDataType?,
    vm: CareDashboardViewModel,
    modifier: Modifier,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val changePage: (Int) -> Unit = {
        vm.selectPage(it)
        // The grant and summary each occupy one item above the record controls.
        scope.launch { list.scrollToItem(2) }
    }
    LazyColumn(
        modifier = modifier,
        state = list,
        contentPadding = dashboardPadding,
        verticalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
    ) {
        item { MemberCard(member) }
        item {
            StandardCard(title = stringResource(R.string.care_dashboard_summary)) {
                val summary = member.summary
                Readings(summary, compact = false)
                if (summary.count == 0) SecondaryText(stringResource(R.string.care_no_records))
                else if (summary.latestAt == null && summary.other.isEmpty()) {
                    SecondaryText(stringResource(R.string.care_dashboard_no_measurements))
                }
            }
        }
        item {
            StandardCard(title = stringResource(R.string.care_read_only)) {
                ChoiceRow {
                    ExpressiveFilterChip(stringResource(R.string.history_search_all_types),
                        selected = filter == null, onClick = { vm.selectType(null) })
                    member.summary.countsByType.keys.forEach { type ->
                        ExpressiveFilterChip(stringResource(typeLabel(type)),
                            selected = filter == type, onClick = { vm.selectType(type) })
                    }
                }
                if (page.totalCount == 0) SecondaryText(stringResource(R.string.care_no_records))
                else PageControls(page, changePage)
            }
        }
        items(page.records) { record -> ReceivedRecord(record) }
        if (page.pageCount > 1) item { PageControls(page, changePage) }
    }
}

@Composable
private fun PageControls(page: CareRecordPage, changePage: (Int) -> Unit) {
    Text(stringResource(R.string.care_dashboard_page, page.pageIndex + 1, page.pageCount, page.totalCount),
        style = MaterialTheme.typography.titleSmall)
    if (page.pageCount > 1) Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        ExpressiveSecondaryButton(
            stringResource(R.string.care_dashboard_previous), onClick = { changePage(page.pageIndex - 1) },
            enabled = page.pageIndex > 0, modifier = Modifier.weight(1f),
        )
        ExpressiveSecondaryButton(
            stringResource(R.string.care_dashboard_next), onClick = { changePage(page.pageIndex + 1) },
            enabled = page.pageIndex + 1 < page.pageCount, modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun SecondaryText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
