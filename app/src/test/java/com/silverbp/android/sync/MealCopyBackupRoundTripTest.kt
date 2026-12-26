package com.silverbp.android.sync

import com.silverbp.android.backup.BackupCodec
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.nutrition.FakeFoodLogDao
import com.silverbp.android.nutrition.FoodItem
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.nutrition.MealCopyDraft
import com.silverbp.android.nutrition.MealType
import com.silverbp.android.sync.BpReadingSyncMapperTest.FakeSyncDao
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncValue
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MealCopyBackupRoundTripTest {
    @Test fun originalAndCopyHaveSeparateRowsOnTheExistingFoodLogWireFormat() = runTest {
        val now = Instant.parse("2026-04-10T15:59:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val original = FoodLog(
            timestamp = now.minusSeconds(86400),
            createdAt = now,
            updatedAt = now,
            hcRecordId = "device-only",
            description = "Breakfast",
            mealType = MealType.Breakfast,
            items = listOf(FoodItem("Toast", grams = 40.0)),
            calories = 120.0,
        )
        val copy = MealCopyDraft.from(original, clock)
            .withMultiplier("1.5").copy(proteinGInput = "0").toFoodLog(clock)
        val rows = FakeFoodLogDao()
        val mapper = FoodLogSyncMapper(rows, FakeSyncDao())
        val records = listOf(original, copy).mapIndexed { index, log ->
            mapper.encode(log.toEntity(), Hlc.of(now.toEpochMilli(), index, 1))
        }
        assertEquals((1..24).toSet(), records.last().payload.keys)
        assertEquals(SyncValue.Null, records.last().payload[15])
        assertEquals(SyncValue.Double(0.0), records.last().payload[10])
        val manifest = BackupCodec.Manifest(
            manifestVersion = 2, sourcePlatform = "android", schemaVersion = 26,
            hlcNodeIdHex = "0123456789abcdef", includesChat = false,
        )
        val payload = BackupCodec.decodePayload(BackupCodec.encodePayload(manifest, records))
        payload.records.forEach { mapper.apply(it) }
        assertEquals(2, rows.count())
        assertEquals(original.copy(hcRecordId = null), rows.findById(original.id.toString())?.toDomain())
        assertEquals(copy, rows.findById(copy.id.toString())?.toDomain())
    }
}
