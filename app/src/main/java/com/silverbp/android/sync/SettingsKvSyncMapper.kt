package com.silverbp.android.sync

import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.settings.KvValue
import com.silverbp.android.settings.PortableSettingsPolicy
import com.silverbp.android.settings.PortableSettingsPolicy.CHAT_HEALTH_POLICY
import com.silverbp.android.settings.PortableSettingsPolicy.CHAT_INCLUDE_RECORDS
import com.silverbp.android.settings.PortableSettingsPolicy.COACH_HEALTH_POLICY
import com.silverbp.android.settings.UserSettingsRepository
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 實作預留的 [SyncEntityType.SETTINGS_KV] (tag 64).
 *
 * DataStore preferences 不是 Room 表,所以這支 mapper 和其他 entity mapper 不一樣 —
 * 沒有 `SyncRecordMapper<TEntity>` 的 `encode(entity, hlc)` 形式,而是直接從
 * [UserSettingsRepository] 抽出整個 snapshot,把每個非預設鍵變成一筆 record.
 *
 * **每個 DataStore 鍵 → 一筆 SyncRecord** 的好處:
 *  - LWW gate 在 per-key 層級工作,將來若要擴到 LAN sync 不用改 wire 格式.
 *  - 跨平台對等: iOS UserDefaults 也以 per-key 結構暴露,鍵名對齊即可.
 *
 * Wire payload(每筆 SETTINGS_KV record):
 *   pk = DataStore 鍵字串(`Keys.GUIDELINE.name` 等)
 *   payload:
 *     1: type_tag  (uint, 0=bool, 1=int, 2=long, 3=float, 4=text)
 *     2: value     (對應的 SyncValue type)
 *
 * API 金鑰只留在本機。**敏感欄位**(system prompt、chat persona、user nickname)
 * 透過 [UserSettingsRepository.snapshotKv] 已經以明文形式吐出 — AES-GCM 容器
 * 保護整個載荷的機密性. 匯入時透過 [UserSettingsRepository.applyKvBatch] 寫回,
 * 敏感欄位會以目標裝置的 Keystore 重新加密.
 */
