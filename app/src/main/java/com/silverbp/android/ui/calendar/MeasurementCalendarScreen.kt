package com.silverbp.android.ui.calendar

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.silverbp.android.R
import com.silverbp.android.analytics.CoverageSlot
import com.silverbp.android.analytics.CoverageStatus
import com.silverbp.android.analytics.CoverageSummary
import com.silverbp.android.analytics.MeasurementCoverageRule
import com.silverbp.android.analytics.MeasurementDayCoverage
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.ui.components.AppTopBar
import com.silverbp.android.ui.components.ExpressiveFilterChip
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.ReadingStatus
import com.silverbp.android.ui.components.ReadingStatusLabel
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.history.CustomDateRangeDialog
import com.silverbp.android.ui.history.label
import com.silverbp.android.ui.member.MemberSwitcherChip
import com.silverbp.android.ui.member.displayNameOrFallback
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.LocalSilverBpColors
import com.silverbp.android.ui.theme.PillShape
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

@Composable
internal fun MeasurementCalendarScreen(
    initialType: ReadingType,
    initialDate: LocalDate?,
    thisWeek: Boolean,
    onBack: () -> Unit,
    onManageMembers: () -> Unit,
    onAdd: (ReadingType, LocalDate, String) -> Unit,
    onEdit: (ReadingType, String) -> Unit,
) {
    val vm = viewModel { MeasurementCalendarViewModel(initialDate, initialType, thisWeek) }
    val state by vm.state.collectAsStateWithLifecycle()
    val memberId by ServiceLocator.currentMemberStore.flow.collectAsStateWithLifecycle(initialValue = "")
    val members by remember { ServiceLocator.memberRepository.observeActive() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val member = members.firstOrNull { it.id.toString() == memberId }
    val settings by ServiceLocator.userSettings.flow.collectAsStateWithLifecycle(initialValue = null)
    // Keep the open day and list position across edit/backfill destinations, including Room reloads.
    var selectedDay by rememberSaveable { mutableStateOf(initialDate) }
    var showGaps by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.calendar_title),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.a11y_back))
                    }
                },
                actions = { MemberSwitcherChip(currentId = memberId, onManageMembers = onManageMembers) },
            )
        },
    ) { padding ->
        val result = state as? CalendarState.Ready
        if (result == null || member == null || result.rule.memberId != memberId || settings == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                if (state == CalendarState.Error) Text(stringResource(R.string.error_load_failed))
                else CircularProgressIndicator()
            }
            return@Scaffold
        }
        val rule = result.rule
        val type = rule.measurementType
        val plan = rule.plan
        val name = displayNameOrFallback(member)
        var showRules by rememberSaveable(memberId, type) { mutableStateOf(false) }
        var showCustom by rememberSaveable { mutableStateOf(false) }
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(vertical = AppSpacing.itemGap),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        ) {
            CalendarControls(type, vm::selectType) { showRules = true }
            // Keep seven 48dp columns visible at 360dp before resorting to horizontal scrolling.
            StandardCard(modifier = Modifier.padding(horizontal = AppSpacing.itemGap), contentPadding = 4.dp) {
                MonthHeader(result.month, vm::showMonth)
                MonthGrid(result.monthDays, result.today) { selectedDay = it }
                StatusLegend()
            }
            StandardCard(
                modifier = Modifier.padding(horizontal = AppSpacing.screenH),
                title = stringResource(R.string.calendar_summary, type.label()),
            ) {
                PeriodSelector(result.period) {
                    if (it == CalendarPeriod.Custom) showCustom = true else vm.selectPeriod(it)
                }
                Text(rule.range.label(), style = MaterialTheme.typography.titleMedium)
                Text(
                    rule.description(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CoverageTotals(result.coverage.summary) { showGaps = true }
            }
            Text(
                stringResource(R.string.calendar_explanation),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = AppSpacing.screenH, vertical = AppSpacing.itemGap),
            )
        }

        val day = selectedDay?.let(result::day)
        when {
            day != null -> MeasurementDaySheet(
                day = day,
                memberName = name,
                type = type,
                today = result.today,
                guideline = member.guideline,
                glucoseUnit = GlucoseUnit.fromRaw(settings?.glucoseUnit.orEmpty()),
                onAdd = { onAdd(type, day.date, rule.memberId) },
                onEdit = onEdit,
                onDismiss = { selectedDay = null },
            )
            showGaps -> MissingSlotsSheet(
                name, type, result.coverage.days,
                onSelect = { selectedDay = it },
                onDismiss = { showGaps = false },
            )
            showRules -> CoverageRuleSheet(
                type, plan, result.today,
                onApply = {
                    vm.setPlan(rule.memberId, type, it)
                    showRules = false
                },
                onDismiss = { showRules = false },
            )
            showCustom -> CustomDateRangeDialog(
                current = rule.range,
                onDismiss = { showCustom = false },
                onApply = {
                    vm.selectPeriod(CalendarPeriod.Custom, it)
                    showCustom = false
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalendarControls(type: ReadingType, onType: (ReadingType) -> Unit, onRules: () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpacing.screenH),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        ReadingType.entries.forEach {
            ExpressiveFilterChip(it.label(), type == it, onClick = { onType(it) })
        }
        TextButton(modifier = Modifier.heightIn(min = AppSpacing.touchTarget), onClick = onRules) {
            Icon(Icons.Filled.Tune, contentDescription = null)
            Text(stringResource(R.string.calendar_rules), modifier = Modifier.padding(start = AppSpacing.tight))
        }
    }
}

@Composable
private fun MonthHeader(month: YearMonth, onMonth: (YearMonth) -> Unit) {
    val format = DateTimeFormatter.ofPattern(
        stringResource(R.string.calendar_month_format), LocalConfiguration.current.locales[0],
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpacing.itemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { onMonth(month.minusMonths(1)) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.calendar_previous))
        }
        Text(
            month.format(format),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { onMonth(month.plusMonths(1)) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.calendar_next))
        }
    }
}

