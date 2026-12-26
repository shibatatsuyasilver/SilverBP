package com.silverbp.android.sync

import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType

/**
 * Fixed allowlist mapping each LWW-gated [SyncEntityType] to its Room table and
 * primary-key column. Used by [CombinedRoomSyncSink] to read the local row's
 * `hlcUpdatedAt` for the B6 gate. The values are compile-time constants — never
 * derived from wire input — so the raw `SELECT hlcUpdatedAt FROM <table> WHERE
 * <pkColumn> = ?` in [com.silverbp.android.core.db.SyncDao.localRowHlc] can't be
 * weaponised by a peer.
 *
 * Membership rule: a type is gated here iff its table carries an `hlcUpdatedAt`
 * column AND the wire `pk` equals the local primary key for that table.
 *
 * Deliberately ABSENT:
 *  - `chat_session` / `chat_message` — no `hlcUpdatedAt` column (backup-only,
 *    overwrite-wins by design); never reach the LAN sink.
 *  - `settings_kv` — DataStore KV, merged by its own mapper, not a Room row.
 *  - `reading_tag` — add-wins set membership, applied out-of-band (Phase 2).
 *  - `medication_dose` — its mapper dedups by content tuple, not pk, so the
 *    wire pk needn't match the local id; the dose mapper does its own hlc check
 *    against the content-matched row instead of this pk-keyed lookup.
 *  - `route_point` — child of exercise_session; not independently editable, no
 *    tombstones, append-only on the receiver.
 */
internal object LwwTables {

    /** (tableName, pkColumn) for each gated type, or null if not pk-gated. */
    fun pkColumnFor(type: SyncEntityType): Pair<String, String>? = when (type) {
        SyncEntityType.BP_READING -> "bp_reading" to "id"
        SyncEntityType.MEDICATION -> "medication" to "id"
        SyncEntityType.MEDICATION_REVISION -> "medication_revision" to "id"
        SyncEntityType.MEDICATION_SCHEDULE -> "medication_schedule" to "id"
        SyncEntityType.EXERCISE_SESSION -> "exercise_session" to "id"
        SyncEntityType.DAILY_STEP_LOG -> "daily_step_log" to "dayStart"
        SyncEntityType.ACHIEVEMENT -> "achievement" to "kindRaw"
        SyncEntityType.COACH_PLAN -> "coach_plan" to "id"
        SyncEntityType.COACH_TASK -> "coach_task" to "id"
        SyncEntityType.SLEEP_LOG -> "sleep_log" to "dayStart"
        SyncEntityType.DIET_CHECK -> "diet_check" to "dayStart"
        SyncEntityType.EXERCISE_CATALOG_ITEM -> "exercise_catalog_item" to "id"
        SyncEntityType.STRENGTH_WORKOUT_SESSION -> "strength_workout_session" to "id"
        SyncEntityType.SET_LOG -> "set_log" to "id"
        SyncEntityType.BP_WORKOUT_ASSOCIATION -> "bp_workout_association" to "id"
        SyncEntityType.FOOD_LOG -> "food_log" to "id"
        SyncEntityType.MEMBER -> "member" to "id"
        SyncEntityType.GLUCOSE_READING -> "glucose_reading" to "id"
        SyncEntityType.WEIGHT_LOG -> "weight_log" to "id"
        SyncEntityType.TRAINING_PROFILE, SyncEntityType.TRAINING_FEEDBACK, SyncEntityType.TRAINING_WEEK,
        SyncEntityType.TRAINING_TASK_SESSION, SyncEntityType.TRAINING_CHECKIN -> type.tableName to "id"
        SyncEntityType.TRAINING_TASK_DETAIL -> type.tableName to "taskId"
        // Not pk-gated (see object KDoc): pass through to the mapper's own
        // apply semantics.
        else -> null
    }

    /**
     * Every table cleared by Replace, including the three local-only tables with no
     * mapper. The reading/tag link has a composite key and cannot be restored, so its
     * cursor row id is sufficient for counting the local links that would be lost.
     */
    fun restoreKey(type: SyncEntityType): String? = when (type) {
        SyncEntityType.USER_PROFILE, SyncEntityType.TAG, SyncEntityType.CHAT_SESSION,
        SyncEntityType.CHAT_MESSAGE, SyncEntityType.ROUTE_POINT, SyncEntityType.MEDICATION_DOSE,
        SyncEntityType.STRENGTH_WORKOUT_TEMPLATE, SyncEntityType.STRENGTH_WORKOUT_TEMPLATE_ITEM -> "id"
        SyncEntityType.READING_TAG -> "restoreRow"
        else -> pkColumnFor(type)?.second
    }

    /** The same strict `incoming > max(live, tombstone)` gate used by the LAN LwwMerger. */
    fun preserved(incoming: Hlc, live: String?, tombstone: String?): RestoreDecision? {
        val local = resolveLocalHlc(live, tombstone) ?: return null
        return when {
            incoming < local -> RestoreDecision.KeepNewerLocal
            incoming == local -> RestoreDecision.Duplicate
            else -> null
        }
    }

    /**
     * Folds the live row's `hlcUpdatedAt` ([live]) and any tombstone hlc
     * ([tombstone]) into the single local high-water HLC the LWW gate compares
     * against. A pre-sync sentinel ("0" or all-zeros) is treated as "no local
     * trace" — it loses to any real inbound HLC, matching how the source side
     * mints a fresh HLC for such rows. Returns null when there's no real local
     * HLC, in which case the gate always applies the incoming record.
     */
    fun resolveLocalHlc(live: String?, tombstone: String?): Hlc? {
        val best = when {
            live == null -> tombstone ?: return null
            tombstone == null -> live
            else -> maxOf(live, tombstone)
        }
        if (best == "0" || best == Hlc.ZERO.packed) return null
        return Hlc(best)
    }
}
