package com.silverbp.android.exchange

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.core.Arm
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Member
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.core.time.HealthDateWindow
import com.silverbp.android.sync.LocalSyncWriter
import com.silverbp.android.sync.RoomLocalSyncWriter
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomCsvStoreTest {
    private lateinit var db: SilverBpDatabase
    private lateinit var writer: LocalSyncWriter
    private lateinit var store: RoomCsvStore
    private val owner = Member(isOwner = true).toEntity()
    private val member = Member().toEntity()
    private val time = Instant.parse("2023-04-22T08:17:15.234Z")
    private val bp = CsvRecord(member.id, time, CsvMeasurement.Bp(120, 80, 75, Arm.Right, Posture.Standing), "飯後")
    private val glucose = CsvRecord(
        member.id, time, CsvMeasurement.Glucose(GlucoseUnit.mmolToMgdl(5.0), GlucoseUnit.Mmol, MeasureContext.AfterMeal),
    )
    private val weight = CsvRecord(member.id, time, CsvMeasurement.Weight(WeightUnit.lbToKg(125.0), WeightUnit.Lb))
    private val all = CsvType.entries.toSet()

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java)
            .build()
        db.memberDao().upsert(owner)
        db.memberDao().upsert(member)
        writer = RoomLocalSyncWriter(db.localSyncMutationDao(), HlcClock(nodeId = 1))
        store = RoomCsvStore(db, writer)
    }

    @After fun tearDown() = db.close()

    @Test fun preservesMeasurementsAndAssignsNewIdentityAndSyncMetadata() = runBlocking {
        store.insert(owner.id, listOf(bp.copy(memberId = owner.id)))
        val before = System.currentTimeMillis()
        store.insert(member.id, listOf(bp, glucose, weight))
        val after = System.currentTimeMillis()
        val millis = time.toEpochMilli()
        assertTrue(store.read(member.id, all, HealthDateWindow(0, millis)).isEmpty())
        assertEquals(setOf(bp, glucose, weight), store.read(member.id, all, HealthDateWindow(millis, millis + 1)).toSet())
        assertEquals(listOf(weight), store.read(member.id, setOf(CsvType.Weight)))
        assertEquals(1, store.read(owner.id, all).size)

        val b = db.bpDao().observeAll(member.id).first().single()
        val g = db.glucoseDao().observeAll(member.id).first().single()
        val w = db.weightDao().observeAll(member.id).first().single()
        assertEquals(3, listOf(b.id, g.id, w.id).map(UUID::fromString).toSet().size)
        assertTrue(listOf(b.createdAt, g.createdAt, w.createdAt, b.updatedAt, g.updatedAt, w.updatedAt)
            .all { it in before..after })
        val stamps = setOf(b.hlcUpdatedAt, g.hlcUpdatedAt, w.hlcUpdatedAt)
        assertEquals(3, stamps.size)
        assertTrue(stamps.all { it.length == Hlc.HEX_LEN && it != Hlc.ZERO.packed })
        assertTrue(listOf(b.hcRecordId, g.hcRecordId, w.hcRecordId).all { it == null })
    }

    @Test fun rejectsStaleSelectionAtomicallyUntilDuplicateIsAcknowledged() = runBlocking {
        assertTrue(store.read(member.id, all).isEmpty())
        store.insert(member.id, listOf(bp.copy(timestamp = time.plusSeconds(60))))
        val selected = listOf(weight, bp)
        val failure = runCatching { store.insert(member.id, selected) }.exceptionOrNull()
        assertTrue(failure is CsvPreviewStaleException)
        assertEquals(0, db.weightDao().count(member.id))
        assertEquals(1, db.bpDao().count(member.id))
        store.insert(member.id, selected, acknowledged = setOf(1))
        assertEquals(1, db.weightDao().count(member.id))
        assertEquals(2, db.bpDao().count(member.id))
    }

    @Test fun tombstonesAreExcludedAndArchivedOrMismatchedMembersCannotReceiveRows() = runBlocking {
        store.insert(member.id, listOf(bp))
        val id = db.bpDao().observeAll(member.id).first().single().id
        writer.delete(SyncEntityType.BP_READING, id)
        assertTrue(store.read(member.id, all).isEmpty())
        store.insert(member.id, listOf(bp))
        assertTrue(id != db.bpDao().observeAll(member.id).first().single().id)
        assertTrue(runCatching { store.insert(owner.id, listOf(weight)) }.isFailure)
        db.memberDao().archive(member.id, System.currentTimeMillis())
        assertTrue(runCatching { store.insert(member.id, listOf(weight)) }.isFailure)
        assertTrue(runCatching { store.read(member.id, all) }.isFailure)
        assertEquals(0, db.weightDao().count(member.id))
        assertEquals(0, db.weightDao().count(owner.id))
    }

    @Test fun aFailureDuringTheBatchRollsBackEarlierRows() = runBlocking {
        val failingWriter = object : LocalSyncWriter by writer {
            var stamps = 0
            override fun nextHlc(): String {
                check(++stamps < 2)
                return writer.nextHlc()
            }
        }
        val failing = RoomCsvStore(db, failingWriter)
        assertTrue(runCatching { failing.insert(member.id, listOf(bp, glucose)) }.isFailure)
        assertEquals(2, failingWriter.stamps)
        assertTrue(store.read(member.id, all).isEmpty())
    }
}
