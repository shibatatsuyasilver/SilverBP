package com.silverbp.android.sync.engine

import com.silverbp.android.sync.protocol.ProtocolCodec
import com.silverbp.android.sync.protocol.ProtocolMessage
import com.silverbp.android.sync.transport.CborWriter
import com.silverbp.android.sync.transport.SyncRecordCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrainingSyncTypeTest {
    private val tables = listOf(
        "training_profile", "training_feedback", "training_week",
        "training_task_detail", "training_task_session", "training_checkin",
    )

    @Test fun trainingTagsDoNotReuseExistingWireTypes() {
        assertEquals(SyncEntityType.entries.size, SyncEntityType.entries.distinctBy { it.tag }.size)
        assertEquals(SyncEntityType.MEDICATION_REVISION, SyncEntityType.fromTag(27))
        assertEquals(SyncEntityType.STRENGTH_WORKOUT_TEMPLATE, SyncEntityType.fromTag(28))
        assertEquals(SyncEntityType.STRENGTH_WORKOUT_TEMPLATE_ITEM, SyncEntityType.fromTag(29))
        tables.forEachIndexed { i, table ->
            val type = requireNotNull(SyncEntityType.fromTag(30 + i))
            assertEquals(table, type.tableName)
            val row = SyncRecord(type, "id", Hlc.of(1, i, 1), null, mapOf(1 to SyncValue.Text("owner")))
            val deleted = row.copy(deletedAt = 2, payload = emptyMap())
            for (record in listOf(row, deleted)) {
                assertEquals(record, SyncRecordCodec.decode(SyncRecordCodec.encode(record)))
            }
        }
    }

    @Test fun mixedVersionBatchSkipsUnknownRecordsWithoutLosingNeighbors() {
        val old = SyncRecord(SyncEntityType.COACH_TASK, "task", Hlc.of(1, 0, 1), null, emptyMap())
        val training = old.copy(type = SyncEntityType.TRAINING_TASK_DETAIL)
        val future = CborWriter().apply {
            writeMapHeader(4)
            writeUInt(1); writeUInt(127)
            writeUInt(2); writeText("future")
            writeUInt(3); writeText(old.hlc.packed)
            writeUInt(5); writeMapHeader(0)
        }.toByteArray()
        val unknown = mutableListOf<Int>()
        assertNull(SyncRecordCodec.decodeOrNull(future) { unknown.add(it) })
        assertEquals(listOf(127), unknown)
        val batch = CborWriter().apply {
            writeMapHeader(2)
            writeUInt(1); writeUInt(5)
            writeUInt(2); writeArrayHeader(3)
            writeBytes(SyncRecordCodec.encode(old))
            writeBytes(future)
            writeBytes(SyncRecordCodec.encode(training))
        }.toByteArray()
        assertEquals(ProtocolMessage.Records(listOf(old, training)), ProtocolCodec.decode(batch))
    }
}
