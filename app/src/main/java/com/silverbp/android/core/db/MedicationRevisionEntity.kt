package com.silverbp.android.core.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object MedicationStatus {
    const val ACTIVE = "ACTIVE"
    const val PAUSED = "PAUSED"
    const val DISCONTINUED = "DISCONTINUED"
}

object MedicationChange {
    const val START = "START"
    const val DOSE = "DOSE"
    const val SCHEDULE = "SCHEDULE"
    const val DOSE_AND_SCHEDULE = "DOSE_AND_SCHEDULE"
    const val EDIT = "EDIT"
    const val PAUSE = "PAUSE"
    const val RESUME = "RESUME"
    const val DISCONTINUE = "DISCONTINUE"
    /** First observation of an existing prescription. Its actual start date may be unknown. */
    const val BASELINE = "BASELINE"
}

/** An immutable prescription snapshot. All instants are epoch milliseconds. */
@Entity(
    tableName = "medication_revision",
    foreignKeys = [
        ForeignKey(
            entity = MedicationEntity::class,
            parentColumns = ["id"],
            childColumns = ["medicationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["medicationId", "effectiveAt"])],
)
data class MedicationRevisionEntity(
    @PrimaryKey val id: String,
    val medicationId: String,
    val name: String,
    val dose: String,
    val kind: String,
    val schedulesJson: String,
    val startedAt: Long?,
    val discontinuedAt: Long?,
    val status: String,
    val changeType: String,
    val reason: String?,
    val effectiveAt: Long,
    val recordedAt: Long,
    val hlcUpdatedAt: String = "0",
) {
    fun schedules(): List<MedicationScheduleEntity> = decode(schedulesJson).orEmpty().map {
        MedicationScheduleEntity(it.id, medicationId, it.daysOfWeekMask, it.hour, it.minute, it.enabled)
    }

    // Store the prescription, independent of mutable reminder rows and their sync metadata.
    @Serializable
    private data class Slot(
        val id: String,
        val daysOfWeekMask: Int,
        val hour: Int,
        val minute: Int,
        val enabled: Boolean,
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun encodeSchedules(rows: List<MedicationScheduleEntity>): String =
            json.encodeToString(rows.sortedBy { it.id }.map {
                Slot(it.id, it.daysOfWeekMask, it.hour, it.minute, it.enabled)
            })

        fun validSchedules(json: String): Boolean = decode(json) != null

        private fun decode(value: String): List<Slot>? = try {
            json.decodeFromString<List<Slot>>(value).takeIf { slots ->
                slots.all { it.id.isNotBlank() && it.daysOfWeekMask in 0..127 &&
                    it.hour in 0..23 && it.minute in 0..59 } &&
                    slots.distinctBy { it.id }.size == slots.size
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

val MedicationEntity.status: String
    get() = when {
        discontinuedAt != null -> MedicationStatus.DISCONTINUED
        pausedAt != null -> MedicationStatus.PAUSED
        else -> MedicationStatus.ACTIVE
    }

/** A missing, foreign or inactive prescription link cannot establish a historical dose. */
fun MedicationDoseEntity.resolveRevision(
    snapshots: Map<String, MedicationRevisionEntity>,
): MedicationRevisionEntity? = revisionId?.let(snapshots::get)?.takeIf {
    it.medicationId == medicationId && it.status == MedicationStatus.ACTIVE
}