/** Monday first. Keep seven distinct touch targets even in split screen or with large fonts. */
@Composable
internal fun MonthGrid(days: List<MeasurementDayCoverage>, today: LocalDate, onDay: (LocalDate) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val minWidth = maxOf(AppSpacing.touchTarget, 36.dp * fontScale) * 7
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxOf(maxWidth, minWidth)
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(7),
                // The surrounding screen scrolls vertically. Bound this grid to at most seven rows.
                modifier = Modifier.width(width).heightIn(max = 560.dp * fontScale),
                userScrollEnabled = false,
            ) {
                items(DayOfWeek.values().toList()) {
                    Text(
                        it.getDisplayName(TextStyle.NARROW, locale),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                items(days.first().date.dayOfWeek.value - 1) { Box(Modifier) }
                items(days, key = { it.date.toEpochDay() }) { day ->
                    DayCell(day, day.date == today) { onDay(day.date) }
                }
            }
        }
    }
}

@Composable
private fun DayCell(day: MeasurementDayCoverage, today: Boolean, onClick: () -> Unit) {
    val date = dateLabel(day.date)
    val label = stringResource(R.string.calendar_day_status, date, day.status.label())
    val description = if (today) stringResource(R.string.calendar_today, label) else label
    val colors = MaterialTheme.colorScheme
    val palette = LocalSilverBpColors.current
    val tone = day.status.tone
    Surface(
        color = if (today) colors.primaryContainer else colors.surface,
        shape = MaterialTheme.shapes.small,
        border = if (today) BorderStroke(2.dp, colors.primary) else null,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = AppSpacing.touchTarget)
                .clickable(role = Role.Button, onClick = onClick)
                .clearAndSetSemantics { contentDescription = description }
                .padding(vertical = AppSpacing.tight),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                day.date.dayOfMonth.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (today) FontWeight.Bold else FontWeight.Medium,
            )
            Icon(
                day.status.icon,
                contentDescription = null,
                tint = tone?.foreground(palette) ?: colors.onSurfaceVariant,
                modifier = Modifier.background(tone?.container(palette) ?: colors.surfaceVariant, PillShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp).size(18.dp),
            )
        }
    }
}

@Composable
internal fun dateLabel(date: LocalDate): String =
    date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(LocalConfiguration.current.locales[0]))

private val CoverageStatus.tone: ReadingStatus?
    get() = when (this) {
        CoverageStatus.Complete -> ReadingStatus.Normal
        CoverageStatus.Partial -> ReadingStatus.Caution
        CoverageStatus.NoRecord -> ReadingStatus.High
        CoverageStatus.NotDue, CoverageStatus.Excluded -> null
    }

