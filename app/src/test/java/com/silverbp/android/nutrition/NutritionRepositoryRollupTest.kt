package com.silverbp.android.nutrition

import com.silverbp.android.backup.RestoreDecision
import com.silverbp.android.core.db.DietCheckEntity
import com.silverbp.android.core.db.DietDao
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.sync.DietCheckSyncMapper
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.RestoreVersions
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.toSyncRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class NutritionRepositoryRollupTest {
    private val zone = ZoneId.of("America/New_York")
    private val day = LocalDate.of(2026, 3, 8)
    private val start = day.atStartOfDay(zone).toInstant()
    private val dayKey = start.toEpochMilli()
    private val food = FakeFoodLogDao()
    private val diet = FakeDietDao()
    private val repo = NutritionRepository(food, diet, zone = { zone })
    private val unknown = FoodLog(timestamp = start)
    private val known = FoodLog(timestamp = start.plusSeconds(1), sodiumMg = 1600.0)

    @Test fun unknownOnlyNeverRecordsLowAndClearsALegacyFoodEntry() = runTest {
        repo.upsert(unknown)
        assertNull(diet.forDay(dayKey))
        diet.upsert(DietCheckEntity(dayKey, "low", 0, "food", 1))
        repo.upsert(unknown.copy(note = "updated"))
        assertNull(diet.forDay(dayKey))
        repo.delete(unknown.id)
        assertNull(diet.forDay(dayKey))
    }

    @Test fun invalidAmountsDoNotChangeMealsOrRollups() = runTest {
        for (invalid in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val badRows = listOf(
                known.copy(calories = invalid),
                known.copy(sodiumMg = invalid),
                known.copy(proteinG = invalid),
                known.copy(carbsG = invalid),
                known.copy(fatG = invalid),
                known.copy(sugarG = invalid),
                known.copy(fiberG = invalid),
            )
            for (row in badRows) {
                assertTrue(runCatching { repo.upsert(row) }.exceptionOrNull() is IllegalArgumentException)
            }
        }
        assertEquals(0, repo.count())
        assertNull(diet.forDay(dayKey))
    }

    @Test fun explicitZeroIsKnownAndDeletingLastMealClearsTheRollup() = runTest {
        repo.upsert(known.copy(sodiumMg = 0.0))
        assertEquals("low", diet.forDay(dayKey)?.sodiumLevelRaw)
        assertEquals("food", diet.forDay(dayKey)?.sourceRaw)
        repo.delete(known.id)
        assertNull(diet.forDay(dayKey))
    }

    @Test fun onlyKnownAmountsContributeAndRemovingTheLastKnownClearsTheDay() = runTest {
        val second = FoodLog(timestamp = start.plusSeconds(2), sodiumMg = 800.0)
        repo.upsert(unknown)
        repo.upsert(known)
        assertEquals("mid", diet.forDay(dayKey)?.sodiumLevelRaw)
        repo.upsert(second)
        assertEquals("high", diet.forDay(dayKey)?.sodiumLevelRaw)
        repo.upsert(second.copy(sodiumMg = null))
        assertEquals("mid", diet.forDay(dayKey)?.sodiumLevelRaw)
        repo.delete(known.id)
        assertEquals(2, repo.count())
        assertNull(diet.forDay(dayKey))
    }

    @Test fun foodChangesCannotOverwriteOrRemoveManualEntriesOrClearHealthConnect() = runTest {
        val manual = DietCheckEntity(dayKey, "high", 3, "manual", 1)
        diet.upsert(manual)
        repo.upsert(known)
        assertEquals(manual, diet.forDay(dayKey))
        repo.delete(known.id)
        assertEquals(manual, diet.forDay(dayKey))
        val hc = manual.copy(sourceRaw = "hc")
        diet.upsert(hc)
        repo.upsert(unknown)
        assertEquals(hc, diet.forDay(dayKey))
        assertTrue(diet.tombstones.isEmpty())
    }

    @Test fun movingLastKnownMealRecomputesBothDays() = runTest {
        val nextDay = day.plusDays(1).atStartOfDay(zone).toInstant()
        repo.upsert(known)
        repo.upsert(known.copy(timestamp = nextDay))
        assertNull(diet.forDay(dayKey))
        assertEquals("mid", diet.forDay(nextDay.toEpochMilli())?.sodiumLevelRaw)
    }

    @Test fun includesLastMillisecondButExcludesNextMidnightOnShortAndLongDays() = runTest {
        for (date in listOf(day, day.plusDays(1), LocalDate.of(2026, 11, 1))) {
            val checks = FakeDietDao()
            val meals = NutritionRepository(FakeFoodLogDao(), checks, zone = { zone })
            val midnight = date.atStartOfDay(zone).toInstant()
            val next = date.plusDays(1).atStartOfDay(zone).toInstant()
            meals.upsert(FoodLog(timestamp = next, sodiumMg = 2400.0))
            meals.upsert(FoodLog(timestamp = next.minusMillis(1), sodiumMg = 1600.0))
            meals.upsert(FoodLog(timestamp = midnight))
            assertEquals("mid", checks.forDay(midnight.toEpochMilli())?.sodiumLevelRaw)
            assertEquals("high", checks.forDay(next.toEpochMilli())?.sodiumLevelRaw)
        }
    }

    @Test fun foodTombstoneTravelsWithDeletesAndOnlyClearsAutomaticRowsOnMerge() = runTest {
        val writer = object : LocalSyncWriter {
            var tick = 1L
            override fun nextHlc() = Hlc.of(tick++, 0, 1).packed
            override suspend fun delete(type: SyncEntityType, pk: String) {
                assertEquals(SyncEntityType.FOOD_LOG, type)
                food.delete(pk)
            }
            override suspend fun stamp(type: SyncEntityType, pk: String) = error("unused")
        }
        val synced = NutritionRepository(food, diet, localSync = writer, zone = { zone })
        synced.upsert(known)
        val entry = requireNotNull(diet.forDay(dayKey))
        synced.upsert(unknown)
        synced.delete(known.id)
        assertNull(diet.forDay(dayKey))
        val marker = diet.tombstones.single()
        assertEquals(SyncEntityType.DIET_CHECK.tableName, marker.entityType)
        assertEquals(dayKey.toString(), marker.pk)
        assertTrue(marker.hlc > entry.hlcUpdatedAt)

        val peer = FakeDietDao()
        val mapper = DietCheckSyncMapper(peer)
        val preview = RestoreVersions()
        val automatic = mapper.encode(entry, Hlc(entry.hlcUpdatedAt))
        val deletion = requireNotNull(marker.toSyncRecord())
        assertEquals(RestoreDecision.Insert, preview.simulate(automatic))
        mapper.apply(automatic)
        assertEquals(RestoreDecision.Delete, preview.simulate(deletion))
        mapper.apply(deletion)
        assertNull(peer.forDay(dayKey))
        assertEquals(marker, peer.tombstones.single())
        assertEquals(RestoreDecision.KeepNewerLocal, preview.simulate(automatic))

        for (source in listOf("manual", "hc")) {
            val protected = entry.copy(sourceRaw = source, hlcUpdatedAt = Hlc.of(1, 0, 1).packed)
            val protectedPreview = RestoreVersions()
            protectedPreview.simulate(mapper.encode(protected, Hlc(protected.hlcUpdatedAt)))
            val local = FakeDietDao()
            local.upsert(protected)
            val inbound = DietCheckSyncMapper(local)
            if (source == "manual") {
                assertEquals(RestoreDecision.SkipUnsupported, protectedPreview.simulate(automatic))
                inbound.apply(automatic)
            }
            assertEquals(RestoreDecision.SkipUnsupported, protectedPreview.simulate(deletion))
            inbound.apply(deletion)
            assertEquals(protected, local.forDay(dayKey))
            assertTrue(local.tombstones.isEmpty())
        }
    }

    private class FakeDietDao : DietDao {
        private val rows = mutableMapOf<Long, DietCheckEntity>()
        val tombstones = mutableListOf<TombstoneEntity>()
        override suspend fun forDay(dayStart: Long) = rows[dayStart]
        override suspend fun upsert(entry: DietCheckEntity) {
            rows[entry.dayStart] = entry
        }
        override suspend fun deleteFoodForDay(dayStart: Long) {
            if (rows[dayStart]?.sourceRaw == "food") rows.remove(dayStart)
        }
        override suspend fun upsertTombstone(tombstone: TombstoneEntity) {
            tombstones.add(tombstone)
        }
        override fun observeRange(from: Long, to: Long): Flow<List<DietCheckEntity>> = error("unused")
        override suspend fun range(from: Long, to: Long): List<DietCheckEntity> = error("unused")
        override suspend fun listAll(): List<DietCheckEntity> = error("unused")
    }
}
