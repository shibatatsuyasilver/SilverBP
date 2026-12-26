package com.silverbp.android.backup

import com.silverbp.android.backup.RestoreDecision.*
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncEntityType.*
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreDecisionTest {
    private val versions = RestoreVersions()

    private fun record(
        type: SyncEntityType,
        pk: String,
        time: Long = 100,
        payload: Map<Int, SyncValue> = mapOf(1 to SyncValue.Text("item")),
    ) = SyncRecord(type, pk, Hlc.of(time, 0, 1), null, payload)

    private fun SyncRecord.deleted(time: Long) = copy(
        deletedAt = time, hlc = Hlc.of(time, 0, 1), payload = emptyMap(),
    )

    @Test
    fun version_gates_treat_missing_live_rows_and_tombstones_separately() {
        val row = record(BP_READING, "reading", payload = mapOf(1 to SyncValue.Int64(120), 2 to SyncValue.Int64(80)))
        assertEquals(Insert, versions.decide(row))
        assertTrue(versions.ids(BP_READING).isEmpty())
        assertEquals(RecordTombstone, versions.simulate(row.deleted(110)))
        assertEquals(KeepNewerLocal, versions.simulate(row))
        assertEquals(Duplicate, versions.simulate(row.deleted(110)))
        val newer = row.copy(hlc = Hlc.of(110, 1, 1))
        assertEquals(Insert, versions.simulate(newer))
        assertEquals(Update, versions.simulate(newer.copy(hlc = Hlc.of(110, 1, 2))))
        assertEquals(Delete, versions.simulate(row.deleted(120)))
        assertTrue(versions.ids(BP_READING).isEmpty())
    }

    @Test
    fun unsupported_malformed_and_ignored_inputs_do_not_count_as_writes() {
        val day = record(DAILY_STEP_LOG, "not-a-day")
        assertEquals(SkipInvalid, versions.simulate(day))
        assertEquals(SkipInvalid, versions.simulate(record(MEDICATION_SCHEDULE, "schedule")))
        assertEquals(SkipInvalid, versions.simulate(record(BP_READING, " ")))
        assertEquals(SkipInvalid, versions.simulate(record(BP_READING, "incomplete", payload = mapOf(1 to SyncValue.Int64(120)))))
        assertEquals(SkipInvalid, versions.simulate(record(GLUCOSE_READING, "absent")))
        assertEquals(SkipInvalid, versions.simulate(record(WEIGHT_LOG, "nan", payload = mapOf(1 to SyncValue.Double(Double.NaN)))))
        assertEquals(SkipUnsupported, versions.simulate(record(BLOB_META, "blob")))
        assertEquals(SkipUnsupported, versions.simulate(record(READING_TAG, "tag")))
        assertEquals(SkipUnsupported, versions.simulate(record(SET_LOG, "set").deleted(10)))
        val medal = record(ACHIEVEMENT, "unlocked")
        assertEquals(Insert, versions.simulate(medal))
        assertEquals(Duplicate, versions.simulate(medal.copy(hlc = Hlc.of(200, 0, 1))))
    }

    @Test
    fun discontinuation_preserves_historical_schedules_and_content_keyed_doses() {
        val medication = record(MEDICATION, "med")
        val schedule = record(MEDICATION_SCHEDULE, "slot", payload = mapOf(1 to SyncValue.Text("med")))
        val legacy = record(
            MEDICATION_DOSE, "med-1-slot",
            payload = mapOf(1 to SyncValue.Int64(1), 2 to SyncValue.Text("med"), 3 to SyncValue.Int64(8)),
        )
        assertEquals(Insert, versions.simulate(medication))
        assertEquals(Insert, versions.simulate(schedule))
        assertEquals(Insert, versions.simulate(legacy))
        assertEquals(Duplicate, versions.simulate(legacy.copy(pk = "other-id")))
        val current = legacy.copy(
            pk = "new-id", payload = legacy.payload + (7 to SyncValue.Text("slot")), hlc = Hlc.of(120, 0, 1),
        )
        assertEquals(Update, versions.simulate(current))
        assertEquals(KeepNewerLocal, versions.simulate(legacy))
        assertEquals(Duplicate, versions.simulate(current.copy(pk = "another-device")))
        assertEquals(Update, versions.simulate(medication.deleted(200)))
        assertEquals(Update, versions.simulate(schedule.deleted(200)))
        assertEquals(setOf("med-1-slot"), versions.ids(MEDICATION_DOSE))
        assertEquals(setOf("slot"), versions.ids(MEDICATION_SCHEDULE))
        assertEquals(Delete, versions.simulate(schedule.deleted(250)))
    }

    @Test
    fun dose_prefers_same_id_when_two_schedules_share_a_time_and_keeps_legacy_lookup_after_edit() {
        versions.simulate(record(MEDICATION, "med"))
        val common = mapOf(1 to SyncValue.Int64(1), 2 to SyncValue.Text("med"), 3 to SyncValue.Int64(8))
        val a = record(MEDICATION_DOSE, "a", 100, common + (7 to SyncValue.Text("slot-a")))
        val b = record(MEDICATION_DOSE, "b", 200, common + (7 to SyncValue.Text("slot-b")))
        assertEquals(Insert, versions.simulate(a))
        assertEquals(Insert, versions.simulate(b))
        assertEquals(KeepNewerLocal, versions.simulate(record(MEDICATION_DOSE, "b", 150, common)))
        val moved = a.copy(payload = a.payload + (3 to SyncValue.Int64(9)), hlc = Hlc.of(300, 0, 1))
        assertEquals(Update, versions.simulate(moved))
        assertEquals(Duplicate, versions.simulate(record(MEDICATION_DOSE, "imported", 200, common)))
        assertEquals(setOf("a", "b"), versions.ids(MEDICATION_DOSE))
    }

    @Test
    fun chat_compares_content_ignores_local_image_paths_and_tracks_cascades() {
        val session = record(CHAT_SESSION, "s")
        val message = record(
            CHAT_MESSAGE, "m",
            payload = mapOf(1 to SyncValue.Text("s"), 2 to SyncValue.Text("user"), 3 to SyncValue.Text("example")),
        )
        assertEquals(SkipInvalid, versions.simulate(message))
        assertEquals(Insert, versions.simulate(session))
        assertEquals(Insert, versions.simulate(message))
        assertEquals(Duplicate, versions.simulate(session.copy(hlc = Hlc.of(200, 0, 1))))
        assertEquals(Duplicate, versions.simulate(message.copy(payload = message.payload + (4 to SyncValue.Text("image")))))
        assertEquals(Update, versions.simulate(message.copy(payload = message.payload + (3 to SyncValue.Text("edit")))))
        assertEquals(Delete, versions.simulate(session.deleted(200)))
        assertTrue(versions.ids(CHAT_MESSAGE).isEmpty())
        assertEquals(mapOf(CHAT_MESSAGE to 1), versions.cascadeDeletes)
    }

    @Test
    fun cascade_counts_exclude_already_deleted_and_moved_children() {
        val first = record(CHAT_SESSION, "first")
        val second = record(CHAT_SESSION, "second")
        versions.simulate(first)
        versions.simulate(second)
        val message = record(CHAT_MESSAGE, "a", payload = mapOf(1 to SyncValue.Text("first")))
        versions.simulate(message)
        versions.simulate(message.copy(pk = "b"))
        versions.simulate(message.copy(pk = "c"))
        assertEquals(Delete, versions.simulate(message.copy(pk = "b").deleted(110)))
        assertEquals(Update, versions.simulate(message.copy(payload = mapOf(1 to SyncValue.Text("second")))))
        assertEquals(Delete, versions.simulate(first.deleted(120)))
        assertEquals(setOf("a"), versions.ids(CHAT_MESSAGE))
        assertEquals(mapOf(CHAT_MESSAGE to 1), versions.cascadeDeletes)
        assertEquals(Delete, versions.simulate(second.deleted(130)))
        assertEquals(mapOf(CHAT_MESSAGE to 2), versions.cascadeDeletes)
    }

    @Test
    fun route_points_track_their_own_identity_and_follow_parent_deletion() {
        val exercise = record(EXERCISE_SESSION, "workout")
        val point = record(ROUTE_POINT, "point", payload = mapOf(1 to SyncValue.Text("workout")))
        assertEquals(Insert, versions.simulate(exercise))
        assertEquals(Insert, versions.simulate(point))
        assertEquals(Duplicate, versions.simulate(point))
        assertEquals(KeepNewerLocal, versions.simulate(point.copy(hlc = Hlc.of(90, 0, 1))))
        assertEquals(Delete, versions.simulate(exercise.deleted(200)))
        assertTrue(versions.ids(ROUTE_POINT).isEmpty())
        assertEquals(mapOf(ROUTE_POINT to 1), versions.cascadeDeletes)
    }
}
