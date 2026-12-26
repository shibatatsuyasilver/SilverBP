package com.silverbp.android.core.db

import kotlinx.coroutines.flow.flowOf

/** Shared repository + wire-mapper fixture. Raw listAll still includes orphaned links. */
internal class FakeBpWorkoutAssociationDao : BpWorkoutAssociationDao {
    private val links = mutableMapOf<String, BpWorkoutAssociationEntity>()
    val readings = mutableListOf<BpReadingEntity>()
    val tombstones = mutableMapOf<String, TombstoneEntity>()
    val absentWorkouts = mutableSetOf<String>()
    private val active get() = links.values.filter { it.sessionId !in absentWorkouts }

    override suspend fun upsert(association: BpWorkoutAssociationEntity) {
        links[association.id] = association
    }

    override fun observeAll() = flowOf(links.values.toList())
    override fun observeForExistingWorkouts() = flowOf(active)
    override fun observeForSession(sessionId: String) = flowOf(links.values.filter { it.sessionId == sessionId })
    override suspend fun forSession(sessionId: String) = links.values.filter { it.sessionId == sessionId }
    override suspend fun findById(id: String) = links[id]
    override suspend fun listAll() = links.values.sortedBy { it.createdAt }
    override suspend fun forBpReadingId(bpReadingId: String) = links.values.filter { it.bpReadingId == bpReadingId }
    override suspend fun forReadingsWithWorkout(ids: List<String>) = active.filter { it.bpReadingId in ids }

    override suspend fun ownerReadingsForPairing(ownerId: String, ids: List<String>): List<BpReadingEntity> {
        val own = readings.filter { it.memberId == ownerId }
        val groups = own.filter { it.id in ids }.mapNotNull { it.measurementSessionId }
        return own.filter { it.id in ids || it.measurementSessionId in groups }
    }

    override suspend fun deleteById(id: String) {
        links.remove(id)
    }

    override suspend fun deleteForSlot(sessionId: String, contextType: String, sessionType: String?) {
        links.values.removeAll {
            it.sessionId == sessionId && it.contextType == contextType && (sessionType == null || it.sessionType == sessionType)
        }
    }

    override suspend fun upsertTombstones(rows: List<TombstoneEntity>) {
        rows.forEach { tombstones[it.pk] = it }
    }
}
