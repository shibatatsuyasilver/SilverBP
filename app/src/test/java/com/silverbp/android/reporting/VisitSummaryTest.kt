package com.silverbp.android.reporting

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class VisitSummaryTest {
    private val from = Instant.parse("2026-10-01T00:00:00Z")
    private val until = Instant.parse("2026-10-31T00:00:00Z")
    private fun reading(time: Instant, sys: Int = 120, member: String = "a") =
        BpReading(systolic = sys, diastolic = 75, timestamp = time, memberId = member)
    private fun medication(id: String, member: String = "a") = MedicationEntity(id, "Medicine $id", "1 tablet", memberId = member)
    private fun dose(medicationId: String, day: Instant, taken: Boolean = true) = MedicationDoseEntity(
        id = "$medicationId-$day", dayStart = day.toEpochMilli(), medicationId = medicationId,
        scheduledHour = 8, taken = taken, updatedAt = day.toEpochMilli(),
    )
    private fun summary(
        readings: List<BpReading> = emptyList(),
        medications: List<MedicationEntity> = emptyList(),
        doses: List<MedicationDoseEntity> = emptyList(),
        guideline: HypertensionGuideline = HypertensionGuideline.Taiwan2022,
    ) = VisitSummary.build("a", "Alice", from, until, guideline, readings, medications, doses)

    @Test
    fun `member and half open period apply to readings and dose ownership`() {
        val report = summary(
            listOf(reading(from.minusSeconds(1)), reading(from), reading(until), reading(from, member = "b")),
            listOf(medication("1"), medication("2", "b")),
            listOf(dose("1", from), dose("1", until), dose("1", from.minusSeconds(1)), dose("2", from), dose("deleted", from)),
        )
        assertEquals(1, report.readings.size)
        assertEquals(listOf("1"), report.medications.map { it.id })
        assertEquals(listOf("1"), report.doses.map { it.medicationId })
        val text = report.text(true, ZoneOffset.UTC)
        assertTrue(text.contains("Alice"))
        assertTrue(text.contains("2026-10-01 ~ 2026-10-30"))
        assertTrue(text.contains("taken 1/1 logged"))
        assertFalse(text.contains("Medicine 2"))
    }

    @Test
    fun `removed items show only the selected members logs within the requested period`() {
        val removed = medication("past").copy(discontinuedAt = until.toEpochMilli(), dose = "last dose")
        val logs = listOf(dose("past", from), dose("past", from.plusSeconds(86_400), taken = false))
        val report = summary(
            medications = listOf(
                removed, medication("today"), removed.copy(id = "empty", name = "Outside"),
                removed.copy(id = "other", name = "Other", memberId = "b"),
            ),
            doses = logs + listOf(dose("empty", until), dose("other", from)),
        )
        assertEquals(listOf("today", "past"), report.medications.map { it.id })
        assertEquals(logs, report.doses)
        val english = report.text(true, ZoneOffset.UTC)
        assertTrue(english.contains("Medicine past (removed) · taken 1/2 logged"))
        assertFalse(english.contains("last dose"))
        assertTrue(report.text(false, ZoneOffset.UTC).contains("（已移除） · 已服 1/2 筆紀錄"))
    }

    @Test
    fun `trend uses time halves and actual mean rather than sample count halves`() {
        val report = summary(listOf(reading(from, 110), reading(from.plusSeconds(60), 120), reading(from.plusSeconds(120), 130), reading(until.minusSeconds(60), 140)))
        assertEquals(3, report.earlier.size)
        assertEquals(1, report.later.size)
        assertTrue(report.text(false, ZoneOffset.UTC).contains("120/75 → 140/75"))
        assertTrue(report.text(true, ZoneOffset.UTC).contains("mean: 125/75"))
    }

    @Test
    fun `abnormal events use member guideline plus irregular heartbeat flag`() {
        val readings = listOf(reading(from, 135), reading(from, 125).copy(irregularHeartbeat = true))
        assertEquals(2, summary(readings).events.size)
        assertEquals(1, summary(readings, guideline = HypertensionGuideline.Esh2023).events.size)
    }

    @Test
    fun `empty and single point summaries do not invent a trend or adherence`() {
        val empty = summary().text(true, ZoneOffset.UTC)
        assertTrue(empty.contains("Readings: 0"))
        assertTrue(empty.contains("— → —"))
        assertFalse(empty.contains("NaN"))
        val single = summary(listOf(reading(from)), listOf(medication("1"))).text(false, ZoneOffset.UTC)
        assertTrue(single.contains("120/75 → —"))
        assertTrue(single.contains("已服 0/0 筆紀錄"))
        assertFalse(single.contains("100%"))
    }

    @Test
    fun `one page text limits detail and discloses omitted rows`() {
        val report = summary(
            (0..9).map { reading(from.plusSeconds(it.toLong()), 150) },
            (0..9).map { medication(it.toString()).copy(name = "long\n".repeat(100)) },
        )
        val text = report.text(false, ZoneOffset.UTC)
        assertTrue(text.contains("另有 4 項用藥"))
        assertTrue(text.contains("另有 7 筆異常讀數"))
        assertTrue(text.lines().size <= 30)
        assertTrue(text.length < 1600)
    }

    @Test fun `invalid intervals are rejected and midpoint belongs to later period`() {
        assertThrows(IllegalArgumentException::class.java) {
            VisitSummary.build("a", "Alice", until, from, HypertensionGuideline.Taiwan2022, emptyList(), emptyList(), emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            VisitSummary.build("", "Alice", from, until, HypertensionGuideline.Taiwan2022, emptyList(), emptyList(), emptyList())
        }
        val midpoint = from.plusSeconds((until.epochSecond - from.epochSecond) / 2)
        val report = summary(listOf(reading(midpoint)))
        assertTrue(report.earlier.isEmpty())
        assertEquals(1, report.later.size)
    }

    @Test fun `localized long medication names remain bounded and no log implies missed dose`() {
        val report = summary(medications = (1..20).map { medication(it.toString()).copy(name = "藥品😀\n".repeat(100), dose = "tablet\t".repeat(100)) })
        for (english in listOf(true, false)) {
            val text = report.text(english, java.time.ZoneId.of("Asia/Taipei"))
            assertTrue(text.length < 1800)
            assertFalse(text.contains("100%"))
            assertFalse(text.contains("NaN"))
            assertTrue(text.codePoints().noneMatch { it in 0xD800..0xDFFF })
        }
    }
}
