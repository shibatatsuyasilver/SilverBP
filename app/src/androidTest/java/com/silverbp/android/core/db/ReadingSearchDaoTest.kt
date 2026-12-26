package com.silverbp.android.core.db

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverbp.android.core.Arm
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseRepository
import com.silverbp.android.core.GlucoseUnit
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.Member
import com.silverbp.android.core.Posture
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightRepository
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.core.search.ReadingCriteria
import com.silverbp.android.core.search.ReadingSearchFilter
import com.silverbp.android.core.search.ValueRange
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.core.time.HealthDateWindow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Exercise Room's actual bindings and the repository's mapping from typed criteria. */
@RunWith(AndroidJUnit4::class)
class ReadingSearchDaoTest {
    private lateinit var db: SilverBpDatabase
    private lateinit var bp: BpRepository
    private lateinit var glucose: GlucoseRepository
    private lateinit var weight: WeightRepository

    private val members = List(3) { Member(isOwner = it == 0).toEntity() }
    private val member = members[1].id
    private val day = LocalDate.of(2026, 12, 26)
    private val zone = ZoneId.of("Asia/Taipei")
    private val window = HealthDateRange.Today.window(day, zone)
    private val start = Instant.ofEpochMilli(window.startInclusive)
    private val filter = ReadingSearchFilter(memberId = member, dateRange = HealthDateRange.Today)

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SilverBpDatabase::class.java)
            .build()
        members.forEach { db.memberDao().upsert(it) }
        val repo = MemberRepository(db.memberDao())
        bp = BpRepository(db.bpDao(), repo)
        glucose = GlucoseRepository(db.glucoseDao(), repo)
        weight = WeightRepository(db.weightDao(), repo)
    }

    @After fun tearDown() = db.close()

    private suspend fun insertAll(id: String, time: Instant, note: String) {
        db.bpDao().insert(
            BpReading(memberId = id, systolic = 120, diastolic = 80, timestamp = time, note = note).toEntity(),
        )
        db.glucoseDao().upsert(
            GlucoseReading(memberId = id, valueMgdl = 90.0, timestamp = time, note = note).toEntity(),
        )
        db.weightDao().upsert(
            WeightReading(memberId = id, valueKg = 60.0, timestamp = time, note = note).toEntity(),
        )
    }

    @Test fun allTypesScopeLiteralSearchByMemberAndHalfOpenLocalDay() = runBlocking {
        val end = Instant.ofEpochMilli(window.endExclusive)
        val literal = "頭暈 50%_A"
        insertAll(member, start.minusMillis(1), literal)
        insertAll(member, start, "早上 $literal")
        insertAll(member, start.plusSeconds(1), "頭暈 50XYZ")
        insertAll(member, end.minusMillis(1), "$literal 晚上")
        insertAll(member, end, literal)
        insertAll(members.first().id, start.plusSeconds(2), literal)

        suspend fun checkTimes(keyword: String, expected: List<Instant>) {
            val query = filter.copy(keyword = keyword)
            assertEquals(expected, bp.observeFiltered(query, window).first().map { it.timestamp })
            assertEquals(expected, glucose.observeFiltered(query, window).first().map { it.timestamp })
            assertEquals(expected, weight.observeFiltered(query, window).first().map { it.timestamp })
        }
        val matching = listOf(end.minusMillis(1), start)
        checkTimes(" 頭暈 50%_a ", matching)
        checkTimes("%", matching)
        checkTimes("_", matching)
        checkTimes("   ", listOf(end.minusMillis(1), start.plusSeconds(1), start))
        checkTimes("無符合", emptyList())
    }

    @Test fun bpIntersectsGroupsAndUnionsWithinAGroup() = runBlocking {
        val base = BpReading(
            memberId = member, timestamp = start, systolic = 120, diastolic = 75, pulse = 70,
            beforeMedication = false, irregularHeartbeat = true,
        )
        val second = base.copy(
            id = UUID.randomUUID(), timestamp = start.plusSeconds(1), posture = Posture.Standing,
            systolic = 130, diastolic = 85, pulse = 80,
        )
        db.bpDao().insert(base.toEntity())
        db.bpDao().insert(second.toEntity())
        listOf(
            base.copy(arm = Arm.Right), base.copy(posture = Posture.Supine),
            base.copy(beforeMedication = true), base.copy(irregularHeartbeat = false),
            base.copy(systolic = 119), base.copy(systolic = 131),
            base.copy(diastolic = 74), base.copy(diastolic = 86),
            base.copy(pulse = null), base.copy(pulse = 69), base.copy(pulse = 81),
        ).forEach { db.bpDao().insert(it.copy(id = UUID.randomUUID()).toEntity()) }

        val criteria = ReadingCriteria(
            arms = setOf(Arm.Left), postures = setOf(Posture.Sitting, Posture.Standing),
            beforeMedication = false, irregularHeartbeat = true,
            systolic = ValueRange(120.0, 130.0), diastolic = ValueRange(75.0, 85.0), pulse = ValueRange(70.0, 80.0),
        )
        val rows = bp.observeFiltered(filter.copy(criteria = criteria), window).first()
        assertEquals(listOf(second.id, base.id), rows.map { it.id })
        assertEquals(13, bp.observeFiltered(filter, window).first().size)
    }

    @Test fun glucoseContextAndConvertedInclusiveThresholds() = runBlocking {
        val low = GlucoseUnit.mmolToMgdl(5.0)
        val high = GlucoseUnit.mmolToMgdl(7.0)
        val base = GlucoseReading(
            memberId = member, timestamp = start, valueMgdl = low, measureContext = MeasureContext.AfterMeal,
        )
        listOf(
            base, base.copy(valueMgdl = high, timestamp = start.plusSeconds(1)),
            base.copy(valueMgdl = low - 0.1), base.copy(valueMgdl = high + 0.1),
            base.copy(measureContext = MeasureContext.BeforeMeal),
        ).forEach { db.glucoseDao().upsert(it.copy(id = UUID.randomUUID()).toEntity()) }
        val criteria = ReadingCriteria(
            glucoseContexts = setOf(MeasureContext.AfterMeal),
            glucoseMgdl = ValueRange(low, high),
        )
        val rows = glucose.observeFiltered(filter.copy(criteria = criteria), window).first()
        assertEquals(listOf(high, low), rows.map { it.valueMgdl })
    }

    @Test fun weightUsesCanonicalKgAndOptionalBounds() = runBlocking {
        val kg = WeightUnit.lbToKg(145.0)
        listOf(kg - 0.1, kg, kg + 0.1).forEachIndexed { i, value ->
            db.weightDao().upsert(
                WeightReading(
                    memberId = member, timestamp = start.plusSeconds(i.toLong()), valueKg = value,
                ).toEntity(),
            )
        }
        suspend fun results(range: ValueRange) = weight.observeFiltered(
            filter.copy(criteria = ReadingCriteria(weightKg = range)), window,
        ).first().map { it.valueKg }
        assertEquals(listOf(kg), results(ValueRange(kg, kg)))
        assertEquals(listOf(kg, kg - 0.1), results(ValueRange(null, kg)))
        assertEquals(listOf(kg + 0.1, kg), results(ValueRange(kg, null)))
    }

    @Test fun dateAndKeywordSearchAcrossTenThousandReadings() = runBlocking {
        // 1,112 days x 3 members x 3 types. Device timings are measured separately.
        db.withTransaction {
            repeat(1_112) { offset ->
                val time = day.minusDays(offset.toLong()).atStartOfDay(zone).toInstant()
                val note = if (offset % 10 == 0) "頭暈" else ""
                members.forEach { insertAll(it.id, time, note) }
            }
        }
        val period = HealthDateRange.Last30
        val recent = filter.copy(dateRange = period)
        val range = period.window(day, zone)
        assertEquals(30, bp.observeFiltered(recent, range).first().size)
        assertEquals(30, glucose.observeFiltered(recent, range).first().size)
        assertEquals(30, weight.observeFiltered(recent, range).first().size)
        val search = recent.copy(keyword = "頭暈")
        assertEquals(3, bp.observeFiltered(search, range).first().size)
        assertEquals(3, glucose.observeFiltered(search, range).first().size)
        assertEquals(3, weight.observeFiltered(search, range).first().size)
        val all = search.copy(dateRange = HealthDateRange.All)
        assertEquals(112, bp.observeFiltered(all, HealthDateWindow.All).first().size)
    }
}
