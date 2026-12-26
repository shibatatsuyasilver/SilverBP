package com.silverbp.android.ui.chat

import com.silverbp.android.R
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.coach.CoachRepository
import com.silverbp.android.coach.FakeMedicationRevisionDao
import com.silverbp.android.coach.MedicationProgress
import com.silverbp.android.coach.MedicationRepositoryTest.FakeMedicationDao
import com.silverbp.android.coach.MedicationRepositoryTest.FakeScheduleDao
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.MeasureContext
import com.silverbp.android.core.WeightReading
import com.silverbp.android.core.WeightUnit
import com.silverbp.android.core.db.DietCheckEntity
import com.silverbp.android.core.db.MedicationChange
import com.silverbp.android.core.db.MedicationDoseEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationRevisionEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.MedicationStatus
import com.silverbp.android.core.db.SleepLogEntity
import com.silverbp.android.exercise.ActivityKind
import com.silverbp.android.exercise.ExerciseSession
import com.silverbp.android.nutrition.FoodLog
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.sync.MedicationDoseSyncMapperTest.FakeDoseDao
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

// Exercise the actual translated templates on the JVM without Android Resources.
internal fun recordTestStrings(folder: String = "values"): (Int) -> String {
    val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    val labels = mutableMapOf<Int, String>()
    for (file in listOf("f06_records.xml", "strings.xml", "strings_i18n_pdf.xml")) {
        val nodes = parser.parse(File("src/main/res/$folder/$file")).getElementsByTagName("string")
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            val name = node.attributes.getNamedItem("name").nodeValue
            if (name.startsWith("f06_records_") || name.startsWith("exercise_kind_") ||
                name.startsWith("pdf_chart_cat_")
            ) {
                labels[R.string::class.java.getField(name).getInt(null)] = node.textContent
            }
        }
    }
    return labels::getValue
}

class RecordsContextBuilderTest {
    private val now = Instant.parse("2026-01-11T04:00:00Z")
    private val clock = Clock.fixed(now, ZoneId.of("Asia/Taipei"))
    private val all = HealthContextPolicy(true, HealthCategory.entries.toSet())
    private val backend = RecognitionBackend.Cloud
    private val owner = "private-owner-id"
    private val reads = mutableSetOf<HealthCategory>()
    private val savedLocale = Locale.getDefault()

    @Before fun useEnglish() = Locale.setDefault(Locale.US)
    @After fun restoreLocale() = Locale.setDefault(savedLocale)

    private val records = OwnerRecordQueries(
        ownerId = { owner },
        nickname = { "PrivateNick" },
        displayName = { "PrivateName" },
        bp = { member, _, _ ->
            assertEquals(owner, member)
            reads += HealthCategory.BloodPressure
            listOf(
                BpReading(systolic = 127, diastolic = 83, pulse = 73, timestamp = now,
                    note = "note-bp PrivateNick\nPrivateName", photoFilename = "hidden-photo"),
            )
        },
        glucose = { member, _, _ ->
            assertEquals(owner, member)
            reads += HealthCategory.Glucose
            listOf(
                GlucoseReading(valueMgdl = 109.0, timestamp = now, note = "note-glucose"),
                GlucoseReading(valueMgdl = 65.0, timestamp = now.minusSeconds(60),
                    measureContext = MeasureContext.AfterMeal, note = "hidden-old-note"),
            )
        },
        weight = { member, _, _ ->
            assertEquals(owner, member)
            reads += HealthCategory.Weight
            listOf(
                WeightReading(valueKg = 64.5, displayUnit = WeightUnit.Lb, timestamp = now, note = "note-weight"),
                WeightReading(valueKg = 63.5, timestamp = now.minusSeconds(60)),
            )
        },
        exercise = { _, _ ->
            reads += HealthCategory.Exercise
            listOf(ExerciseSession(kind = ActivityKind.Cycling, startedAt = now.minusSeconds(1800),
                endedAt = now, activeDurationMillis = 1_800_000, distanceMeters = 1234.0,
                stepCount = 345, averagePaceSecPerKm = 420.0, rawMetricsJson = "hidden-ocr", note = "note-exercise"))
        },
        sleep = { _, _ ->
            reads += HealthCategory.Sleep
            listOf(SleepLogEntity(0, 390, "hidden-source", 0))
        },
        diet = { _, _ ->
            reads += HealthCategory.Diet
            listOf(DietCheckEntity(0, "high", 2, "hidden-source", 0))
        },
        meals = { _, _ ->
            reads += HealthCategory.Diet
            listOf(FoodLog(note = "note-meal", description = "hidden-text", barcode = "hidden-barcode"))
        },
        medication = { member, _, _ ->
            assertEquals(owner, member)
            reads += HealthCategory.Medication
            MedicationProgress(2, 5)
        },
    )

