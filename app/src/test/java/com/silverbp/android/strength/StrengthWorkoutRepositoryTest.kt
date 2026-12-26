package com.silverbp.android.strength

import com.silverbp.android.core.db.ExerciseCatalogItemEntity
import com.silverbp.android.core.db.ExerciseLibraryDao
import com.silverbp.android.core.db.SetLogEntity
import com.silverbp.android.core.db.StrengthSessionWithSets
import com.silverbp.android.core.db.StrengthWorkoutDao
import com.silverbp.android.core.db.StrengthWorkoutSessionEntity
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrengthWorkoutRepositoryTest {

    private fun catalogItem() = ExerciseCatalogItem(
        id = "catalog-001",
        name = "Bench Press",
        bodyPart = BodyPart.UpperBody,
        muscleGroups = listOf("chest"),
        description = "",
    )

    private fun session(vararg sets: SetLog) = StrengthWorkoutSession(
        id = "session-001",
        startedAt = 1_730_000_000_000L,
        endedAt = 1_730_000_900_000L,
        note = "workout",
        difficulty = DifficultyFeedback.JustRight,
        items = listOf(catalogItem() to sets.toList()),
    )

    @Test
    fun upsert_stamps_session_and_set_logs_with_hlc() = runTest {
        val dao = FakeStrengthDao()
        val writer = FakeLocalSyncWriter(
            Hlc.of(1_000L, 0, 1L).packed,
            Hlc.of(1_001L, 0, 1L).packed,
        )
        val repo = StrengthWorkoutRepository(dao, FakeLibraryDao(), writer)

        repo.upsert(
            session(
                SetLog("set-001", "catalog-001", setNumber = 1, reps = 10),
            ),
        )

        assertEquals(Hlc.of(1_000L, 0, 1L).packed, dao.sessionById("session-001")?.hlcUpdatedAt)
        assertEquals(Hlc.of(1_001L, 0, 1L).packed, dao.setsForSession("session-001").single().hlcUpdatedAt)
    }

    @Test
    fun upsert_writes_tombstone_for_removed_set_log_in_same_mutation_path() = runTest {
        val dao = FakeStrengthDao().apply {
            insertSession(StrengthWorkoutSessionEntity("session-001", 1L, 2L, "", null, 1L, 2L))
            insertSets(
                listOf(
                    SetLogEntity("keep-set", "session-001", "catalog-001", 1, 10, null, true, false, "", 1L),
                    SetLogEntity("removed-set", "session-001", "catalog-001", 2, 8, null, true, false, "", 1L),
                ),
            )
        }
        val deletedHlc = Hlc.of(1_000L, 0, 1L).packed
        val writer = FakeLocalSyncWriter(
            deletedHlc,
            Hlc.of(1_001L, 0, 1L).packed,
        )
        val repo = StrengthWorkoutRepository(dao, FakeLibraryDao(), writer)

        repo.upsert(session(SetLog("keep-set", "catalog-001", setNumber = 1, reps = 10)))

        assertEquals(listOf("keep-set"), dao.setIdsForSession("session-001"))
        val tombstone = dao.tombstones.single()
        assertEquals(SyncEntityType.SET_LOG.tableName, tombstone.entityType)
        assertEquals("removed-set", tombstone.pk)
        assertEquals(deletedHlc, tombstone.hlc)
    }

    @Test
    fun delete_writes_session_and_set_log_tombstones() = runTest {
        val dao = FakeStrengthDao().apply {
            feedbackIds += "strength:session-001"
            feedbackIds += "cardio:session-001"
            matchedIds += "strength:session-001"
            insertSession(StrengthWorkoutSessionEntity("session-001", 1L, 2L, "", null, 1L, 2L))
            insertSets(
                listOf(
                    SetLogEntity("set-001", "session-001", "catalog-001", 1, 10, null, true, false, "", 1L),
                ),
            )
        }
        val deleteHlc = Hlc.of(2_000L, 0, 1L).packed
        val repo = StrengthWorkoutRepository(dao, FakeLibraryDao(), FakeLocalSyncWriter(deleteHlc))

        repo.delete("session-001")

        assertEquals(null, dao.sessionById("session-001"))
        assertTrue(dao.setsForSession("session-001").isEmpty())
        assertEquals(setOf("cardio:session-001"), dao.feedbackIds)
        assertTrue(dao.matchedIds.isEmpty())
        assertEquals(setOf("strength:session-001"), dao.withdrawnCredits)
        assertEquals(
            setOf(
                SyncEntityType.STRENGTH_WORKOUT_SESSION.tableName to "session-001",
                SyncEntityType.SET_LOG.tableName to "set-001",
                SyncEntityType.TRAINING_FEEDBACK.tableName to "strength:session-001",
                SyncEntityType.TRAINING_TASK_SESSION.tableName to "strength:session-001",
            ),
            dao.tombstones.map { it.entityType to it.pk }.toSet(),
        )
        assertTrue(dao.tombstones.all { it.hlc == deleteHlc })
    }

    @Test
    fun upsert_edit_of_existing_session_preserves_createdAt_and_bumps_updatedAt() = runTest {
        // Finding #28: re-saving an existing session (user re-edits note / sets)
        // must KEEP the original creation time; only updatedAt advances to now.
        val dao = FakeStrengthDao().apply {
            insertSession(StrengthWorkoutSessionEntity("session-001", 1L, 2L, "", null, 111L, 222L))
        }
        val writer = FakeLocalSyncWriter(
            Hlc.of(1_000L, 0, 1L).packed,
            Hlc.of(1_001L, 0, 1L).packed,
        )
        val repo = StrengthWorkoutRepository(dao, FakeLibraryDao(), writer)
        val before = System.currentTimeMillis()

        repo.upsert(session(SetLog("set-001", "catalog-001", setNumber = 1, reps = 10)))

        val saved = dao.sessionById("session-001")!!
        assertEquals(111L, saved.createdAt) // original creation time preserved
        assertNotEquals(222L, saved.updatedAt) // updatedAt re-stamped to now
        assertTrue(saved.updatedAt >= before)
    }

    @Test
    fun upsert_new_session_stamps_createdAt_now() = runTest {
        // A brand-new session has no prior row, so createdAt is stamped = now (the
        // same now as updatedAt, both taken once at the top of upsert).
        val dao = FakeStrengthDao()
        val writer = FakeLocalSyncWriter(
            Hlc.of(1_000L, 0, 1L).packed,
            Hlc.of(1_001L, 0, 1L).packed,
        )
        val repo = StrengthWorkoutRepository(dao, FakeLibraryDao(), writer)
        val before = System.currentTimeMillis()

        repo.upsert(session(SetLog("set-001", "catalog-001", setNumber = 1, reps = 10)))

        val saved = dao.sessionById("session-001")!!
        assertTrue(saved.createdAt >= before) // brand-new → createdAt = now
        assertEquals(saved.createdAt, saved.updatedAt) // both stamped from the same now
    }

    internal class FakeStrengthDao(private val templates: FakeWorkoutTemplateDao? = null) : StrengthWorkoutDao {
        private val sessions = mutableMapOf<String, StrengthWorkoutSessionEntity>()
        private val sets = mutableMapOf<String, SetLogEntity>()
        val tombstones = mutableListOf<TombstoneEntity>()
        val feedbackIds = mutableSetOf<String>()
        val matchedIds = mutableSetOf<String>()
        val withdrawnCredits = mutableSetOf<String>()
        override suspend fun deleteTrainingFeedback(id: String) = if (feedbackIds.remove(id)) 1 else 0
        override suspend fun deleteTrainingMatch(id: String) = if (matchedIds.remove(id)) 1 else 0
        override suspend fun clearTrainingCredit(id: String, hlc: String, now: Long) {
            if (id in matchedIds) withdrawnCredits += id
        }
        var singleReads = 0
        var batchReads = 0
        fun setById(id: String) = sets[id]
        private fun graphs() = sessions.values.sortedByDescending { it.endedAt }.map { session ->
            StrengthSessionWithSets(session, sets.values.filter { it.workoutSessionId == session.id })
        }
        override suspend fun sessionsWithSets(startInclusive: Long, endExclusive: Long): List<StrengthSessionWithSets> {
            batchReads++
            return graphs().filter { it.session.startedAt in startInclusive until endExclusive }
                .sortedByDescending { it.session.startedAt }
        }
        override fun observeTemplateHistory(templateId: String?) = flowOf(graphs().filter {
            it.session.templateId != null && (templateId == null || it.session.templateId == templateId)
        })
        override suspend fun latestCompleted() =
            graphs().firstOrNull { it.sets.any { set -> set.isCompleted && !set.skipped } }
        override suspend fun lastCompletedSets(templateId: String, exerciseIds: List<String>): List<SetLogEntity> {
            val history = graphs()
            val recent = history.firstOrNull {
                it.session.templateId == templateId && it.sets.any { set -> set.isCompleted && !set.skipped }
            }
            return (listOfNotNull(recent) + history).flatMap { it.sets.sortedByDescending { set -> set.setNumber } }
                .filter { it.exerciseId in exerciseIds && it.isCompleted && !it.skipped }
                .distinctBy { it.exerciseId }
        }
        override suspend fun markTemplateUsed(templateId: String, endedAt: Long) {
            val row = templates?.get(templateId)?.template ?: return
            val lastUsed = row.lastUsedAt
            if (lastUsed == null || lastUsed < endedAt) templates.upsertTemplate(row.copy(lastUsedAt = endedAt))
        }
        override fun observeAllSessions(): Flow<List<StrengthWorkoutSessionEntity>> =
            flowOf(sessions.values.sortedByDescending { it.startedAt })
        override fun observeSessionById(id: String): Flow<StrengthWorkoutSessionEntity?> = flowOf(sessions[id])
        override suspend fun sessionById(id: String): StrengthWorkoutSessionEntity? = sessions[id]
        override fun observeSetsForSession(id: String): Flow<List<SetLogEntity>> =
            flowOf(sets.values.filter { it.workoutSessionId == id }.sortedBy { it.setNumber })
        override suspend fun setsForSession(id: String): List<SetLogEntity> {
            singleReads++
            return sets.values.filter { it.workoutSessionId == id }.sortedBy { it.setNumber }
        }
        override suspend fun setIdsForSession(id: String): List<String> =
            sets.values.filter { it.workoutSessionId == id }.sortedBy { it.setNumber }.map { it.id }
        override suspend fun insertSession(session: StrengthWorkoutSessionEntity) {
            sessions[session.id] = session
        }
        override suspend fun insertSets(sets: List<SetLogEntity>) {
            sets.forEach { this.sets[it.id] = it }
        }
        override suspend fun clearSets(id: String) {
            sets.entries.removeIf { it.value.workoutSessionId == id }
        }
        override suspend fun delete(id: String) {
            sessions.remove(id)
            sets.entries.removeIf { it.value.workoutSessionId == id }
        }
        override suspend fun upsertTombstones(tombstones: List<TombstoneEntity>) {
            this.tombstones += tombstones
        }
        override suspend fun count(): Int = sessions.size
    }

    internal class FakeLibraryDao : ExerciseLibraryDao {
        private val rows = mutableMapOf<String, ExerciseCatalogItemEntity>()
        var reads = 0
        override fun observeAll(): Flow<List<ExerciseCatalogItemEntity>> = flowOf(rows.values.toList())
        override suspend fun allOnce(): List<ExerciseCatalogItemEntity> {
            reads++
            return rows.values.toList()
        }
        override fun observeFavorites(): Flow<List<ExerciseCatalogItemEntity>> = flowOf(emptyList())
        override fun search(q: String): Flow<List<ExerciseCatalogItemEntity>> = flowOf(emptyList())
        override fun observeByBodyPart(raw: String): Flow<List<ExerciseCatalogItemEntity>> = flowOf(emptyList())
        override suspend fun setFavorite(id: String, fav: Boolean) {}
        override suspend fun setFavoriteWithHlc(id: String, fav: Boolean, hlc: String) {}
        override suspend fun upsert(item: ExerciseCatalogItemEntity) { rows[item.id] = item }
        override suspend fun upsertAll(items: List<ExerciseCatalogItemEntity>) { items.forEach { upsert(it) } }
        override suspend fun count(): Int = rows.size
    }

    private class FakeLocalSyncWriter(vararg values: String) : LocalSyncWriter {
        private val hlcs = ArrayDeque(values.toList())
        override fun nextHlc(): String = hlcs.removeFirst()
        override suspend fun delete(type: SyncEntityType, pk: String) = error("unused")
        override suspend fun stamp(type: SyncEntityType, pk: String) {}
    }
}
