package com.silverbp.android.care

import com.silverbp.android.core.BpCategory
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareGrant
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.sync.care.CareRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CareSnapshotSummaryTest {
    private val day = 86_400_000L
    private val now = 24 * day
    private val grant = CareGrant(
        id = "grant", sourceDeviceId = "source", recipientKind = CareRecipientKind.Device,
        recipientId = "viewer", peerDeviceId = "viewer", memberId = "member", memberName = "Member",
        dataTypes = CareGrant.ALL_TYPES, from = day, until = 30 * day, createdAt = 10 * day, expiresAt = 40 * day,
    )

    private fun row(type: CareDataType, time: Long, vararg fields: Pair<String, String>) =
        CareRecord("${type.name}-$time", grant.memberId, type, time, mapOf(*fields))

    private fun snapshot(vararg records: CareRecord) =
        requireNotNull(CareSnapshot.create(grant, records.toList(), now))

    @Test
    fun latestBloodPressureUsesTimestampAndCountsAllNonNormalReadings() {
        val summary = snapshot(
            row(CareDataType.BloodPressure, 5 * day, "systolic" to "124", "diastolic" to "75"),
            row(CareDataType.BloodPressure, 7 * day, "systolic" to "140", "diastolic" to "92", "pulse" to "71"),
            row(CareDataType.BloodPressure, 4 * day, "systolic" to "112", "diastolic" to "69"),
            row(CareDataType.BloodPressure, 6 * day, "systolic" to "88", "diastolic" to "58"),
        ).summary
        assertEquals(CareBpSummary(140, 92, 71, BpCategory.Stage2, 7 * day, 116.0, 73.5, 3, 4), summary.bloodPressure)
        assertEquals(7 * day, summary.latestAt)
    }

    @Test
    fun glucosePreservesContextAndWeightUsesOldestToLatestDeltaAcrossTheWholeSnapshot() {
        val summary = snapshot(
            row(CareDataType.Weight, 8 * day, "valueKg" to "72.5"),
            row(CareDataType.Glucose, 11 * day, "valueMgdl" to "110.5", "measureContext" to "after_meal"),
            row(CareDataType.Weight, 5 * day, "valueKg" to "76"),
            row(CareDataType.Glucose, 8 * day, "valueMgdl" to "92", "measureContext" to "fasting"),
            row(CareDataType.Weight, 10 * day, "valueKg" to "73.25"),
        ).summary
        assertEquals(CareGlucoseSummary(110.5, MeasureContext.AfterMeal, 11 * day, 101.25, 2), summary.glucose)
        assertEquals(CareWeightSummary(73.25, 10 * day, -2.75, 3), summary.weight)
        assertEquals(11 * day, summary.latestAt)
        assertEquals(5, summary.count)
    }

    @Test
    fun incompleteAndInvalidReadingsNeverFabricateSummaryValuesOrNewerMeasurementTimes() {
        val summary = snapshot(
            row(CareDataType.BloodPressure, day, "systolic" to "125", "diastolic" to "79"),
            row(CareDataType.BloodPressure, now, "systolic" to "120"),
            row(CareDataType.Glucose, 2 * day, "valueMgdl" to "93"),
            row(CareDataType.Glucose, now, "valueMgdl" to "NaN"),
            row(CareDataType.Weight, 3 * day, "valueKg" to "65"),
            row(CareDataType.Weight, now, "valueKg" to "Infinity"),
        ).summary
        assertEquals(CareBpSummary(125, 79, null, BpCategory.Elevated, day, 125.0, 79.0, 1, 1), summary.bloodPressure)
        assertEquals(CareGlucoseSummary(93.0, null, 2 * day, 93.0, 1), summary.glucose)
        assertEquals(CareWeightSummary(65.0, 3 * day, null, 1), summary.weight)
        assertEquals(3 * day, summary.latestAt)
    }

    @Test
    fun scopeIsReappliedToMemberTypeFieldsAndHalfOpenWindowBeforeSummariesAndPages() {
        val scope = grant.copy(dataTypes = CareDataType.Weight.bit)
        val allowed = row(CareDataType.Weight, grant.from, "valueKg" to "73")
        val records = listOf(
            row(CareDataType.BloodPressure, now, "systolic" to "128", "diastolic" to "87"),
            row(CareDataType.Glucose, now, "valueMgdl" to "142"),
            row(CareDataType.Exercise, now, "stepCount" to "2000"),
            allowed.copy(memberId = "someone-else", timestamp = now),
            allowed.copy(timestamp = grant.from - 1),
            allowed.copy(timestamp = grant.until),
            allowed.copy(values = allowed.values + ("notes" to "discard")),
        )
        val snapshot = requireNotNull(CareSnapshot.create(scope, records, now))
        val summary = snapshot.summary
        assertEquals(1, summary.count)
        assertEquals(mapOf(CareDataType.Weight to 1), summary.countsByType)
        assertEquals(grant.from, summary.latestAt)
        assertNull(summary.bloodPressure)
        assertNull(summary.glucose)
        assertTrue(summary.other.isEmpty())
        assertEquals(listOf(allowed), snapshot.page(null, 0).records)
        assertEquals(CareRecordPage(emptyList(), 0, 0, 0), snapshot.page(CareDataType.Glucose, 2))
        val empty = CareSnapshot.create(scope, records.dropLast(1), now)!!.summary
        assertEquals(CareFreshness.NotSynced, empty.freshness(now))
        assertEquals(mapOf(CareDataType.Weight to 0), empty.countsByType)
    }

    @Test
    fun otherCountsUseAuthorizedRowsAndLegacyDoseNeverReachesPages() {
        val legacy = row(CareDataType.Medication, 4 * day, "name" to "Rx", "taken" to "1", "dose" to "inferred")
        val verified = row(CareDataType.Medication, 5 * day, "taken" to "0", "snapshot" to "1", "dose" to "known")
        val snapshot = snapshot(
            legacy, verified,
            row(CareDataType.Diet, 6 * day, "vegServings" to "2"),
            row(CareDataType.Sleep, 9 * day, "durationMin" to "420"),
            row(CareDataType.Exercise, 12 * day, "stepCount" to "1000"),
        )
        assertEquals(
            mapOf(
                CareDataType.Medication to CareTypeSummary(2, 5 * day),
                CareDataType.Diet to CareTypeSummary(1, 6 * day),
                CareDataType.Sleep to CareTypeSummary(1, 9 * day),
                CareDataType.Exercise to CareTypeSummary(1, 12 * day),
            ),
            snapshot.summary.other,
        )
        assertEquals(12 * day, snapshot.summary.latestAt)
        val medication = snapshot.page(CareDataType.Medication, 0).records
        assertEquals(verified, medication.first())
        assertTrue(medication.last().legacyMedicationDose)
        assertEquals(legacy.values - "dose", medication.last().values)
        assertFalse("dose" in snapshot.page(null, 0).records.last().values)
    }

    @Test
    fun currentPrescriptionExportTimeCannotMaskStalenessOrCountAsAMeasurement() {
        val current = row(CareDataType.Medication, now, "current" to "true", "name" to "Rx")
        val summary = snapshot(current, row(CareDataType.Weight, now - 7 * day, "valueKg" to "69")).summary
        assertEquals(CareFreshness.Fresh, summary.freshness(now))
        assertEquals(CareFreshness.Stale, summary.freshness(now + 1))
        assertEquals(now, summary.other.getValue(CareDataType.Medication).latestAt)
        assertEquals(CareFreshness.NoMeasurements, snapshot(current).summary.freshness(now))
        assertEquals(CareFreshness.NotSynced, snapshot().summary.freshness(now))
    }

    @Test
    fun remainingTimeWarnsAtThreeDaysAndInactiveGrantsExposeNothing() {
        val end = grant.expiresAt
        assertEquals(CareValidity(3, 72, false), grant.validity(end - 3 * day - 1))
        assertEquals(CareValidity(3, 72, true), grant.validity(end - 3 * day))
        assertEquals(CareValidity(0, 23, true), grant.validity(end - day + 1))
        assertEquals(CareValidity(0, 0, true), grant.validity(end - 1))
        assertEquals(CareValidity(0, 0, false), grant.validity(end))
        val records = listOf(row(CareDataType.Weight, 8 * day, "valueKg" to "60"))
        assertNull(CareSnapshot.create(grant, records, end))
        assertNull(CareSnapshot.create(grant, records, grant.createdAt - 1))
        assertNull(CareSnapshot.create(grant.copy(revokedAt = now), records, now))
    }

    @Test
    fun allPagesReachBeyondOldPreviewAndTypeFilteringPrecedesBounds() {
        val records = List(221) { row(CareDataType.Exercise, day + it, "stepCount" to "$it") }
        val weight = row(CareDataType.Weight, now, "valueKg" to "70")
        val snapshot = requireNotNull(CareSnapshot.create(grant, records + weight, now))
        val first = snapshot.page(null, Int.MIN_VALUE)
        assertEquals(0, first.pageIndex)
        assertEquals(12, first.pageCount)
        assertEquals(20, first.records.size)
        assertEquals(222, first.totalCount)
        assertEquals((records + weight).reversed(), (0 until first.pageCount).flatMap { snapshot.page(null, it).records })
        assertEquals(CareRecordPage(listOf(weight), 0, 1, 1), snapshot.page(CareDataType.Weight, 11))
        assertEquals(
            CareRecordPage(listOf(records.first()), 11, 12, 221),
            snapshot.page(CareDataType.Exercise, Int.MAX_VALUE),
        )
    }
}