    @Test fun eachCategoryControlsItsQueriesAndExactlyItsSection() = runTest {
        val builder = RecordsContextBuilder(records, recordTestStrings(), clock)
        val markers = mapOf(
            HealthCategory.BloodPressure to "127/83",
            HealthCategory.Glucose to "109.0 mg/dL",
            HealthCategory.Weight to "64.5 kg",
            HealthCategory.Exercise to "Cycling",
            HealthCategory.Sleep to "6.5 hours",
            HealthCategory.Diet to "high=1",
            HealthCategory.Medication to "2 of 5 scheduled",
        )
        for (category in HealthCategory.entries) {
            for (selection in listOf(setOf(category), all.categories - category)) {
                reads.clear()
                val preview = builder.build(all.copy(categories = selection), backend)
                assertEquals(selection, reads)
                assertEquals(selection.toList(), preview.sections.map { it.category })
                assertEquals(preview.sections.joinToString("\n\n") { it.text }, preview.renderedText)
                for ((kind, marker) in markers) {
                    assertEquals(kind.name, kind in selection, marker in preview.renderedText)
                }
            }
        }
    }

    @Test fun disabledOrNoCategoriesNeverReadsRecordsOrIdentifiers() = runTest {
        val unused = OwnerRecordQueries(ownerId = { error("Unexpected owner lookup") })
        val builder = RecordsContextBuilder(unused, { error("Unexpected resource lookup") }, clock)
        val sensitive = all.copy(includeIdentifiers = true, includeNotes = true)
        for (policy in listOf(sensitive.copy(includeHealthContext = false), sensitive.copy(categories = emptySet()))) {
            val preview = builder.build(policy, backend)
            assertTrue(preview.isCloud)
            assertNull(preview.identifier)
            assertTrue(preview.sections.isEmpty())
            assertEquals("", preview.renderedText)
        }
    }

    @Test fun allCategoriesAreSafeByDefaultAndReportTheirCounts() = runTest {
        val preview = RecordsContextBuilder(records, recordTestStrings(), clock).build(all, RecognitionBackend.AICore)
        assertFalse(preview.isCloud)
        assertEquals(listOf(1, 2, 2, 1, 1, 2, 5), preview.sections.map { it.count })
        assertNull(preview.identifier)
        val text = preview.renderedText
        assertTrue("pulse 73" in text)
        assertTrue("7-day average 64.0 kg" in text)
        assertTrue("7.0 min/km, 345 steps" in text)
        assertTrue("30 min" in text)
        assertTrue("Low glucose event count 1" in text)
        for (excluded in listOf("Private", "note-", "hidden-", owner, "badges", "plan", "Personalization")) {
            assertFalse(excluded, excluded in text)
        }
    }

    @Test fun notesAreLatestOnlyAndIdentifiersRequireIndependentConsent() = runTest {
        val builder = RecordsContextBuilder(records, recordTestStrings(), clock)
        val notesOnly = builder.build(all.copy(includeNotes = true), backend)
        assertFalse("Private" in notesOnly.renderedText)
        assertFalse("hidden-" in notesOnly.renderedText)
        for (note in listOf("note-bp", "note-glucose", "note-weight", "note-exercise", "note-meal")) {
            assertTrue(note in notesOnly.renderedText)
        }
        val restricted = all.copy(categories = setOf(HealthCategory.Weight), includeNotes = true)
        val weightOnly = builder.build(restricted, backend)
        assertTrue("note-weight" in weightOnly.renderedText)
        assertFalse("note-bp" in weightOnly.renderedText)

        val nicknameOnly = builder.build(all.copy(includeIdentifiers = true), backend)
        assertTrue("PrivateNick" in nicknameOnly.identifier.orEmpty())
        assertFalse("PrivateName" in nicknameOnly.renderedText)
        assertFalse("note-" in nicknameOnly.renderedText)
        assertEquals(
            listOf(nicknameOnly.identifier).plus(nicknameOnly.sections.map { it.text }).joinToString("\n\n"),
            nicknameOnly.renderedText,
        )
    }

