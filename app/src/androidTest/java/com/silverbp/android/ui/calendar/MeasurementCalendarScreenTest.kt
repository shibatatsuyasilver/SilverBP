package com.silverbp.android.ui.calendar

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.silverbp.android.R
import com.silverbp.android.analytics.CoverageSlot
import com.silverbp.android.analytics.CoverageStatus
import com.silverbp.android.analytics.CoverageSummary
import com.silverbp.android.analytics.MeasurementDayCoverage
import com.silverbp.android.analytics.MeasurementReadings
import com.silverbp.android.analytics.SlotCoverage
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.search.ReadingType
import com.silverbp.android.ui.theme.SilverBpTheme
import com.silverbp.android.ui.today.MeasurementCoverageCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@RunWith(AndroidJUnit4::class)
class MeasurementCalendarScreenTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    @Test
    fun dateButtonsAnnounceStatusesAndOpenAnEmptyDate() {
        val first = LocalDate.of(2026, 6, 1) // Monday
        val today = first.plusDays(4)
        val statuses = listOf(
            CoverageStatus.NoRecord to R.string.calendar_no_record,
            CoverageStatus.Complete to R.string.calendar_complete,
            CoverageStatus.Partial to R.string.calendar_partial,
            CoverageStatus.Excluded to R.string.calendar_excluded,
            CoverageStatus.NotDue to R.string.calendar_not_due,
        )
        val days = List(first.lengthOfMonth()) { index ->
            MeasurementDayCoverage(
                first.plusDays(index.toLong()), MeasurementReadings(), emptyList(),
                statuses.getOrNull(index)?.first ?: CoverageStatus.NotDue,
            )
        }
        var selected: LocalDate? = null
        compose.setContent {
            SilverBpTheme { MonthGrid(days, today) { selected = it } }
        }

        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(context.resources.configuration.locales[0])
        statuses.forEachIndexed { index, (_, label) ->
            val date = days[index].date
            val status = text(R.string.calendar_day_status, date.format(format), text(label))
            val description = if (date == today) text(R.string.calendar_today, status) else status
            val button = compose.onNode(hasContentDescription(description) and hasClickAction())
            button.assertExists()
            if (index == 0) button.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        }
        compose.runOnIdle { assertEquals(first, selected) }
    }

    private fun totals(summary: CoverageSummary, onGaps: () -> Unit = {}) {
        compose.setContent {
            SilverBpTheme {
                Column { CoverageTotals(summary, onGaps) }
            }
        }
    }

    @Test
    fun noApplicableDaysShowNoData() {
        totals(CoverageSummary(0, 0, 0, 0, 0))
        compose.onNodeWithText(text(R.string.calendar_no_data)).assertExists()
        compose.onNodeWithText(text(R.string.calendar_view_gaps)).assertDoesNotExist()
    }

    @Test
    fun dayInProgressWithoutDueSlotsShowsNoSlotRateAndDisablesGaps() {
        totals(CoverageSummary(1, 0, 0, 0, 0))
        compose.onNodeWithText(text(R.string.calendar_slots_empty, text(R.string.calendar_no_data))).assertExists()
        compose.onNodeWithText(text(R.string.calendar_view_gaps)).assertIsNotEnabled()
    }

    @Test
    fun incompletePeriodShowsOnlyMissingSlotsAndOpensGaps() {
        var opened = false
        totals(CoverageSummary(3, 2, 1, 5, 3)) { opened = true }
        compose.onNodeWithText(text(R.string.calendar_missing_count, 2)).assertExists()
        compose.onNodeWithText(text(R.string.calendar_view_gaps)).assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test
    fun weeklyRowsOpenTheMatchingMeasurementType() {
        val opened = mutableListOf<ReadingType>()
        compose.setContent {
            SilverBpTheme {
                MeasurementCoverageCard(
                    week = ReadingType.entries.associateWith { CoverageSummary(4, 2, 2, 3, 1) },
                    onOpenCalendar = { opened.add(it) },
                )
            }
        }
        listOf(R.string.measure_bp, R.string.measure_glucose, R.string.measure_weight).forEach {
            compose.onNodeWithText(text(it)).assertHeightIsAtLeast(48.dp).performClick()
        }
        compose.runOnIdle { assertEquals(ReadingType.entries.toList(), opened) }
    }

    @Test
    fun missingListOffersOnlyDatesWithOverdueSlots() {
        val first = LocalDate.of(2026, 12, 31)
        val gap = MeasurementDayCoverage(
            first, MeasurementReadings(), listOf(SlotCoverage(CoverageSlot(), 0, true)), CoverageStatus.NoRecord,
        )
        val pending = gap.copy(
            date = first.plusDays(1), slots = listOf(SlotCoverage(CoverageSlot(), 0, false)),
            status = CoverageStatus.NotDue,
        )
        var selected: LocalDate? = null
        compose.setContent {
            SilverBpTheme {
                MissingSlotsSheet(
                    "Alex", ReadingType.Bp, listOf(gap, pending),
                    onSelect = { selected = it }, onDismiss = {},
                )
            }
        }
        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(context.resources.configuration.locales[0])
        compose.onNodeWithText(pending.date.format(format)).assertDoesNotExist()
        compose.onNodeWithText(first.format(format)).performClick()
        compose.runOnIdle { assertEquals(first, selected) }
    }

    @Test
    fun emptyDayShowsMemberAndBackfillForSelectedType() {
        val date = LocalDate.of(2026, 12, 31)
        var added = false
        compose.setContent {
            SilverBpTheme {
                MeasurementDaySheet(
                    day = MeasurementDayCoverage(
                        date, MeasurementReadings(), listOf(SlotCoverage(CoverageSlot(), 0, true)),
                        CoverageStatus.NoRecord,
                    ),
                    memberName = "Alex",
                    type = ReadingType.Weight,
                    today = date.plusDays(1),
                    guideline = HypertensionGuideline.Taiwan2022,
                    glucoseUnit = GlucoseUnit.Mgdl,
                    onAdd = { added = true }, onEdit = { _, _ -> }, onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Alex", substring = true).assertExists()
        compose.onNodeWithText(text(R.string.calendar_empty_day)).assertExists()
        compose.onNodeWithText(text(R.string.calendar_add, text(R.string.measure_weight))).performClick()
        compose.runOnIdle { assertTrue(added) }
    }
}
