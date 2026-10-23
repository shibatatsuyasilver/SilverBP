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
        require(id.isNotBlank() && sourceDeviceId.isNotBlank() && memberId.isNotBlank())
        require(recipientId.isNotBlank() && memberName.length <= 120)
        require(peerDeviceId == null || peerDeviceId.isNotBlank())
        require(recipientKind != CareRecipientKind.Device || recipientId == peerDeviceId)
        require(dataTypes > 0 && dataTypes and ALL_TYPES == dataTypes)
        require(from < until && createdAt < expiresAt && revision > 0)
    }

    companion object {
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
    val fields: Map<CareDataType, Set<String>> = mapOf(
        CareDataType.BloodPressure to setOf("systolic", "diastolic", "pulse", "irregularHeartbeat"),
        CareDataType.Glucose to setOf("valueMgdl", "measureContext"),
        CareDataType.Weight to setOf("valueKg"),
        CareDataType.Medication to setOf("name", "dose", "taken", "scheduledHour", "scheduledMinute", "current"),
        CareDataType.Diet to setOf("caloriesKcal", "proteinG", "carbsG", "fatG", "sodiumMg", "sodiumLevelRaw", "vegServings"),
        CareDataType.Exercise to setOf("activityKind", "activeDurationMillis", "distanceMeters", "stepCount", "caloriesKcal", "durationMillis"),
        CareDataType.Sleep to setOf("durationMin"),
    )

    fun filter(grant: CareGrant, records: List<CareRecord>, now: Long): List<CareRecord> {
        grant.validate()
        if (!grant.isActive(now)) return emptyList()
        return records.filter {
            it.memberId == grant.memberId && grant.includes(it.type) &&
                it.timestamp >= grant.from && it.timestamp < grant.until
        }.map { it.copy(values = it.values.filterKeys { key -> key in fields.getValue(it.type) }) }
    }
}
