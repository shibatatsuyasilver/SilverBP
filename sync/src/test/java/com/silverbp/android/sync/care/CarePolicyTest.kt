package com.silverbp.android.sync.care

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class CarePolicyTest {
    private val grant = CareGrant("g", "source", CareRecipientKind.Device, "peer", "peer", "member", "Alice",
        CareDataType.BloodPressure.bit, 100, 200, 10, 300)
    private val row = CareRecord("r", "member", CareDataType.BloodPressure, 100,
        mapOf("systolic" to "120", "note" to "private", "photoFilename" to "secret.jpg", "apiKey" to "secret"))

    @Test fun `oversized clinical fields and control characters are rejected`() {
        for (invalid in listOf(row.copy(values = mapOf("systolic" to "1".repeat(2049))),
            row.copy(id = "bad\n"), row.copy(values = mapOf("name" to "bad\u0000")))) {
            assertThrows(IllegalArgumentException::class.java) { CarePolicy.filter(grant, listOf(invalid), 20) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CarePolicy.filter(grant, List(CarePolicy.MAX_RECORDS + 1) { row }, 20)
        }
    }

    @Test fun `member type and half open dates are all enforced`() {
        val rows = listOf(row, row.copy(memberId = "other"), row.copy(type = CareDataType.Glucose),
            row.copy(timestamp = 99), row.copy(timestamp = 200), row.copy(timestamp = 199))
        val allowed = CarePolicy.filter(grant, rows, 20)
        assertEquals(listOf(100L, 199L), allowed.map { it.timestamp })
        assertTrue(allowed.all { it.values == mapOf("systolic" to "120") })
    }

    @Test fun `blood pressure sessions remain private in care sharing`() {
        val grouped = row.copy(values = row.values + mapOf(
            "measurementSessionId" to "session-1", "measurementSequence" to "1",
            "sessionTargetCount" to "2", "sessionIntervalSeconds" to "60", "sessionEndedAt" to "200",
        ))
        val shared = CarePolicy.filter(grant, listOf(grouped), 20).single()
        assertEquals(mapOf("systolic" to "120"), shared.values)
    }

    @Test fun `exercise sharing grants no training or recovery details`() {
        val exercise = row.copy(type = CareDataType.Exercise, values = mapOf(
            "activityKind" to "strength", "durationMillis" to "600000",
            "sessionRpe" to "8", "fatigueLevel" to "9", "painNotes" to "private",
            "exercisePlanJson" to "private", "discomfortReported" to "true",
            "readinessRaw" to "rest", "analysis" to "private", "taskId" to "private",
        ))
        for (grantMask in listOf(CareDataType.Exercise.bit, CareGrant.ALL_TYPES)) {
            val scope = grant.copy(dataTypes = grantMask)
            val shared = CarePolicy.filter(scope, listOf(exercise), 20).single()
            assertEquals(mapOf("activityKind" to "strength", "durationMillis" to "600000"), shared.values)
        }
    }

    @Test fun `consented prescription summaries exclude reasons and older peers receive the original projection`() {
        val medication = grant.copy(dataTypes = CareDataType.Medication.bit)
        val dose = row.copy(type = CareDataType.Medication,
            values = mapOf("name" to "Example", "snapshot" to "0", "taken" to "1"))
        val revision = dose.copy(id = "revision", values = mapOf(
            "name" to "Example", "changeType" to "PAUSE", "reason" to "private", "schedulesJson" to "private",
        ))
        val rows = listOf(dose, revision, revision.copy(memberId = "other"), revision.copy(timestamp = 200))
        assertTrue(CarePolicy.filter(grant, rows, 20).isEmpty())
        val shared = CarePolicy.filter(medication, rows, 20)
        assertEquals(2, shared.size)
        assertEquals(dose, shared.first())
        assertEquals(setOf("name", "changeType"), shared.last().values.keys)
        val legacy = CarePolicy.filter(medication, rows, 20, supportsPrescriptionHistory = false)
        assertEquals(dose.copy(values = dose.values - "snapshot"), legacy.single())
    }

    @Test fun `expiry and revocation stop both historical and new data`() {
        for (scope in listOf(grant.copy(revokedAt = 20, revision = 2), grant.copy(expiresAt = 20), grant.copy(createdAt = 21))) {
            assertTrue(CarePolicy.filter(scope, listOf(row), 20).isEmpty())
        }
        assertEquals(1, CarePolicy.filter(grant, listOf(row), 10).size)
        assertEquals(1, CarePolicy.filter(grant, listOf(row), 299).size)
        assertTrue(CarePolicy.filter(grant, listOf(row), 300).isEmpty())
    }

    @Test fun `malformed and unknown scope fail closed`() {
        for (scope in listOf(grant.copy(memberId = ""), grant.copy(from = 200), grant.copy(dataTypes = 0),
            grant.copy(dataTypes = 128), grant.copy(peerDeviceId = "someone-else"), grant.copy(revision = 0))) {
            assertThrows(IllegalArgumentException::class.java) { CarePolicy.filter(scope, listOf(row), 20) }
        }
    }

    @Test fun `every supported type has a strict export allowlist`() {
        val scope = grant.copy(dataTypes = CareGrant.ALL_TYPES)
        val rows = CareDataType.entries.map { type -> row.copy(type = type, values =
            CarePolicy.fields.getValue(type).associateWith { "1" } + mapOf("chat" to "private", "GPS" to "private")) }
        val encoded = Json.encodeToString(CarePolicy.filter(scope, rows, 20))
        assertEquals(CareDataType.entries.size, CarePolicy.filter(scope, rows, 20).size)
        assertFalse(encoded.contains("private"))
        assertFalse(encoded.contains("GPS"))
        assertEquals(scope, Json.decodeFromString<CareGrant>(Json.encodeToString(scope)))
    }
}
