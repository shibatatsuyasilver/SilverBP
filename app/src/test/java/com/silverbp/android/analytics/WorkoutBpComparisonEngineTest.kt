package com.silverbp.android.analytics

import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.BpWorkoutAssociationEntity
import com.silverbp.android.core.time.HealthDateRange
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.strength.StrengthWorkoutSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class WorkoutBpComparisonEngineTest {
    private val start = Instant.parse("2026-12-28T16:00:00Z") // Taipei midnight
    private fun at(minutes: Long) = start.plusSeconds(minutes * 60)
    private val walk = WorkoutBpSession("walk", "cardio", ActivityKind.Walking, start, at(40))
    private val BpReading.key get() = id.toString()
    private fun bp(minute: Long, sys: Int = 120, dia: Int = 80, pulse: Int? = 60) =
        BpReading(memberId = "self", timestamp = at(minute), systolic = sys, diastolic = dia, pulse = pulse)

    private fun BpReading.inGroup(id: String, sequence: Int) = copy(
        measurementSessionId = id, measurementSequence = sequence,
        sessionTargetCount = 2, sessionIntervalSeconds = 60,
    )

    private fun link(row: BpReading, role: String, workout: WorkoutBpSession = walk) =
        BpWorkoutAssociationEntity(
            id = "${workout.id}-$role-${row.key}",
            bpReadingId = row.key,
            sessionId = workout.id,
            sessionType = workout.sessionType,
            contextType = role,
            createdAt = 1L,
        )

    @Test fun windowsIncludeBothBoundariesAndExcludeMidWorkoutAndOutlyingRows() {
        val first = bp(-120)
        val before = bp(0)
        val after = bp(40)
        val last = bp(160)
        val excluded = listOf(
            bp(-121).copy(timestamp = at(-120).minusMillis(1)),
            bp(1).copy(timestamp = start.plusMillis(1)),
            bp(30),
            bp(39).copy(timestamp = at(40).minusMillis(1)),
            bp(161).copy(timestamp = at(160).plusMillis(1)),
        )
        val engine = WorkoutBpComparisonEngine("self", excluded + listOf(first, last, after, before))
        val expectedPre = listOf(before.key, first.key)
        assertEquals(expectedPre, engine.preCandidates(start).map { it.bpReadingId })
        assertEquals(expectedPre, engine.candidates(walk, "pre").map { it.bpReadingId })
        assertEquals(listOf(after.key, last.key), engine.candidates(walk, "post").map { it.bpReadingId })
        assertEquals(WorkoutBpStatus.Complete, engine.resolve(walk, before.key, after.key).status)
        assertEquals(WorkoutBpStatus.Complete, engine.resolve(walk, first.key, last.key).status)
        excluded.forEach {
            assertFalse(engine.canSet(walk, "pre", it.key))
            assertFalse(engine.canSet(walk, "post", it.key))
        }
        assertFalse(engine.canSet(walk, "during", after.key))
        assertFalse(engine.canSet(walk.copy(endedAt = at(-1)), "pre", before.key))
    }

    @Test fun invalidHistoricalPostCanBeUnlinkedOrReplacedButCannotCompleteAPair() {
        val before = bp(-5)
        val during = bp(39)
        val after = bp(41)
        val engine = WorkoutBpComparisonEngine("self", listOf(before, during, after), listOf(link(during, "post")))
        assertTrue(engine.hasAssociation(walk, "post"))
        assertEquals(WorkoutBpStatus.Unpaired, engine.compare(walk).status)
        assertTrue(engine.canSet(walk, "post", after.key))
        assertFalse(engine.canSet(walk, "pre", before.key))
        assertTrue(engine.candidates(walk, "pre").isEmpty())
        assertEquals(0, engine.analyze(listOf(walk)).totals.postOnlyCount)
    }

    @Test fun danglingOppositeLinkRequiresRepairBeforeAddingAPair() {
        val missing = bp(-3)
        val before = bp(-1)
        val after = bp(43)
        val engine = WorkoutBpComparisonEngine("self", listOf(before, after), listOf(link(missing, "pre")))
        assertEquals(WorkoutBpStatus.Unpaired, engine.compare(walk).status)
        assertTrue(engine.hasAssociation(walk, "pre"))
        assertTrue(engine.canSet(walk, "pre", before.key))
        assertEquals(before.key, engine.candidates(walk, "pre").single().bpReadingId)
        assertFalse(engine.canSet(walk, "post", after.key))
        assertTrue(engine.candidates(walk, "post").isEmpty())
        assertTrue(engine.candidates(walk, "post", missing.key).isEmpty())
    }

    @Test fun ownerIsCheckedForGateManualEditsAndRestoredAssociations() {
        val before = bp(-5).copy(memberId = "relative")
        val after = bp(50).copy(memberId = "")
        val rows = listOf(before, after)
        val engine = WorkoutBpComparisonEngine("self", rows, listOf(link(before, "pre"), link(after, "post")))
        assertTrue(engine.preCandidates(start).isEmpty())
        assertTrue(engine.candidates(walk, "post").isEmpty())
        assertFalse(engine.canSet(walk, "pre", before.key))
        assertEquals(WorkoutBpStatus.Unpaired, engine.compare(walk).status)
        assertTrue(WorkoutBpComparisonEngine("", rows).candidates(walk, "post").isEmpty())
    }

    @Test fun sameReadingAndEvenDistinctRowsWithEqualTimestampsCannotCompleteAPair() {
        val instant = walk.copy(endedAt = start, durationMillis = 0)
        val first = bp(0)
        val simultaneous = bp(0)
        val later = bp(0).copy(timestamp = start.plusMillis(1))
        val rows = listOf(first, simultaneous, later)
        val engine = WorkoutBpComparisonEngine("self", rows)
        assertEquals(WorkoutBpStatus.PreOnly, engine.resolve(instant, first.key, first.key).status)
        assertEquals(WorkoutBpStatus.PreOnly, engine.resolve(instant, first.key, simultaneous.key).status)
        assertEquals(listOf(later.key), engine.candidates(instant, "post", first.key).map { it.bpReadingId })
        val saved = WorkoutBpComparisonEngine("self", rows, listOf(link(first, "pre", instant)))
        assertFalse(saved.canSet(instant, "post", first.key))
        assertFalse(saved.canSet(instant, "post", simultaneous.key))
        assertTrue(saved.canSet(instant, "post", later.key))
    }

    @Test fun averagesUseF03RoundingWhileOffsetsAndIdsKeepTheActualLinkedRow() {
        val a = bp(-15, 125, 81, 61).inGroup("before", 1)
        val b = bp(-14, 122, 80, 62).inGroup("before", 2)
        val c = bp(51, 117, 81, null).inGroup("after", 1)
        val d = bp(52, 119, 85, 70).inGroup("after", 2)
        val relative = bp(-10, 160).inGroup("before", 1).copy(memberId = "relative")
        val rows = listOf(d, b, relative, c, a)
        val engine = WorkoutBpComparisonEngine("self", rows)
        assertEquals(b.key, engine.candidates(walk, "pre").single().bpReadingId)
        assertEquals(c.key, engine.candidates(walk, "post").single().bpReadingId)
        val saved = WorkoutBpComparisonEngine("self", rows, listOf(link(a, "pre"), link(d, "post")))
        val result = saved.compare(walk)
        assertEquals(WorkoutBpValue(a.key, at(-15), 124, 81, 62, 2, "before", at(-15), at(-14)), result.pre)
        assertEquals(WorkoutBpValue(d.key, at(52), 118, 83, 70, 2, "after", at(51), at(52)), result.post)
        assertEquals(result.pre, saved.candidates(walk, "pre").single())
        assertEquals(result.post, saved.candidates(walk, "post").single())
        assertEquals(15L, result.preOffsetMinutes)
        assertEquals(12L, result.postOffsetMinutes)
        assertEquals(67L, result.spanMinutes)
        assertEquals(-6, result.deltaSystolic)
        assertEquals(2, result.deltaDiastolic)
        assertEquals(8, result.deltaPulse)
    }

    @Test fun groupsSpanningBothRolesOrCrossingAWindowAreNeverSplit() {
        val before = bp(-1).inGroup("split", 1)
        val after = bp(41).inGroup("split", 2)
        val rows = listOf(
            before, after,
            bp(-121).inGroup("early", 1), bp(-120).inGroup("early", 2),
            bp(39).inGroup("during", 1), bp(40).inGroup("during", 2),
            bp(160).inGroup("late", 1), bp(161).inGroup("late", 2),
            bp(42).inGroup("broken", 1), bp(43).inGroup("broken", 1),
        )
        val engine = WorkoutBpComparisonEngine("self", rows)
        assertTrue(engine.preCandidates(start).isEmpty())
        assertTrue(engine.candidates(walk, "post").isEmpty())
        assertEquals(WorkoutBpStatus.Unpaired, engine.resolve(walk, before.key, after.key).status)
    }

    @Test fun linkedGroupIsReservedAcrossWorkoutsAndRolesUntilExplicitUnlink() {
        val a = bp(41).inGroup("after", 1)
        val b = bp(42).inGroup("after", 2)
        val strength = WorkoutBpSession("lift", "strength", null, at(60), at(90))
        val rows = listOf(a, b)
        val engine = WorkoutBpComparisonEngine("self", rows, listOf(link(a, "post")))
        assertTrue(engine.canSet(walk, "post", b.key))
        assertFalse(engine.canSet(strength, "pre", a.key))
        assertFalse(engine.canSet(strength, "pre", b.key))
        assertTrue(engine.candidates(strength, "pre").isEmpty())
        assertTrue(engine.preCandidates(strength.startedAt).isEmpty())
        val conflict = WorkoutBpComparisonEngine("self", rows, listOf(link(a, "post"), link(b, "pre", strength)))
        assertEquals(2, conflict.analyze(listOf(walk, strength)).totals.unpairedCount)
        assertTrue(WorkoutBpComparisonEngine("self", rows).canSet(strength, "pre", b.key))
    }

    @Test fun replacingAnInvalidDuplicateRoleReleasesOnlyThatReservation() {
        val a = bp(-3).inGroup("before", 1)
        val b = bp(-2).inGroup("before", 2)
        val after = bp(45)
        val engine = WorkoutBpComparisonEngine(
            "self", listOf(a, b, after), listOf(link(a, "pre"), link(b, "post")),
        )
        assertEquals(WorkoutBpStatus.Unpaired, engine.compare(walk).status)
        assertFalse(engine.canSet(walk, "post", a.key))
        assertTrue(engine.canSet(walk, "post", after.key))
        assertEquals(after.key, engine.candidates(walk, "post").single().bpReadingId)
        assertTrue(engine.candidates(walk, "pre").isEmpty())
    }

    @Test fun duplicateLegacySlotsResolveOnceRegardlessOfInputOrder() {
        val first = bp(55)
        val updated = bp(45)
        val rows = listOf(first, updated)
        val links = listOf(
            link(first, "post").copy(createdAt = 3L),
            link(updated, "post").copy(hlcUpdatedAt = "00000000000000000000000000000001"),
        )
        for (order in listOf(links, links.reversed())) {
            val engine = WorkoutBpComparisonEngine("self", rows, order)
            assertEquals(updated.key, engine.compare(walk).post?.bpReadingId)
            assertEquals(1, engine.analyze(listOf(walk)).totals.postOnlyCount)
        }
    }

    @Test fun zeroAndNegativeDifferencesAreDistinctFromMissingPulse() {
        val pre = bp(-5)
        val post = bp(40, 120, 77, 55)
        val noPulse = bp(41, 125, 80, null)
        val engine = WorkoutBpComparisonEngine("self", listOf(pre, post, noPulse))
        val first = engine.resolve(walk, pre.key, post.key)
        assertEquals(0, first.deltaSystolic)
        assertEquals(-3, first.deltaDiastolic)
        assertEquals(-5, first.deltaPulse)
        val second = engine.resolve(walk, pre.key, noPulse.key)
        assertEquals(5, second.deltaSystolic)
        assertEquals(0, second.deltaDiastolic)
        assertNull(second.deltaPulse)
        assertNull(engine.resolve(walk, null, post.key).spanMinutes)
        assertNull(engine.resolve(walk, pre.key, null).deltaSystolic)
    }

    @Test fun onlyCompletePairsContributeToMeansRangesAndTrend() {
        val lift = WorkoutBpSession("lift", "strength", null, at(100), at(120))
        val preOnly = walk.copy(id = "pre")
        val postOnly = lift.copy(id = "post")
        val none = walk.copy(id = "none")
        val workouts = listOf(none, walk, postOnly, lift, preOnly)
        val a = bp(-5, 120, 80)
        val b = bp(55, 130, 76)
        val c = bp(90, 125, 83)
        val d = bp(140, 112, 90)
        val e = bp(-30, 150, 100)
        val f = bp(121, 150, 100)
        val engine = WorkoutBpComparisonEngine(
            "self", listOf(a, b, c, d, e, f),
            listOf(
                link(a, "pre"), link(b, "post"), link(c, "pre", lift), link(d, "post", lift),
                link(e, "pre", preOnly), link(f, "post", postOnly),
            ),
        )
        val result = engine.analyze(workouts)
        assertEquals(WorkoutBpStats(
            5, 2, 1, 1, 122.5, 81.5, 121.0, 83.0, -1.5, 1.5,
            -13, 10, -4, 7, 7.5, 17.5,
        ), result.totals)
        assertEquals(1, result.totals.unpairedCount)
        assertEquals(listOf(walk, lift), result.trend.map { it.workout })
        assertEquals(3, result.byKind.getValue("walking").totalCount)
        assertEquals(10.0, result.byKind.getValue("walking").averageDeltaSystolic)
        assertEquals(90.0, result.byKind.getValue("strength").averagePostDiastolic)
        assertEquals(result.byKind.getValue("strength"), engine.analyze(workouts, kindRaw = "strength").totals)
        val partial = engine.analyze(listOf(preOnly, postOnly))
        assertTrue(partial.trend.isEmpty())
        assertNull(partial.totals.averagePreSystolic)
        assertNull(partial.totals.minDeltaDiastolic)
        assertNull(partial.totals.averagePostOffsetMinutes)
    }

    @Test fun filtersUseLocalWorkoutStartAndPreserveCardioActiveDuration() {
        val today = LocalDate.of(2026, 12, 29)
        val window = HealthDateRange.Today.window(today, ZoneId.of("Asia/Taipei"))
        val run = ExerciseSession(
            kind = ActivityKind.Running, startedAt = start, endedAt = at(40),
            activeDurationMillis = 1_000L, distanceMeters = 0.0,
        ).toBpSession()
        assertEquals(1_000L, run.durationMillis)
        val lift = StrengthWorkoutSession("lift", at(1439).toEpochMilli(), at(1450).toEpochMilli()).toBpSession()
        assertEquals(660_000L, lift.durationMillis)
        val yesterday = walk.copy(id = "yesterday", startedAt = start.minusMillis(1))
        val tomorrow = lift.copy(id = "tomorrow", startedAt = at(1440))
        val workouts = listOf(run, yesterday, lift, tomorrow)
        val engine = WorkoutBpComparisonEngine("self", emptyList())
        assertEquals(listOf(lift, run), engine.analyze(workouts, window).comparisons.map { it.workout })
        assertEquals(run, engine.analyze(workouts, window, "running").comparisons.single().workout)
        val empty = engine.analyze(workouts, window, "walking")
        assertTrue(empty.byKind.isEmpty())
        assertTrue(empty.comparisons.isEmpty())
        assertEquals(0, empty.totals.totalCount)
        assertNull(empty.totals.averageDeltaSystolic)
    }
}
