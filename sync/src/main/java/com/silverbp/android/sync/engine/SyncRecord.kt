package com.silverbp.android.sync.engine

/**
 * Numeric registry of synced entity types. Wire format uses the [tag]
 * (uint) rather than the string name so frames stay compact and forward-
 * compatible. iOS side mirrors this enum 1:1 — keep tag values in lockstep.
 *
 * Phase 1 only emits [BP_READING], [READING_TAG], [TAG], [MEDICATION] and
 * [USER_PROFILE]; the remaining tags are reserved for Phase 2.
 *
 * [MEMBER] (tag 23) is the v18 family-member table — next free tag after the
 * 1–22 + 64/65 already in use. iOS BPCoach must mirror it 1:1 when it adopts
 * multi-member.
 *
 * [GLUCOSE_READING] (tag 24) is the v19 blood-glucose table — next free tag after
 * MEMBER. Born member-native (carries memberId); iOS BPCoach mirrors it 1:1 when
 * it adopts glucose.
 *
 * [WEIGHT_LOG] (tag 25) is the v20 body-weight table — next free tag after
 * GLUCOSE_READING. Born member-native (carries memberId); iOS BPCoach mirrors it
 * 1:1 when it adopts weight.
 */
enum class SyncEntityType(val tag: Int, val tableName: String) {
    BP_READING(1, "bp_reading"),
    USER_PROFILE(2, "user_profile"),
    MEDICATION(3, "medication"),
    MEDICATION_SCHEDULE(4, "medication_schedule"),
    TAG(5, "tag"),
    READING_TAG(6, "reading_tag"),
    EXERCISE_SESSION(7, "exercise_session"),
    ROUTE_POINT(8, "route_point"),
    ACHIEVEMENT(9, "achievement"),
    DAILY_STEP_LOG(10, "daily_step_log"),
    CHAT_SESSION(11, "chat_session"),
    CHAT_MESSAGE(12, "chat_message"),
    COACH_PLAN(13, "coach_plan"),
    COACH_TASK(14, "coach_task"),
    SLEEP_LOG(15, "sleep_log"),
    DIET_CHECK(16, "diet_check"),
    MEDICATION_DOSE(17, "medication_dose"),
    EXERCISE_CATALOG_ITEM(18, "exercise_catalog_item"),
    STRENGTH_WORKOUT_SESSION(19, "strength_workout_session"),
    SET_LOG(20, "set_log"),
    BP_WORKOUT_ASSOCIATION(21, "bp_workout_association"),
    FOOD_LOG(22, "food_log"),
    MEMBER(23, "member"),
    GLUCOSE_READING(24, "glucose_reading"),
    WEIGHT_LOG(25, "weight_log"),
    /** Versioned, read-only care envelope. Older peers must upgrade before sharing. */
    CARE_SHARE(26, "care_share"),
    /** Append-only prescription snapshots. Parent and dose field tags stay compatible. */
    MEDICATION_REVISION(27, "medication_revision"),
    /** Backup-only records. Never put new record types on a legacy LAN peer's watermark. */
    STRENGTH_WORKOUT_TEMPLATE(28, "strength_workout_template"),
    STRENGTH_WORKOUT_TEMPLATE_ITEM(29, "strength_workout_template_item"),
    /** v28 owner records. The Exercise care grant deliberately excludes these types. */
    TRAINING_PROFILE(30, "training_profile"),
    TRAINING_FEEDBACK(31, "training_feedback"),
    TRAINING_WEEK(32, "training_week"),
    TRAINING_TASK_DETAIL(33, "training_task_detail"),
    TRAINING_TASK_SESSION(34, "training_task_session"),
    TRAINING_CHECKIN(35, "training_checkin"),
    SETTINGS_KV(64, "settings_kv"),
    BLOB_META(65, "blob_meta");

    companion object {
        private val byTag = entries.associateBy { it.tag }

        /**
         * Resolve a wire tag, or null when this build doesn't know the type — a
         * newer peer/backup may carry record types added on the other side. Callers
         * decoding untrusted frames should skip unknown types rather than crash.
         */
        fun fromTag(tag: Int): SyncEntityType? = byTag[tag]
    }
}

/**
 * Sealed payload value types we transit on the wire. CBOR can carry any of
 * these natively; mappers translate entity columns to these. Mirror of iOS
 * `SyncValue`.
 */
sealed class SyncValue {
    object Null : SyncValue() { override fun toString() = "null" }
    data class Bool(val value: Boolean) : SyncValue()
    data class Int64(val value: Long) : SyncValue()
    data class Double(val value: kotlin.Double) : SyncValue()
    data class Text(val value: String) : SyncValue()
    data class Bytes(val value: ByteArray) : SyncValue() {
        override fun equals(other: Any?): Boolean =
            other is Bytes && value.contentEquals(other.value)
        override fun hashCode(): Int = value.contentHashCode()
    }
}

/**
 * Decoded form of a CBOR `SyncRecord` frame. The on-the-wire CBOR map uses
 * numeric keys (1=type, 2=pk, 3=hlc, 4=deletedAt, 5=payload) for compactness;
 * see [com.silverbp.android.sync.transport.SyncRecordCodec] for the encoding
 * boundary.
 *
 * `payload` is an entity-specific map keyed by integer tag. When [deletedAt]
 * is non-null the record is a tombstone. A v26 medication tombstone can
 * carry a permanent-delete flag to distinguish it from a legacy removal.
 */
data class SyncRecord(
    val type: SyncEntityType,
    val pk: String,
    val hlc: Hlc,
    val deletedAt: Long?,
    val payload: Map<Int, SyncValue>,
) {
    val isTombstone: Boolean get() = deletedAt != null
}
