package com.silverbp.android.sync

import com.silverbp.android.backup.BackupCodec
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.core.measurement.BpSessionCalculator
import com.silverbp.android.sync.BpReadingSyncMapperTest.FakeBpDao
import com.silverbp.android.sync.BpReadingSyncMapperTest.FakeSyncDao
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

class BpSessionBackupRoundTripTest {
    private val member = UUID.randomUUID().toString()
    private val sessionId = UUID.randomUUID().toString()
    private val start = Instant.parse("2026-04-10T15:59:00Z")
    private val writer = BpReadingSyncMapper(FakeBpDao(), FakeSyncDao())
    private val destination = FakeBpDao()
    private val reader = BpReadingSyncMapper(destination, FakeSyncDao()) { "local-owner" }
    private val hlc = Hlc.of(start.toEpochMilli(), 0, 123L)

    private fun reading(sequence: Int) = BpReading(
        memberId = member, systolic = if (sequence == 1) 132 else 126, diastolic = 78,
        pulse = if (sequence == 1) 72 else null,
        timestamp = start.plusSeconds((sequence - 1) * 90L),
        createdAt = start, updatedAt = start, hcRecordId = "device-local",
        measurementSessionId = sessionId, measurementSequence = sequence,
        sessionTargetCount = 2, sessionIntervalSeconds = 90, sessionEndedAt = start.plusSeconds(95),
    )

    private suspend fun restore(records: List<SyncRecord>, version: Int = 25) {
        val manifest = BackupCodec.Manifest(
            manifestVersion = 2, sourcePlatform = "android", schemaVersion = version,
            hlcNodeIdHex = "0123456789abcdef", includesChat = false,
        )
        val payload = BackupCodec.decodePayload(BackupCodec.encodePayload(manifest, records))
        assertEquals(records.size, payload.knownRecordCount)
        payload.records.forEach { reader.apply(it) }
    }

    @Test fun completeSessionRestoresInSequenceWithoutAnAverageRowOrDeviceMirrorIds() = runTest {
        val rows = listOf(reading(1), reading(2))
        val records = rows.map { writer.encode(it.toEntity(), hlc) }
        val first = records.first().payload
        assertEquals(SyncValue.Text(sessionId), first[18])
        assertEquals(SyncValue.Int64(1), first[19])
        assertEquals(SyncValue.Int64(2), first[20])
        assertEquals(SyncValue.Int64(90), first[21])
        assertEquals(SyncValue.Int64(start.plusSeconds(95).toEpochMilli()), first[22])

        restore(records.reversed())
        assertEquals(2, destination.count())
        val session = BpSessionCalculator.calculate(destination.observeAll(member).first().map { it.toDomain() })
        assertEquals(rows.map { it.copy(hcRecordId = null) }, session.readings)
        assertTrue(session.isComplete)
        assertEquals(129, session.averageSystolic)
        assertEquals(72, session.averagePulse)
    }

    @Test fun openSessionRemainsOpenWhenMergeRewritesOnlyTheOwnerField() = runTest {
        val row = reading(1).copy(sessionEndedAt = null)
        val record = writer.encode(row.toEntity(), hlc)
        restore(listOf(record.copy(payload = record.payload + (17 to SyncValue.Text("local-owner")))))
        val restored = destination.observeAll("local-owner").first().single().toDomain()
        assertEquals(row.copy(memberId = "local-owner", hcRecordId = null), restored)
        assertFalse(BpSessionCalculator.calculate(listOf(restored)).isEnded)
    }

    @Test fun singleReadingsKeepTheOldWireLayoutAndLegacyBackupsRestoreWithoutSessions() = runTest {
        val row = BpReading(
            systolic = 120, diastolic = 80, timestamp = start, memberId = member,
            createdAt = start, updatedAt = start,
        )
        val record = writer.encode(row.toEntity(), hlc)
        assertEquals((1..17).toSet(), record.payload.keys)
        restore(listOf(record), version = 24)
        assertEquals(row, destination.findById(row.id.toString())?.toDomain())
    }

    @Test fun invalidOrPartialExtensionsKeepTheRawReadingWithoutGrouping() = runTest {
        val record = writer.encode(reading(1).toEntity(), hlc)
        restore(listOf(
            record.copy(payload = record.payload - 17),
            record.copy(pk = UUID.randomUUID().toString(), payload = record.payload - 20),
            record.copy(pk = UUID.randomUUID().toString(), payload = record.payload + (19 to SyncValue.Int64(0x100000001L))),
        ))
        assertEquals(3, destination.count())
        destination.observeAll().first().forEach {
            assertEquals(132, it.systolic)
            assertNull(it.measurementSessionId)
            assertNull(it.measurementSequence)
            assertNull(it.sessionTargetCount)
            assertNull(it.sessionIntervalSeconds)
            assertNull(it.sessionEndedAt)
        }
    }
}