private val CoverageStatus.icon
    get() = when (this) {
        CoverageStatus.Complete -> Icons.Filled.CheckCircle
        CoverageStatus.Partial -> Icons.Filled.Timelapse
        CoverageStatus.NoRecord -> Icons.Filled.ErrorOutline
        CoverageStatus.NotDue -> Icons.Filled.Schedule
        CoverageStatus.Excluded -> Icons.Filled.RemoveCircleOutline
    }

@Composable
internal fun CoverageBadge(status: CoverageStatus, text: String = status.label()) {
    ReadingStatusLabel(text = text, status = status.tone, pill = true, icon = status.icon)
}

@Composable
internal fun CoverageStatus.label(): String = stringResource(
    when (this) {
        CoverageStatus.Complete -> R.string.calendar_complete
        CoverageStatus.Partial -> R.string.calendar_partial
        CoverageStatus.NoRecord -> R.string.calendar_no_record
        CoverageStatus.NotDue -> R.string.calendar_not_due
        CoverageStatus.Excluded -> R.string.calendar_excluded
    },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusLegend() {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = AppSpacing.screenH),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.sectionGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
    ) {
        CoverageStatus.entries.forEach {
            CoverageBadge(it)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeriodSelector(period: CalendarPeriod, onSelect: (CalendarPeriod) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
    ) {
        CalendarPeriod.entries.forEach { option ->
            val text = when (option) {
                CalendarPeriod.Last7 -> stringResource(R.string.calendar_recent, 7)
                CalendarPeriod.Last14 -> stringResource(R.string.calendar_recent, 14)
                CalendarPeriod.Last30 -> stringResource(R.string.calendar_recent, 30)
                CalendarPeriod.ThisWeek -> stringResource(R.string.range_this_week)
                CalendarPeriod.Month -> stringResource(R.string.calendar_visible_month)
                CalendarPeriod.Custom -> stringResource(R.string.range_custom)
            }
            ExpressiveFilterChip(text, period == option, onClick = { onSelect(option) })
        }
    }
}

@Composable
private fun MeasurementCoverageRule.description(): String {
    val (slots, weekdays, excludedDates) = plan
    val locale = LocalConfiguration.current.locales[0]
    val schedule = when {
        weekdays.size < 7 -> weekdays.sorted().joinToString(" · ") { it.getDisplayName(TextStyle.SHORT, locale) }
        slots == listOf(CoverageSlot()) -> stringResource(R.string.coverage_rule_daily)
        else -> slots.map {
            if (it.requiredCount == 1) slotLabel(it)
            else stringResource(R.string.coverage_rule_slot_count, slotLabel(it), it.requiredCount)
        }.joinToString(" · ")
    }
    val excluded = excludedDates.count { it in range.start..range.endInclusive && it.dayOfWeek in weekdays }
    return if (excluded == 0) schedule else stringResource(R.string.calendar_exclusions_summary, schedule, excluded)
}

@Composable
internal fun CoverageTotals(summary: CoverageSummary, onGaps: () -> Unit) {
    val format = NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0])
    val none = stringResource(R.string.calendar_no_data)
    if (summary.checkedDays == 0) {
        Text(none, style = MaterialTheme.typography.bodyLarge)
        return
    }
    Text(
        stringResource(R.string.calendar_complete_days, summary.completeDays, summary.checkedDays),
        style = MaterialTheme.typography.bodyLarge,
    )
    Text(
        stringResource(
            R.string.calendar_recorded_days, summary.recordedDays, summary.checkedDays, format.format(summary.recordRate),
        ),
        style = MaterialTheme.typography.bodyLarge,
    )
    val slotRate = summary.completionRate
    Text(
        if (slotRate == null) stringResource(R.string.calendar_slots_empty, none)
        else stringResource(R.string.calendar_due_slots, summary.completedSlots, summary.dueSlots, format.format(slotRate)),
        style = MaterialTheme.typography.bodyLarge,
    )
    if (slotRate != null) {
        LinearProgressIndicator(
            progress = { slotRate.toFloat() },
            modifier = Modifier.fillMaxWidth().height(8.dp),
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
    ReadingStatusLabel(
        text = stringResource(R.string.calendar_missing_count, summary.missingSlots),
        status = when {
            slotRate == null -> null
            summary.missingSlots > 0 -> ReadingStatus.High
            else -> ReadingStatus.Normal
        },
        pill = true,
    )
    ExpressivePrimaryButton(
        text = stringResource(R.string.calendar_view_gaps),
        onClick = onGaps,
        fillWidth = true,
        enabled = summary.missingSlots > 0,
    )
}