class SettingsKvSyncMapper internal constructor(
    private val snapshot: suspend () -> Map<String, KvValue>,
    private val applyBatch: suspend (Map<String, KvValue?>, String?) -> Unit,
) {
    constructor(settings: UserSettingsRepository) : this(settings::snapshotKv, settings::applyKvBatch)

    private object Field {
        const val TYPE_TAG = 1
        const val VALUE = 2
    }

    private object TypeTag {
        const val BOOL = 0
        const val INT = 1
        const val LONG = 2
        const val FLOAT = 3
        const val TEXT = 4
    }

    /** 抓 DataStore snapshot,把每個非預設鍵編成一筆 SyncRecord. */
    suspend fun snapshotRecords(clock: HlcClock): List<SyncRecord> {
        // Apply the same allowlist in both directions. Device-only grants (including
        // training cloud consent) must stay local even if the snapshot grows.
        val kv = snapshot().filterKeys(PortableSettingsPolicy::allows).toMutableMap()
        // A legacy-only snapshot stays legacy-only. For newer snapshots, export both
        // the effective Chat authorization and its switch, even after a partial import.
        // A corrupt policy must never turn into an absent (default-on) Chat grant.
        for (scope in HealthContextScope.entries) {
            val key = when (scope) {
                HealthContextScope.Chat -> CHAT_HEALTH_POLICY
                HealthContextScope.Coach -> COACH_HEALTH_POLICY
            }
            val stored = kv[key] ?: continue
            val policy = HealthContextPolicy.fromStored(
                scope,
                (stored as? KvValue.T)?.value.orEmpty(),
                (kv[CHAT_INCLUDE_RECORDS] as? KvValue.B)?.value,
            )
            // Legacy receivers may use another provider and cannot enforce this on import.
            kv[key] = KvValue.T(policy.copy(reviewBeforeSend = true).encode())
            if (scope == HealthContextScope.Chat) {
                kv[CHAT_INCLUDE_RECORDS] = KvValue.B(policy.enabledCategories.isNotEmpty())
            }
        }
        return kv.map { (key, value) ->
            SyncRecord(
                type = SyncEntityType.SETTINGS_KV,
                pk = key,
                hlc = clock.next(),
                deletedAt = null,
                payload = encodeValue(value),
            )
        }
    }

    suspend fun apply(record: SyncRecord) {
        require(record.type == SyncEntityType.SETTINGS_KV)
        if (!PortableSettingsPolicy.allows(record.pk)) return
        val value = if (record.isTombstone) null else normalizedValue(record) ?: return
        applyBatch(mapOf(record.pk to value), null)
    }

    /**
     * DataStore has no persisted per-key HLC. Compare normalized values without
     * calling snapshotRecords(), which would advance the live sync clock.
     * Keep at most one valid value per allowlisted key, even for repeated frames.
     */
    internal suspend fun planRestore(records: Sequence<SyncRecord>): SettingsRestorePlan {
        val local = snapshot()
        val winners = mutableMapOf<String, Pair<Hlc, KvValue?>>()
        val counts = mutableMapOf<RestoreDecision, Int>()
        fun count(decision: RestoreDecision) {
            counts[decision] = counts.getOrDefault(decision, 0) + 1
        }

        val context = currentCoroutineContext()
        for (record in records) {
            context.ensureActive()
            if (record.type != SyncEntityType.SETTINGS_KV) continue
            val key = record.pk
            if (!PortableSettingsPolicy.allows(key)) {
                count(RestoreDecision.SkipUnsupported)
                continue
            }
            val value = if (record.isTombstone) null else normalizedValue(record)
            if (!record.isTombstone && value == null) {
                count(RestoreDecision.SkipInvalid)
                continue
            }
            val previous = winners[key]
            if (previous != null) {
                count(RestoreDecision.Duplicate)
                if (previous.first >= record.hlc) continue
            }
            winners[key] = record.hlc to value
        }

        val changes = mutableMapOf<String, KvValue?>()
        for ((key, winner) in winners) {
            val value = winner.second
            val existing = local[key]
            // snapshotKv omits empty sensitive strings, which represent the default.
            val emptyDefault = existing == null && PortableSettingsPolicy.isSensitive(key) &&
                value == KvValue.T("")
            val decision = when {
                existing == value || emptyDefault -> RestoreDecision.Duplicate
                PortableSettingsPolicy.keepLocalOnRestore(key) -> RestoreDecision.SkipUnsupported
                value == null -> RestoreDecision.Delete
                existing == null -> RestoreDecision.Insert
                else -> RestoreDecision.Update
            }
            count(decision)
            if (decision.writesData) changes[key] = value
        }
        return SettingsRestorePlan(
            localFingerprint = PortableSettingsPolicy.fingerprint(local),
            counts = counts,
            changes = changes,
            expectedFingerprint = PortableSettingsPolicy.fingerprint(local.filterKeys { it in changes }),
        )
    }

    /** Run only after the Room transaction commits. An edit failure leaves all settings intact. */
    internal suspend fun applyRestore(plan: SettingsRestorePlan) {
        if (plan.changeCount > 0) applyBatch(plan.changes, plan.expectedFingerprint)
    }

    private fun normalizedValue(record: SyncRecord): KvValue? =
        decodeValue(record.payload)?.let { PortableSettingsPolicy.normalize(record.pk, it) }

    // ---- encode / decode ----

    private fun encodeValue(v: KvValue): Map<Int, SyncValue> = when (v) {
        is KvValue.B -> mapOf(
            Field.TYPE_TAG to SyncValue.Int64(TypeTag.BOOL.toLong()),
            Field.VALUE to SyncValue.Bool(v.value),
        )
        is KvValue.I -> mapOf(
            Field.TYPE_TAG to SyncValue.Int64(TypeTag.INT.toLong()),
            Field.VALUE to SyncValue.Int64(v.value.toLong()),
        )
        is KvValue.L -> mapOf(
            Field.TYPE_TAG to SyncValue.Int64(TypeTag.LONG.toLong()),
            Field.VALUE to SyncValue.Int64(v.value),
        )
        is KvValue.F -> mapOf(
            Field.TYPE_TAG to SyncValue.Int64(TypeTag.FLOAT.toLong()),
            Field.VALUE to SyncValue.Double(v.value.toDouble()),
        )
        is KvValue.T -> mapOf(
            Field.TYPE_TAG to SyncValue.Int64(TypeTag.TEXT.toLong()),
            Field.VALUE to SyncValue.Text(v.value),
        )
    }

    private fun decodeValue(p: Map<Int, SyncValue>): KvValue? {
        val tag = (p[Field.TYPE_TAG] as? SyncValue.Int64)?.value ?: return null
        if (tag !in TypeTag.BOOL.toLong()..TypeTag.TEXT.toLong()) return null
        return when (tag.toInt()) {
            TypeTag.BOOL -> (p[Field.VALUE] as? SyncValue.Bool)?.let { KvValue.B(it.value) }
            TypeTag.INT -> (p[Field.VALUE] as? SyncValue.Int64)?.value
                ?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }
                ?.let { KvValue.I(it.toInt()) }
            TypeTag.LONG -> (p[Field.VALUE] as? SyncValue.Int64)?.let { KvValue.L(it.value) }
            TypeTag.FLOAT -> (p[Field.VALUE] as? SyncValue.Double)?.let { KvValue.F(it.value.toFloat()) }
            TypeTag.TEXT -> (p[Field.VALUE] as? SyncValue.Text)?.let { KvValue.T(it.value) }
            else -> null
        }
    }
}

/** Keep the private changes only while applying or retrying, never in preview/UI state. */
internal class SettingsRestorePlan(
    val localFingerprint: String,
    val counts: Map<RestoreDecision, Int>,
    internal val changes: Map<String, KvValue?>,
    internal val expectedFingerprint: String,
) {
    val changeCount: Int get() = changes.size
}
