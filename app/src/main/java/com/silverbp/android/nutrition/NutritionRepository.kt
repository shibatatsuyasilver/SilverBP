package com.silverbp.android.nutrition

import com.silverbp.android.core.db.DietCheckEntity
import com.silverbp.android.core.db.DietDao
import com.silverbp.android.core.db.FoodLogDao
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.health.HealthConnectNutritionBridge
import com.silverbp.android.health.classifySodium
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Repository for logged meals. Flow reads, suspend writes, created/updated
 * stamping on upsert — same shape as [com.silverbp.android.core.BpRepository].
 *
 * The meal and its daily Coach [DietCheckEntity] rollup commit together.
 * Health Connect mirroring is best-effort and runs after that transaction.
 *
 * (v1.0) Owner-only by design per roadmap section 3-2 — these operate on the
 * device owner's own sensor / Health Connect / coaching data and are
 * intentionally NOT member-scoped (no memberId). Do not member-scope without a
 * product decision.
 */
class NutritionRepository(
    private val dao: FoodLogDao,
    private val dietDao: DietDao? = null,
    private val healthConnect: HealthConnectNutritionBridge? = null,
    /** Coarse on/off for the Health Connect mirror; defaults off for tests. */
    private val healthConnectEnabled: suspend () -> Boolean = { false },
    private val localSync: LocalSyncWriter? = null,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val inTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) {

    fun observeAll(): Flow<List<FoodLog>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    fun observeRange(from: Instant, to: Instant): Flow<List<FoodLog>> =
        dao.observeRange(from.toEpochMilli(), to.toEpochMilli()).map { list -> list.map { it.toDomain() } }

    suspend fun findById(id: UUID): FoodLog? = dao.findById(id.toString())?.toDomain()

    suspend fun rangeOnce(from: Instant, to: Instant): List<FoodLog> =
        dao.rangeOnce(from.toEpochMilli(), to.toEpochMilli()).map { it.toDomain() }

    suspend fun upsert(log: FoodLog) {
        require(log.hasValidNutrition()) { "Nutrition amounts must be finite and non-negative" }
        lateinit var toSave: FoodLog
        inTransaction {
            val now = Instant.now()
            val existing = dao.findById(log.id.toString())
            toSave = log.copy(
                updatedAt = now,
                createdAt = if (existing == null) now else log.createdAt,
                hcRecordId = log.hcRecordId ?: existing?.hcRecordId,
            )
            val entity = toSave.toEntity().copy(
                hlcUpdatedAt = localSync?.nextHlc() ?: existing?.hlcUpdatedAt ?: "0",
            )
            if (existing == null) dao.insert(entity) else dao.update(entity)

            val localZone = zone()
            val day = log.timestamp.atZone(localZone).toLocalDate()
            val oldDay = existing?.let { Instant.ofEpochMilli(it.timestamp).atZone(localZone).toLocalDate() }
            if (oldDay != null && oldDay != day) updateDietRollup(oldDay, localZone)
            updateDietRollup(day, localZone)
        }

        // The insert has committed. A failed mirror or link write must not prompt
        // the user to retry and log a second meal. Unlinked rows can be backfilled.
        try {
            mirror(toSave)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Health Connect is best-effort.
        }
    }

    private suspend fun mirror(log: FoodLog) {
        if (healthConnect == null || !healthConnectEnabled()) return
        val hcId = healthConnect.write(log) ?: return
        if (hcId == log.hcRecordId) return
        inTransaction {
            // An edit may have changed the meal while the mirror was writing.
            val latest = dao.findById(log.id.toString()) ?: return@inTransaction
            dao.update(
                latest.copy(
                    hcRecordId = hcId,
                    updatedAt = System.currentTimeMillis(),
                    hlcUpdatedAt = localSync?.nextHlc() ?: latest.hlcUpdatedAt,
                ),
            )
        }
    }

    suspend fun delete(id: UUID) {
        var mirrored = false
        inTransaction {
            val existing = dao.findById(id.toString())
            if (localSync != null) {
                localSync.delete(SyncEntityType.FOOD_LOG, id.toString())
            } else {
                dao.delete(id.toString())
            }
            if (existing != null) {
                mirrored = existing.hcRecordId != null
                val localZone = zone()
                updateDietRollup(Instant.ofEpochMilli(existing.timestamp).atZone(localZone).toLocalDate(), localZone)
            }
        }
        // Best-effort removal of the Health Connect mirror (same gating as the
        // upsert mirror); only attempted when the log was actually mirrored.
        if (mirrored && healthConnect != null &&
            runCatching { healthConnectEnabled() }.getOrDefault(false)
        ) {
            healthConnect.delete(id.toString())
        }
    }

    suspend fun count(): Int = dao.count()

    /**
     * Recompute the given day's total logged sodium and write it into the Coach
     * [DietCheckEntity] as a coarse low/mid/high level (the category the Coach
     * engine consumes). Idempotent — recomputed from all of the day's logs, so
     * it never double-counts. Skips days the user set by hand in the Coach diet
     * log (sourceRaw == "manual") so it doesn't clobber explicit input.
     */
    private suspend fun updateDietRollup(forDay: LocalDate, zone: ZoneId) {
        val dd = dietDao ?: return
        val (dayStartMs, endExclusive) = HealthDateRange.Today.window(forDay, zone)
        val existing = dd.forDay(dayStartMs)
        if (existing?.sourceRaw == "manual") return
        // FoodLogDao uses inclusive BETWEEN. Only an explicitly logged zero
        // counts as zero, even if a day contains several description-only meals.
        val known = dao.rangeOnce(dayStartMs, endExclusive - 1).mapNotNull { it.sodiumMg }
        if (known.isEmpty()) {
            if (existing?.sourceRaw == "food") {
                val tombstone = localSync?.let {
                    TombstoneEntity(
                        entityType = SyncEntityType.DIET_CHECK.tableName,
                        pk = dayStartMs.toString(),
                        hlc = it.nextHlc(),
                        deletedAt = System.currentTimeMillis(),
                    )
                }
                dd.clearFoodRollup(dayStartMs, tombstone)
            }
            return
        }
        dd.upsertFoodRollup(
            DietCheckEntity(
                dayStart = dayStartMs,
                sodiumLevelRaw = classifySodium(known.sum().toInt()),
                vegServings = existing?.vegServings ?: 0,
                sourceRaw = "food",
                updatedAt = System.currentTimeMillis(),
                hlcUpdatedAt = localSync?.nextHlc() ?: existing?.hlcUpdatedAt ?: "0",
            ),
        )
    }
}

/** Null is a valid unknown. This guard is shared with the manual/barcode form. */
internal fun FoodLog.hasValidNutrition(): Boolean = listOfNotNull(
    calories, proteinG, carbsG, fatG, sugarG, fiberG, sodiumMg, sodiumMgLow, sodiumMgHigh,
).all { it.isFinite() && it >= 0.0 }
