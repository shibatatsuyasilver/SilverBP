package com.silverbp.android.coach

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextSection
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.db.BpDao
import com.silverbp.android.core.db.BpReadingEntity
import com.silverbp.android.core.db.MemberDao
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.training.TrainingSafetyPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class TodayExerciseTaskGeneratorTest {

    private val previousLocale: Locale = Locale.getDefault()

    @Before fun setUp() {
        // System prompts in CoachPrompts switch on Locale.getDefault();
        // pin to zh-TW for the existing assertions and override per-test for English.
        Locale.setDefault(Locale.TAIWAN)
    }

    @After fun tearDown() {
        Locale.setDefault(previousLocale)
    }

    private val baseTask = CoachTask(
        id = "task-1",
        planId = "plan-1",
        dayOffset = 0,
        module = LifestyleModule.Exercise,
        title = "散步 18 分鐘",
        targetValue = 18.0,
        targetUnit = "min",
        intensity = TaskIntensity.Moderate,
        safetyHold = false,
    )

    private val settings = UserSettings(
        coachHealthPolicy = HealthContextPolicy(
            includeHealthContext = true,
            categories = HealthCategory.entries.toSet(),
            reviewBeforeSend = false,
        ),
    )

    private fun generator(
        chatFactory: () -> ChatRecognizer,
        userSettings: UserSettings = settings,
        bp: BpRepository? = null,
        clock: Clock = Clock.systemUTC(),
        measureHint: () -> String = { error("Unexpected BP hint") },
    ) = TodayExerciseTaskGenerator(
        narrator = CoachNarrator(
            safety = { TrainingSafety.Allow },
            recordsBuilder = { policy, backend ->
                HealthContextPreview(
                    policy, backend,
                    policy.enabledCategories.map { HealthContextSection(it, 1, it.raw) },
                    userSettings.userNickname,
                )
            },
            settings = flowOf(userSettings),
            recognizer = { _, _ -> chatFactory() },
            label = { _, args -> "Walk ${args.first()} min" },
        ),
        safety = {
            if (bp == null) TrainingSafety.Allow else {
                val now = clock.instant()
                val recent = bp.observeRange(bp.ownerId(), now.minusSeconds(7 * 86400), now).first()
                TrainingSafetyPolicy.evaluate(recent, now)
            }
        },
        measureHint = measureHint,
    )

    @Test
    fun `safetyHold short-circuits the LLM and returns deterministic title`() = runTest {
        val gen = generator(
            chatFactory = { error("chat should not be invoked for safety-hold task") },
        )
        val result = gen.generate(baseTask.copy(safetyHold = true))
        assertEquals(baseTask.title, result.title)
        assertNull(result.subtitle)
        assertFalse(result.isLlmGenerated)
    }

    @Test
    fun `valid JSON yields parsed title and subtitle`() = runTest {
        val gen = generator(
            chatFactory = { fakeRecognizer("""{"title":"今天先 18 分鐘暖身","subtitle":"從家門口開始"}""") },
        )
        val result = gen.generate(baseTask)
        assertEquals("今天先 18 分鐘暖身", result.title)
        assertEquals("從家門口開始", result.subtitle)
        assertTrue(result.isLlmGenerated)
    }

    @Test
    fun `markdown fence around JSON is stripped`() = runTest {
        val gen = generator(
            chatFactory = {
                fakeRecognizer("```json\n{\"title\":\"動起來\",\"subtitle\":\"\"}\n```")
            },
        )
        val result = gen.generate(baseTask)
        assertEquals("動起來", result.title)
        // Empty subtitle string should be normalised to null.
        assertNull(result.subtitle)
        assertTrue(result.isLlmGenerated)
    }

    @Test
    fun `malformed JSON falls back to deterministic title`() = runTest {
        val gen = generator(
            chatFactory = { fakeRecognizer("definitely not json") },
        )
        val result = gen.generate(baseTask)
        assertEquals(baseTask.title, result.title)
        assertFalse(result.isLlmGenerated)
    }

    @Test
    fun `empty title falls back to deterministic title`() = runTest {
        val gen = generator(
            chatFactory = { fakeRecognizer("""{"title":"   ","subtitle":"x"}""") },
        )
        val result = gen.generate(baseTask)
        assertEquals(baseTask.title, result.title)
        assertFalse(result.isLlmGenerated)
    }

    @Test
    fun `recognizer not ready falls back to deterministic title`() = runTest {
        val gen = generator(
            chatFactory = { fakeRecognizer("ignored", ready = false) },
        )
        val result = gen.generate(baseTask)
        assertEquals(baseTask.title, result.title)
        assertFalse(result.isLlmGenerated)
    }

    @Test
    fun `chat throwing falls back to deterministic title`() = runTest {
        val gen = generator(
            chatFactory = { ThrowingRecognizer() },
        )
        val result = gen.generate(baseTask)
        assertEquals(baseTask.title, result.title)
        assertFalse(result.isLlmGenerated)
    }

    @Test
    fun `nickname can be authorized in the exercise-only preview`() = runTest {
        val capturer = CapturingRecognizer("""{"title":"先走 18 分鐘","subtitle":""}""")
        val gen = generator(
            chatFactory = { capturer },
            userSettings = settings.copy(
                userNickname = "阿公",
                coachHealthPolicy = settings.coachHealthPolicy.copy(includeIdentifiers = true),
            ),
        )
        gen.generate(baseTask)
        assertEquals("阿公\n\nexercise\nWalk 18 min", capturer.lastMessages.last().text)
    }

    @Test
    fun `blank nickname does not add nickname instruction`() = runTest {
        val capturer = CapturingRecognizer("""{"title":"散步 18 分鐘","subtitle":""}""")
        val gen = generator(
            chatFactory = { capturer },
        )
        gen.generate(baseTask)
        val systemText = capturer.lastMessages
            .first { it.role == ChatMessage.Role.System }
            .text
        assertFalse(
            "blank nickname should not produce the 「」 quoting in the system prompt:\n$systemText",
            systemText.contains("使用者希望被稱為"),
        )
    }

    @Test
    fun `english locale produces english system prompt`() = runTest {
        Locale.setDefault(Locale.ENGLISH)
        val capturer = CapturingRecognizer("""{"title":"Walk 18 min","subtitle":""}""")
        val gen = generator(
            chatFactory = { capturer },
        )
        gen.generate(baseTask)
        val systemText = capturer.lastMessages
            .first { it.role == ChatMessage.Role.System }
            .text
        assertTrue(
            "english system prompt should mention 'health coach', was:\n$systemText",
            systemText.contains("health coach"),
        )
        assertFalse(
            "english system prompt must not include the zh persona, was:\n$systemText",
            systemText.contains("健康教練"),
        )
    }

    @Test
    fun `no automatic title when consent is revoked or review is required`() = runTest {
        val capture = CapturingRecognizer("""{"title":"unexpected"}""")
        for (policy in listOf(
            settings.coachHealthPolicy.copy(includeHealthContext = false),
            settings.coachHealthPolicy.copy(reviewBeforeSend = true),
            settings.coachHealthPolicy.copy(categories = setOf(HealthCategory.Diet)),
        )) {
            val gen = generator(
                chatFactory = { capture },
                userSettings = settings.copy(coachHealthPolicy = policy),
            )
            assertFalse(gen.generate(baseTask).isLlmGenerated)
            assertTrue(capture.lastMessages.isEmpty())
        }
    }

    @Test
    fun `exercise title omits unrelated categories nickname and raw title by default`() = runTest {
        val capture = CapturingRecognizer("""{"title":"OK"}""")
        val gen = generator(
            chatFactory = { capture },
            userSettings = settings.copy(userNickname = "PRIVATE"),
        )
        gen.generate(baseTask.copy(title = "PRIVATE"))
        assertEquals("exercise\nWalk 18 min", capture.lastMessages.last().text)
        assertFalse(capture.lastMessages.any { "PRIVATE" in it.text })
    }

    // --- BP-aware "measure first" hint (Phase 6) ---

    private val fixedNow = Instant.parse("2026-05-07T10:00:00Z")
    private val fixedClock = Clock.fixed(fixedNow, ZoneId.of("UTC"))

    @Test
    fun `high recent BP stops title generation and forces a fixed hint`() = runTest {
        val capture = CapturingRecognizer("""{"title":"unexpected"}""")
        val gen = generator(
            chatFactory = { capture },
            bp = fakeBpRepo(listOf(reading(systolic = 190, diastolic = 120, at = fixedNow))),
            clock = fixedClock,
            measureHint = { "先量血壓再開始" },
        )
        val result = gen.generate(baseTask)
        assertEquals(baseTask.title, result.title)
        assertEquals("先量血壓再開始", result.subtitle)
        assertFalse(result.isLlmGenerated)
        assertTrue(capture.lastMessages.isEmpty())
    }

    @Test
    fun `no recent BP forces measure-first hint on fallback path`() = runTest {
        // Empty BP → gate CAUTION (measure first) → hint even when LLM not ready.
        val gen = generator(
            chatFactory = { fakeRecognizer("ignored", ready = false) },
            bp = fakeBpRepo(emptyList()),
            clock = fixedClock,
            measureHint = { "先量血壓再開始" },
        )
        val result = gen.generate(baseTask)
        assertEquals(baseTask.title, result.title)
        assertEquals("先量血壓再開始", result.subtitle)
        assertFalse(result.isLlmGenerated)
    }

    @Test
    fun `normal recent BP keeps the LLM subtitle and adds no hint`() = runTest {
        val gen = generator(
            chatFactory = { fakeRecognizer("""{"title":"今天先 18 分鐘","subtitle":"從家門口開始"}""") },
            bp = fakeBpRepo(listOf(reading(systolic = 120, diastolic = 78, at = fixedNow))),
            clock = fixedClock,
        )
        val result = gen.generate(baseTask)
        assertEquals("從家門口開始", result.subtitle)
    }

    @Test
    fun `high recent BP shows hint even on safety-hold task`() = runTest {
        val gen = generator(
            chatFactory = { error("chat should not be invoked for safety-hold task") },
            bp = fakeBpRepo(listOf(reading(systolic = 190, diastolic = 120, at = fixedNow))),
            clock = fixedClock,
            measureHint = { "先量血壓再開始" },
        )
        val result = gen.generate(baseTask.copy(safetyHold = true))
        assertEquals(baseTask.title, result.title)
        assertEquals("先量血壓再開始", result.subtitle)
        assertFalse(result.isLlmGenerated)
    }

    // --- Test helpers ---

    private fun reading(systolic: Int, diastolic: Int, at: Instant) = BpReading(
        systolic = systolic,
        diastolic = diastolic,
        timestamp = at,
    )

    private fun fakeBpRepo(readings: List<BpReading>): BpRepository =
        BpRepository(
            object : BpDao {
                // bpGateHint() now reads the owner-scoped overload (it resolves
                // the owner via BpRepository.ownerId()), so the filter lives here.
                override fun observeSession(memberId: String, sessionId: String): Flow<List<BpReadingEntity>> = error("unused")
                override fun observeOpenSession(memberId: String): Flow<List<BpReadingEntity>> = error("unused")
                override suspend fun sessionReadings(sessionId: String): List<BpReadingEntity> = error("unused")
                override suspend fun markMirrored(id: String, ownerId: String, recordId: String) = error("unused")
                override fun observeFiltered(
                    memberId: String, startInclusive: Long, endExclusive: Long, keyword: String,
                    anyArm: Boolean, arms: List<String>, anyPosture: Boolean, postures: List<String>,
                    beforeMedication: Boolean?, irregularHeartbeat: Boolean?,
                    minSystolic: Double?, maxSystolic: Double?, minDiastolic: Double?, maxDiastolic: Double?,
                    minPulse: Double?, maxPulse: Double?,
                ): Flow<List<BpReadingEntity>> = error("unused")
                override fun observeRange(memberId: String, from: Long, to: Long): Flow<List<BpReadingEntity>> =
                    flowOf(
                        readings
                            .filter { it.timestamp.toEpochMilli() in from..to }
                            .map { it.toEntity() },
                    )

                override fun observeRange(from: Long, to: Long) = error("unused")
                override fun observeLatest() = error("unused")
                override fun observeAll() = error("unused")
                override fun observeLatest(memberId: String) = error("unused")
                override fun observeAll(memberId: String) = error("unused")
                override suspend fun count(memberId: String): Int = error("unused")
                override suspend fun findById(id: String): BpReadingEntity? = error("unused")
                override suspend fun insert(r: BpReadingEntity) = error("unused")
                override suspend fun update(r: BpReadingEntity) = error("unused")
                override suspend fun delete(id: String) = error("unused")
                override suspend fun count(): Int = error("unused")
                override suspend fun findUnmirrored(ownerId: String) = error("unused")
            },
            members = MemberRepository(FakeOwnerMemberDao()),
        )

    /** Minimal MemberDao that always resolves a single stable owner. */
    private class FakeOwnerMemberDao : MemberDao {
        private val owner = MemberEntity(
            id = "owner-test", displayName = "", isOwner = true, birthYear = null,
            hasDiabetes = false, hasCKD = false, hasASCVD = false, guideline = "taiwan2022",
            colorIndex = 0, sortOrder = 0, archived = false, createdAt = 0, updatedAt = 0,
        )
        override fun observeActive() = flowOf(listOf(owner))
        override suspend fun getAll() = listOf(owner)
        override suspend fun getOwner() = owner
        override suspend fun findById(id: String) = owner.takeIf { it.id == id }
        override suspend fun upsert(m: MemberEntity) = Unit
        override suspend fun archive(id: String, now: Long) = Unit
        override suspend fun unarchive(id: String, now: Long) = Unit
        override suspend fun updateSortOrder(id: String, sortOrder: Int, now: Long) = Unit
        override suspend fun count() = 1
        override suspend fun deleteById(id: String) = Unit
    }

    private fun fakeRecognizer(response: String, ready: Boolean = true) = object : ChatRecognizer {
        override fun isReady(): Boolean = ready
        override fun supportsImages(): Boolean = false
        override fun chat(messages: List<ChatMessage>): Flow<String> = flowOf(response)
    }

    private class ThrowingRecognizer : ChatRecognizer {
        override fun isReady(): Boolean = true
        override fun supportsImages(): Boolean = false
        override fun chat(messages: List<ChatMessage>): Flow<String> = flow {
            throw RuntimeException("boom")
        }
    }

    private class CapturingRecognizer(private val response: String) : ChatRecognizer {
        var lastMessages: List<ChatMessage> = emptyList()
            private set

        override fun isReady(): Boolean = true
        override fun supportsImages(): Boolean = false
        override fun chat(messages: List<ChatMessage>): Flow<String> {
            lastMessages = messages
            return flowOf(response)
        }
    }
}
