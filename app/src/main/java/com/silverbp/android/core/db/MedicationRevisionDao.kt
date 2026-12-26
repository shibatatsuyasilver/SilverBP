package com.silverbp.android.core.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class MedicationHistoryRows(
    @Embedded val medication: MedicationEntity,
    @Relation(parentColumn = "id", entityColumn = "medicationId")
    val revisions: List<MedicationRevisionEntity>,
    @Relation(parentColumn = "id", entityColumn = "medicationId")
    val doses: List<MedicationDoseEntity>,
)

@Dao
interface MedicationRevisionDao {
    @Insert
    suspend fun insert(revision: MedicationRevisionEntity)

    @Query("SELECT * FROM medication_revision WHERE id = :id")
    suspend fun findById(id: String): MedicationRevisionEntity?

    @Query("SELECT * FROM medication_revision ORDER BY effectiveAt, recordedAt, id")
    suspend fun all(): List<MedicationRevisionEntity>

    @Query(
        "SELECT r.* FROM medication_revision r JOIN medication m ON r.medicationId = m.id " +
            "WHERE m.memberId = :memberId ORDER BY r.effectiveAt DESC, r.recordedAt DESC, r.id DESC",
    )
    fun observeForMember(memberId: String): Flow<List<MedicationRevisionEntity>>

    @Query(
        "SELECT DISTINCT r.* FROM medication_dose d JOIN medication m ON m.id = d.medicationId " +
            "JOIN medication_revision r ON r.id = d.revisionId AND r.medicationId = m.id " +
            "WHERE m.memberId = :memberId AND d.dayStart = :dayStart",
    )
    fun observeDoseRevisions(memberId: String, dayStart: Long): Flow<List<MedicationRevisionEntity>>

    @Transaction
    @Query("SELECT * FROM medication WHERE memberId = :memberId AND id = :medicationId")
    fun observeHistory(memberId: String, medicationId: String): Flow<MedicationHistoryRows?>

    /** Permanent removal only. Foreign keys cascade to all schedules, doses and revisions. */
    @Query("DELETE FROM medication WHERE id = :id")
    suspend fun deleteMedication(id: String)
}