    @Test fun traditionalChinesePreviewFormatsTheSameData() = runTest {
        Locale.setDefault(Locale.TAIWAN)
        val policy = all.copy(includeIdentifiers = true, includeNotes = true)
        val text = RecordsContextBuilder(records, recordTestStrings("values-zh-rTW"), clock).build(policy, backend).renderedText
        for (value in listOf(
            "偏好的稱呼「PrivateNick」", "最新血壓", "脈搏 73", "血糖", "體重", "64.5 公斤", "備註「note-weight」",
            "運動", "騎車", "345 步", "睡眠", "飲食", "服藥", "完成率 40%",
        )) {
            assertTrue(value, value in text)
        }
    }

    @Test fun noScheduledDoseDoesNotClaimZeroAdherence() = runTest {
        val empty = OwnerRecordQueries(ownerId = { owner }, medication = { _, _, _ -> MedicationProgress(0, 0) })
        val policy = all.copy(categories = setOf(HealthCategory.Medication))
        val preview = RecordsContextBuilder(empty, recordTestStrings(), clock).build(policy, backend)
        assertEquals(0, preview.sections.single().count)
        assertFalse("%" in preview.renderedText)
    }

    @Test fun medicationPreviewUsesOnlyRevisionValidDosesAndOmitsPrescriptionFreeText() = runTest {
        val medications = FakeMedicationDao()
        val schedules = FakeScheduleDao(medications)
        val doses = FakeDoseDao()
        val revisions = FakeMedicationRevisionDao(medications, schedules, doses)
        val first = now.atZone(clock.zone).toLocalDate().minusDays(6)
        fun at(day: Long) = first.plusDays(day).atStartOfDay(clock.zone).toInstant().toEpochMilli()
        val med = MedicationEntity("m", "hidden-name", "hidden-dose", memberId = owner, discontinuedAt = at(2))
        medications.upsert(med)
        val slot = MedicationScheduleEntity("s", med.id, 127, 8, 0, enabled = true)
        val start = MedicationRevisionEntity(
            "start", med.id, med.name, med.dose, med.kind, MedicationRevisionEntity.encodeSchedules(listOf(slot)),
            at(0), null, MedicationStatus.ACTIVE, MedicationChange.START, "hidden-reason", at(0), at(0),
        )
        revisions.insert(start)
        revisions.insert(start.copy(id = "stop", status = MedicationStatus.DISCONTINUED,
            changeType = MedicationChange.DISCONTINUE, discontinuedAt = at(2), effectiveAt = at(2), recordedAt = at(2)))
        val taken = MedicationDoseEntity("d", at(1), med.id, 8, scheduleId = slot.id, taken = true, updatedAt = at(1))
        doses.upsert(taken)
        doses.upsert(taken.copy(id = "stale", dayStart = at(3)))
        doses.upsert(taken.copy(id = "foreign", dayStart = at(0), medicationId = "other"))
        val repo = CoachRepository(unusedDao(), unusedDao(), unusedDao(), doses, schedules, medications, revisions = revisions)
        val queries = OwnerRecordQueries(ownerId = { owner }, medication = repo::medicationProgress)
        val policy = all.copy(categories = setOf(HealthCategory.Medication), includeNotes = true)
        val preview = RecordsContextBuilder(queries, recordTestStrings(), clock).build(policy, backend)
        assertEquals(2, preview.sections.single().count)
        assertTrue("1 of 2 scheduled" in preview.renderedText)
        assertTrue("50%" in preview.renderedText)
        assertFalse("hidden-" in preview.renderedText)
    }

    private inline fun <reified T> unusedDao(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("Unexpected DAO call ${method.name}")
        } as T
}
