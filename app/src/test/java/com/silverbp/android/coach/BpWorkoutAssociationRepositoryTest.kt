package com.silverbp.android.coach

import com.silverbp.android.analytics.WorkoutBpSession
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.BpWorkoutAssociationEntity
import com.silverbp.android.core.db.FakeBpWorkoutAssociationDao
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class BpWorkoutAssociationRepositoryTest {
    private val start = Instant.parse("2026-01-01T10:00:00Z")
    private val cardio = WorkoutBpSession("run", "cardio", ActivityKind.Running, start, start.plusSeconds(1800))
    private val strength = WorkoutBpSession("gym", "strength", null, start, start.plusSeconds(600))
    private val instant = WorkoutBpSession("brief", "strength", null, start, start)
    private val dao = FakeBpWorkoutAssociationDao()
    private var clock = 1000L
    private var inTransaction = false
    private val repo = BpWorkoutAssociationRepository(
        dao = dao,
        localSync = object : LocalSyncWriter {
            override fun nextHlc(): String {
                check(inTransaction)
                return Hlc.of(clock++, 0, 1L).packed
            }
            override suspend fun delete(type: SyncEntityType, pk: String) = error("unused")
            override suspend fun stamp(type: SyncEntityType, pk: String) = error("unused")
        },
        ownerId = { "owner" },
        findWorkout = { id, type ->
            check(inTransaction)
            listOf(cardio, strength, instant).find { it.id == id && it.sessionType == type }
        },
        inTransaction = { block ->
            inTransaction = true
            try {
                block()
            } finally {
                inTransaction = false
            }
        },
    )

    private fun reading(seconds: Long, member: String = "owner", group: String? = null, sequence: Int? = null): String {
        val row = BpReading(
            systolic = 120,
            diastolic = 75,
            timestamp = start.plusSeconds(seconds),
            memberId = member,
            measurementSessionId = group,
            measurementSequence = sequence,
            sessionTargetCount = group?.let { 2 },
            sessionIntervalSeconds = group?.let { 60 },
        ).toEntity()
        dao.readings.add(row)
        return row.id
    }

    @Test
    fun add_association_stamps_hlc_and_edits_keep_slot_id() = runTest {
        val first = reading(-60)
        val pre = repo.addAssociation(first, "gym", "strength", "pre")
        val post = repo.addAssociation(reading(600), "gym", "strength", "post")
        assertEquals(Hlc.of(1000L, 0, 1L).packed, dao.findById(pre)?.hlcUpdatedAt)
        val newPre = reading(0)
        val newPost = reading(660)
        assertTrue(repo.setAssociation(newPre, "gym", "strength", "pre"))
        assertTrue(repo.setAssociation(newPost, "gym", "strength", "post"))
        assertTrue(repo.forBpReadingId(first).isEmpty())
        assertEquals(pre, repo.forBpReadingId(newPre).single().id)
        assertEquals(post, repo.forBpReadingId(newPost).single().id)
        assertEquals(Hlc.of(1003L, 0, 1L).packed, dao.findById(post)?.hlcUpdatedAt)
        assertEquals(2, repo.observeAll().first().size)
        assertEquals(repo.forSession("gym"), repo.observeForSession("gym").first())
    }

    @Test
    fun invalid_edits_cannot_replace_a_valid_link() = runTest {
        val id = repo.addAssociation(reading(1800), "run", "cardio", "post")
        val saved = dao.findById(id)
        assertFalse(repo.setAssociation(reading(1799), "run", "cardio", "post"))
        assertFalse(repo.setAssociation(reading(9001), "run", "cardio", "post"))
        assertFalse(repo.setAssociation(reading(1801, member = "family"), "run", "cardio", "post"))
        assertFalse(repo.setAssociation(reading(-7201), "run", "cardio", "pre"))
        assertFalse(repo.setAssociation(reading(1801), "run", "strength", "post"))
        assertFalse(repo.setAssociation(reading(1801), "run", "cardio", "unknown"))
        assertFalse(repo.setAssociation("missing", "run", "cardio", "pre"))
        assertEquals(saved, repo.forSession("run").single())
        assertTrue(dao.tombstones.isEmpty())
    }

    @Test
    fun equal_boundaries_do_not_allow_one_reading_or_equal_times_in_both_roles() = runTest {
        val first = reading(0)
        assertTrue(repo.setAssociation(first, "brief", "strength", "pre"))
        assertFalse(repo.setAssociation(first, "brief", "strength", "post"))
        assertFalse(repo.setAssociation(reading(0), "brief", "strength", "post"))
        assertTrue(repo.setAssociation(reading(1), "brief", "strength", "post"))
    }

    @Test
    fun whole_groups_must_fit_and_cannot_be_reused_until_explicit_unlink() = runTest {
        val pre = reading(-60, group = "one", sequence = 1)
        val other = reading(0, group = "one", sequence = 2)
        assertTrue(repo.setAssociation(pre, "brief", "strength", "pre"))
        assertFalse(repo.setAssociation(other, "brief", "strength", "post"))
        assertFalse(repo.setAssociation(other, "gym", "strength", "pre"))
        assertFalse(repo.setAssociation(pre, "run", "cardio", "pre"))
        repo.unlink("brief", "pre")
        assertTrue(repo.setAssociation(other, "gym", "strength", "pre"))

        reading(599, group = "two", sequence = 1)
        val straddling = reading(660, group = "two", sequence = 2)
        assertFalse(repo.setAssociation(straddling, "gym", "strength", "post"))
    }

    @Test
    fun unlink_by_id_and_slot_write_tombstones_and_allow_newer_relink() = runTest {
        val readingId = reading(-60)
        val pre = repo.addAssociation(readingId, "run", "cardio", "pre")
        val post = repo.addAssociation(reading(1800), "run", "cardio", "post")
        repo.unlink(pre)
        assertEquals(post, repo.forSession("run").single().id)
        repo.unlink("run", "post")
        assertTrue(repo.forSession("run").isEmpty())
        assertEquals(setOf(pre, post), dao.tombstones.keys)
        val marker = dao.tombstones.getValue(pre)
        assertEquals(SyncEntityType.BP_WORKOUT_ASSOCIATION.tableName, marker.entityType)
        assertEquals(pre, repo.addAssociation(readingId, "run", "cardio", "pre"))
        assertTrue(repo.forSession("run").single().hlcUpdatedAt > marker.hlc)
    }

    @Test
    fun legacy_duplicates_are_retired_without_erasing_the_other_session_type() = runTest {
        val old = BpWorkoutAssociationEntity("old", reading(1620), "run", "cardio", "post", 1L)
        val newest = old.copy(id = "newer", createdAt = 2L)
        val other = old.copy(id = "other", sessionType = "strength", bpReadingId = reading(1801))
        listOf(old, newest, other).forEach { dao.upsert(it) }
        assertTrue(repo.setAssociation(reading(1800), "run", "cardio", "post"))
        assertEquals(setOf("old"), dao.tombstones.keys)
        assertEquals(setOf("newer", "other"), repo.forSession("run").map { it.id }.toSet())
        repo.unlink("run", "post", "cardio")
        assertEquals(other, repo.forSession("run").single())
        assertEquals(setOf("old", "newer"), dao.tombstones.keys)
    }

    @Test
    fun orphaned_workout_rows_survive_for_sync_without_reserving_a_reading() = runTest {
        val id = reading(-60)
        repo.addAssociation(id, "run", "cardio", "pre")
        dao.absentWorkouts.add("run")
        assertTrue(repo.observeForExistingWorkouts().first().isEmpty())
        assertTrue(repo.setAssociation(id, "gym", "strength", "pre"))
        assertEquals(2, repo.observeAll().first().size)
        assertEquals("gym", repo.observeForExistingWorkouts().first().single().sessionId)
    }
}
