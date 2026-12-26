package com.silverbp.android.sync.care

import kotlinx.serialization.Serializable

@Serializable
enum class CareDataType(val bit: Long) {
    BloodPressure(1), Glucose(2), Weight(4), Medication(8), Diet(16), Exercise(32), Sleep(64),
}

@Serializable
enum class CareRecipientKind { Member, Device }

/** Immutable scope. Changing scope requires a new grant and fresh recipient consent. */
@Serializable
data class CareGrant(
    val id: String,
    val sourceDeviceId: String,
    val recipientKind: CareRecipientKind,
    val recipientId: String,
    val peerDeviceId: String?,
    val memberId: String,
    val memberName: String,
    val dataTypes: Long,
    val from: Long,
    val until: Long,
    val createdAt: Long,
    val expiresAt: Long,
    val revision: Long = 1,
    val revokedAt: Long? = null,
) {
    fun isActive(now: Long): Boolean = revokedAt == null && now >= createdAt && now < expiresAt
    fun includes(type: CareDataType): Boolean = dataTypes and type.bit != 0L

    fun validate() {
        for (value in listOf(id, sourceDeviceId, memberId, recipientId)) validateIdentifier(value)
        com.silverbp.android.sync.pairing.PeerIdentity.validate(sourceDeviceId)
        peerDeviceId?.let { com.silverbp.android.sync.pairing.PeerIdentity.validate(it) }
        require(memberName.length <= 120 && memberName.none { it.isISOControl() })
        require(recipientKind != CareRecipientKind.Device || recipientId == peerDeviceId)
        require(dataTypes > 0 && dataTypes and ALL_TYPES == dataTypes)
        require(from >= 0 && from < until && createdAt >= 0 && createdAt < expiresAt && revision > 0)
        require(revokedAt == null || revokedAt >= 0)
    }

    companion object {
        internal fun validateIdentifier(value: String) {
            require(value.isNotBlank() && value.length <= 128 && value.none { it.isISOControl() }) {
                "Invalid care identifier"
            }
        }
        val ALL_TYPES: Long = CareDataType.entries.fold(0L) { mask, type -> mask or type.bit }
    }
}

/** A deliberately small clinical projection: no arbitrary notes, photos, GPS, chat or settings. */
@Serializable
data class CareRecord(
    val id: String,
    val memberId: String,
    val type: CareDataType,
    val timestamp: Long,
    val values: Map<String, String>,
)

object CarePolicy {
    const val MAX_RECORDS = 10_000
    const val MAX_VALUE_CHARS = 2048
    const val MAX_TRANSFER_BYTES = 4_000_000L

    fun validateRecords(records: List<CareRecord>) {
        require(records.size <= MAX_RECORDS) { "Too many care records" }
        for (record in records) {
            CareGrant.validateIdentifier(record.id)
            CareGrant.validateIdentifier(record.memberId)
            require(record.timestamp >= 0 && record.values.size <= 32) { "Invalid care record" }
            require(record.values.all { (key, value) ->
                key.length in 1..64 && key.none { it.isISOControl() } && value.length <= MAX_VALUE_CHARS &&
                    value.none { it.isISOControl() }
            }) { "Invalid care record values" }
        }
    }

    private val legacyMedicationFields = setOf("name", "dose", "taken", "scheduledHour", "scheduledMinute", "current")

    val fields: Map<CareDataType, Set<String>> = mapOf(
        CareDataType.BloodPressure to setOf("systolic", "diastolic", "pulse", "irregularHeartbeat"),
        CareDataType.Glucose to setOf("valueMgdl", "measureContext"),
        CareDataType.Weight to setOf("valueKg"),
        CareDataType.Medication to legacyMedicationFields + setOf("changeType", "snapshot"),
        CareDataType.Diet to setOf("caloriesKcal", "proteinG", "carbsG", "fatG", "sodiumMg", "sodiumLevelRaw", "vegServings"),
        CareDataType.Exercise to setOf("activityKind", "activeDurationMillis", "distanceMeters", "stepCount", "caloriesKcal", "durationMillis"),
        CareDataType.Sleep to setOf("durationMin"),
    )

    fun filter(
        grant: CareGrant,
        records: List<CareRecord>,
        now: Long,
        supportsPrescriptionHistory: Boolean = true,
    ): List<CareRecord> {
        grant.validate()
        validateRecords(records)
        if (!grant.isActive(now)) return emptyList()
        return records.filter {
            it.memberId == grant.memberId && grant.includes(it.type) &&
                it.timestamp >= grant.from && it.timestamp < grant.until
        }.mapNotNull { record ->
            // Pre-v26 receivers reject an entire grant if even one field
            // falls outside their allowlist. Send only their original rows.
            val allowed = if (record.type == CareDataType.Medication && !supportsPrescriptionHistory) {
                if ("changeType" in record.values) return@mapNotNull null
                legacyMedicationFields
            } else fields.getValue(record.type)
            record.copy(values = record.values.filterKeys { key -> key in allowed })
        }
    }
}
