package com.silverbp.android.ui.calendar

import com.silverbp.android.analytics.CoverageSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverageRuleSheetTest {
    private val morning = CoverageSlot(6 * 60, 9 * 60)

    @Test fun midnightAsEndMeansTheEndOfTheSelectedDate() {
        assertEquals(CoverageSlot(23 * 60, 1440, 2), customBpSlot(23 * 60, 0, "2", listOf(morning)))
        assertEquals(CoverageSlot(), customBpSlot(0, 0, "1", emptyList()))
    }

    @Test fun adjacentTimeSlotsAreValidButOverlapsAreRejected() {
        val others = listOf(morning)
        assertEquals(CoverageSlot(0, 360), customBpSlot(0, 360, "1", others))
        assertEquals(CoverageSlot(540, 600), customBpSlot(540, 600, "1", others))
        assertNull(customBpSlot(0, 361, "1", others))
        assertNull(customBpSlot(539, 600, "1", others))
        assertNull(customBpSlot(0, 0, "1", others))
    }

    @Test fun invalidEditsDoNotConstructACoverageSlot() {
        assertNull(customBpSlot(600, 600, "1", emptyList()))
        assertNull(customBpSlot(23 * 60, 60, "1", emptyList()))
        for (count in listOf("", "0", "-1", "1.5", "2147483648")) {
            assertNull(customBpSlot(360, 540, count, emptyList()))
        }
    }
}
