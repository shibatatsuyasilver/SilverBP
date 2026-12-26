package com.silverbp.android.coach

import com.silverbp.android.core.db.MedicationHistoryRows
import com.silverbp.android.core.db.MedicationRevisionDao
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.sync.MedicationDoseSyncMapperTest.FakeDoseDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

internal class FakeMedicationRevisionDao(
    private val medications: MedicationRepositoryTest.FakeMedicationDao = MedicationRepositoryTest.FakeMedicationDao(),
    private val schedules: MedicationRepositoryTest.FakeScheduleDao = MedicationRepositoryTest.FakeScheduleDao(medications),
    private val doses: FakeDoseDao = FakeDoseDao(),
) : MedicationRevisionDao {
    val rows = linkedMapOf<String, MedicationRevisionEntity>()

    override suspend fun insert(revision: MedicationRevisionEntity) {
        check(revision.id !in rows)
        rows[revision.id] = revision
    }

    override suspend fun findById(id: String) = rows[id]
    override suspend fun all() = rows.values.toList()

    override fun observeForMember(memberId: String) =
        flowOf(rows.values.filter { medications.rows[it.medicationId]?.memberId == memberId })

    override fun observeDoseRevisions(memberId: String, dayStart: Long) = flowOf(
        rows.values.filter { revision ->
            medications.rows[revision.medicationId]?.memberId == memberId &&
                doses.rows.values.any { it.revisionId == revision.id && it.dayStart == dayStart }
        },
    )

    override fun observeHistory(memberId: String, medicationId: String): Flow<MedicationHistoryRows?> {
        val med = medications.rows[medicationId]?.takeIf { it.memberId == memberId }
        return flowOf(med?.let {
            MedicationHistoryRows(
                it,
                rows.values.filter { row -> row.medicationId == medicationId },
                doses.rows.values.filter { row -> row.medicationId == medicationId },
            )
        })
    }

    override suspend fun deleteMedication(id: String) {
        medications.rows.remove(id)
        schedules.deleteForMedication(id)
        doses.rows.entries.removeIf { it.value.medicationId == id }
        rows.entries.removeIf { it.value.medicationId == id }
    }
}
