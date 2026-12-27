package com.silverbp.android.coach.voice

import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthCategory.BloodPressure
import com.silverbp.android.chat.HealthCategory.Exercise
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.Source
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.SetLogEntity
import com.silverbp.android.core.db.StrengthSessionWithSets
import com.silverbp.android.core.db.StrengthWorkoutSessionEntity
import com.silverbp.android.core.db.TrainingCheckinEntity
import com.silverbp.android.core.db.TrainingFeedbackEntity
import com.silverbp.android.core.db.TrainingProfileEntity
import com.silverbp.android.core.db.TrainingTaskDetailEntity
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.evaluateWorkoutSafety
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceContextBuilderTest {
    private val owner = "owner-private"
    // Includes the spring clock change. The first local midnight is 05:00 UTC, today's is 04:00 UTC.
    private val clock = Clock.fixed(Instant.parse("2026-03-10T16:30:00Z"), ZoneId.of("America/New_York"))
    private val from = Instant.parse("2026-03-04T05:00:00Z")
    private val now = clock.instant()
    private val window = from.toEpochMilli()..now.toEpochMilli()
    private val all = HealthContextPolicy(true, HealthCategory.entries.toSet(), includeNotes = true, includeIdentifiers = true)
    private val reading = BpReading(
        systolic = 123, diastolic = 75, pulse = 61, timestamp = now, memberId = owner,
        note = "private reading", photoFilename = "private photo", hcRecordId = "local mirror",
    )
    private val cardio = ExerciseSession(
        kind = ActivityKind.Cycling, startedAt = from, endedAt = from.plusSeconds(1800),
        activeDurationMillis = 1_230_000, distanceMeters = 5678.9, hcRecordId = "local mirror",
        note = "private note", rawMetricsJson = "private OCR",
    ).toEntity()

    @Test fun noPermissionOrNoSelectionDoesNotEvenResolveTheOwner() = runTest {
        val builder = VoiceContextBuilder(VoiceReadQueries(currentOwner = { error("Unexpected lookup") }), clock)
        for ((policy, selected) in listOf(
            all.copy(includeHealthContext = false) to all.categories,
            all to emptySet(),
            all to all.categories - Exercise - BloodPressure,
            all.copy(categories = setOf(Exercise)) to setOf(BloodPressure),
            all.copy(categories = setOf(BloodPressure)) to setOf(Exercise),
        )) {
            val result = builder.build(owner, policy, selected)
            assertEquals("", result.summary)
            assertTrue(result.categories.isEmpty())
        }
    }

    @Test fun eachQueryRequiresBothCoachAuthorizationAndPerCallSelection() = runTest {
        val reads = mutableListOf<String>()
        val queries = VoiceReadQueries(
            currentOwner = { owner },
            readings = { id, range ->
                reads += "pressure"
                assertEquals(owner, id)
                assertEquals(window, range)
                listOf(reading.toEntity())
            },
            cardio = { range ->
                reads += "cardio"
                assertEquals(window, range)
                listOf(cardio)
            },
            strength = { range ->
                reads += "strength"
                assertEquals(window, range)
                emptyList()
            },
            tasks = { id, first, last ->
                reads += "tasks"
                assertEquals(owner, id)
                assertEquals(LocalDate.parse("2026-03-04"), first)
                assertEquals(LocalDate.parse("2026-03-10"), last)
                emptyList()
            },
        )
        val builder = VoiceContextBuilder(queries, clock)
        for (authorized in listOf(setOf(Exercise), setOf(BloodPressure), all.categories)) {
            for (selection in listOf(setOf(Exercise), setOf(BloodPressure), all.categories)) {
                reads.clear()
                val expected = authorized.intersect(selection).intersect(setOf(Exercise, BloodPressure))
                val result = builder.build(owner, all.copy(categories = authorized), selection)
                assertEquals(expected, result.categories)
                assertEquals(buildList {
                    if (Exercise in expected) addAll(listOf("cardio", "strength", "tasks"))
                    if (BloodPressure in expected) add("pressure")
                }, reads)
                val reviewed = listOfNotNull(
                    "近 7 天有氧運動 20.5 分鐘。".takeIf { Exercise in expected },
                    "近 7 天血壓共 1 筆，平均收縮壓 123、舒張壓 75 毫米汞柱。".takeIf { BloodPressure in expected },
                )
                assertEquals(reviewed.joinToString("\n"), result.summary)
                assertEquals("VoiceContext(redacted)", result.toString())
            }
        }
    }

    @Test fun bloodPressureOmitsFamilyImportsIncompleteInvalidAndOutOfWindowRecords() = runTest {
        val other = reading.copy(id = UUID.randomUUID(), systolic = 130, diastolic = 80, timestamp = from).toEntity()
        val rows = mutableListOf(
            reading.toEntity(), other.copy(source = Source.CameraGemma.raw),
            other.copy(memberId = "relative"), other.copy(source = Source.HealthkitImport.raw),
            other.copy(source = "health_connect"), other.copy(source = "unknown"),
            other.copy(measurementSessionId = "open"), other.copy(confidence = Double.NaN),
            other.copy(systolic = 60), other.copy(diastolic = 145), other.copy(pulse = 9),
            other.copy(timestamp = window.first - 1), other.copy(timestamp = window.last + 1),
        )
        val queries = VoiceReadQueries(currentOwner = { owner }, readings = { _, _ -> rows })
        val builder = VoiceContextBuilder(queries, clock)
        val context = builder.build(owner, all, setOf(BloodPressure))
        rows.clear()
        assertEquals("近 7 天血壓共 2 筆，平均收縮壓 126.5、舒張壓 77.5 毫米汞柱。", context.summary)
        assertNull(builder.build(owner, all, setOf(BloodPressure)).bloodPressure)
    }

    @Test fun workoutsUseOnlyActiveTimeEffectiveSetsAndEligibleTasks() = runTest {
        val strength = StrengthWorkoutSessionEntity(
            "workout", window.first, window.last, "private", null, window.first, window.first,
        )
        val set = SetLogEntity("id", "workout", "exercise", 1, 12, 17.5, true, notes = "private", createdAt = 0)
        val task = TrainingTaskDetailEntity("task", "week", "cardio", "2026-03-04", "completed", updatedAt = 0)
        val queries = VoiceReadQueries(
            currentOwner = { owner },
            cardio = {
                listOf(
                    cardio, cardio.copy(id = UUID.randomUUID().toString()),
                    cardio.copy(source = "health_connect", hcRecordId = null, id = UUID.randomUUID().toString()),
                    cardio.copy(source = "unknown", hcRecordId = null, id = UUID.randomUUID().toString()),
                    cardio.copy(startedAt = window.first - 1, hcRecordId = null, id = UUID.randomUUID().toString()),
                    cardio.copy(endedAt = window.last + 1, hcRecordId = null, id = UUID.randomUUID().toString()),
                    cardio.copy(activeDurationMillis = 2_000_000, hcRecordId = null, id = UUID.randomUUID().toString()),
                )
            },
            strength = {
                listOf(
                    StrengthSessionWithSets(strength, listOf(
                        set, set.copy(id = "2", isCompleted = false), set.copy(id = "3", skipped = true),
                        set.copy(id = "4", reps = 0),
                    )),
                    StrengthSessionWithSets(strength.copy(endedAt = window.last + 1), listOf(set)),
                    StrengthSessionWithSets(strength.copy(endedAt = window.first), listOf(set)),
                )
            },
            tasks = { _, _, _ ->
                listOf(
                    task, task, task.copy(taskId = "2", statusRaw = "planned"),
                    task.copy(taskId = "3", statusRaw = "planned", safetyReasonRaw = "hold:rest"),
                    task.copy(taskId = "4", effectiveDate = "2026-03-11"),
                    task.copy(taskId = "5", effectiveDate = "2026-03-03"),
                )
            },
        )
        val result = VoiceContextBuilder(queries, clock).build(owner, all, setOf(Exercise))
        assertEquals("近 7 天有氧運動 20.5 分鐘，有效重訓 1 組，到期訓練 2 次，已完成 1 次。", result.summary)
    }

    @Test fun unavailableDataIsOmittedInsteadOfInventingZeros() = runTest {
        val queries = VoiceReadQueries(
            currentOwner = { owner }, readings = { _, _ -> emptyList() }, cardio = { emptyList() },
            strength = { emptyList() }, tasks = { _, _, _ -> emptyList() },
        )
        val result = VoiceContextBuilder(queries, clock).build(owner, all, all.categories)
        assertEquals("", result.summary)
        assertTrue(result.categories.isEmpty())
    }

    @Test fun nonOwnerAndOwnerChangeDuringReadCannotProduceAnAttachment() = runTest {
        var selected: String? = null
        var reads = 0
        val queries = VoiceReadQueries(
            currentOwner = { selected },
            readings = { _, _ ->
                reads++
                selected = "relative"
                listOf(reading.toEntity())
            },
        )
        val builder = VoiceContextBuilder(queries, clock)
        for (member in listOf(null, "", "relative", owner)) {
            selected = member
            val result = runCatching { builder.build(owner, all, setOf(BloodPressure)) }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertEquals(if (member == owner) 1 else 0, reads)
        }
    }

    @Test fun memberResolutionNeverCreatesAnOwnerOrUsesAnAmbiguousProfile() {
        val me = MemberEntity(
            owner, "private", true, null, hasDiabetes = false, hasCKD = false,
            hasASCVD = false, guideline = "", colorIndex = 0, sortOrder = 0, createdAt = 0, updatedAt = 0,
        )
        val family = me.copy(id = "relative", isOwner = false)
        assertEquals(owner, selectedVoiceOwner(null, listOf(family, me)))
        assertEquals(owner, selectedVoiceOwner(owner, listOf(me)))
        assertEquals(owner, selectedVoiceOwner(family.id, listOf(me)))
        assertEquals(owner, selectedVoiceOwner(family.id, listOf(me, family.copy(archived = true))))
        assertNull(selectedVoiceOwner(family.id, listOf(me, family)))
        assertNull(selectedVoiceOwner(null, emptyList()))
        assertNull(selectedVoiceOwner(null, listOf(me.copy(archived = true))))
        assertNull(selectedVoiceOwner(null, listOf(me, family.copy(isOwner = true))))
    }

    @Test fun localSafetyRetainsEmergencyRestrictionPainAndPostWorkoutRules() {
        fun verdict(
            readiness: String = "ready",
            restrictions: String? = null,
            feedback: List<TrainingFeedbackEntity> = emptyList(),
            post: Set<String> = emptySet(),
        ) = evaluateWorkoutSafety(
            owner, now, TrainingCheckinEntity(owner, "2026-03-10", clock.zone.id, readiness),
            TrainingProfileEntity(owner, restrictionsRaw = restrictions), feedback, listOf(reading), post,
        )
        assertEquals(TrainingSafety.Allow, verdict())
        assertEquals(TrainingSafety.Emergency, verdict("emergency"))
        assertEquals(TrainingSafety.Restricted, verdict(restrictions = "private"))
        assertEquals(TrainingSafety.Recovery, verdict(feedback = listOf(TrainingFeedbackEntity("cardio", "w", painNotes = "private"))))
        assertEquals(TrainingSafety.LightRecovery, verdict("tired"))
        assertEquals(TrainingSafety.MeasureFirst, verdict(post = setOf(reading.id.toString())))
    }
}
