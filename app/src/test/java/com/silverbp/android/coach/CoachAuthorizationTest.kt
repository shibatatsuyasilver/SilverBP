package com.silverbp.android.coach

import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextSection
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.training.TrainingSafety
import com.silverbp.android.ui.coach.CoachFeedbackController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoachAuthorizationTest {
    private val granted = HealthContextPolicy(true, HealthCategory.entries.toSet(), reviewBeforeSend = false)
    private val task = CoachTask(
        planId = "PRIVATE_PLAN",
        dayOffset = 0,
        module = LifestyleModule.Exercise,
        title = "PRIVATE_TASK",
        targetValue = 47.0,
        targetUnit = "PRIVATE_UNIT",
    )
    private val report = WeeklyReport(
        weekStartMillis = 0L,
        sbpMean = 127.0,
        sbpDelta = 12.75,
        aerobicMin = 109,
        aerobicTarget = 178,
        sleepMeanH = 8.75,
        sodiumDaysOver = 6,
        medAdherence = .91f,
        highlights = listOf("PRIVATE_HIGHLIGHT"),
        nextWeekFocus = listOf("PRIVATE_FOCUS"),
    )
    private val anomaly = CoachEvent.Anomaly(Severity.Critical, 188, 116, 0L)

    private class Capture(policy: HealthContextPolicy, backend: RecognitionBackend = RecognitionBackend.Cloud) :
        ChatRecognizer {
        val settings = MutableStateFlow(
            UserSettings(
                recognitionBackend = backend,
                geminiPaidConfirmed = true,
                coachHealthPolicy = policy,
                userNickname = "PRIVATE_NAME",
            ),
        )
        var ready = true
        var safety = TrainingSafety.Allow
        var reads = 0
        val routes = mutableListOf<RecognitionBackend>()
        val prompts = mutableListOf<List<ChatMessage>>()
        val narrator = CoachNarrator(
            safety = { safety },
            settings = settings,
            recordsBuilder = { approved, route ->
                reads++
                // Return every category to also exercise the narrator's own filter.
                HealthContextPreview(
                    approved, route,
                    HealthCategory.entries.map { HealthContextSection(it, 1, "record-${it.raw}-$reads") },
                    settings.value.userNickname,
                )
            },
            recognizer = { _, route -> routes.add(route); this },
            label = { _, args -> args.joinToString("/") },
        )
        override fun isReady() = ready
        override fun supportsImages() = false
        override fun chat(messages: List<ChatMessage>) = flowOf("ok").also { prompts.add(messages) }
    }

    @Test
    fun liveBlockAlsoStopsLegacyTitlesAndReportsAfterReview() = runTest {
        val c = Capture(granted)
        val request = c.narrator.weeklyReport(report)
        val authorization = request.authorization(c.settings.value)
        val preview = request.build(granted, authorization.backend)
        c.safety = TrainingSafety.Block
        request.narrate(authorization, preview).toList()
        c.narrator.dailyTask(task, titleOnly = true).narrate().toList()
        assertTrue(c.routes.isEmpty())
    }

    @Test
    fun disabledEmptyOrUnreviewedCoachNeverBuildsOrCallsAnyBackend() = runTest {
        for (policy in listOf(
            granted.copy(includeHealthContext = false),
            granted.copy(categories = emptySet()),
            granted.copy(reviewBeforeSend = true),
        )) {
            val c = Capture(policy)
            c.narrator.dailyTask(task).narrate().toList()
            c.narrator.narrateWeeklyReport(report).toList()
            c.narrator.narrateAnomalyTip(anomaly).toList()
            assertEquals(0, c.reads)
            assertTrue(c.routes.isEmpty())
        }
    }

    @Test
    fun weightOnlyDoesNotLeakOtherReportMetricsPlanOrNickname() = runTest {
        val c = Capture(granted.copy(categories = setOf(HealthCategory.Weight)))
        c.safety = TrainingSafety.MeasureFirst
        c.narrator.dailyTask(task).narrate().toList()
        c.narrator.weeklyReport(report).narrate().toList()
        c.narrator.narrateAnomalyTip(anomaly).toList()
        assertEquals(listOf("record-weight-1", "record-weight-2"), c.prompts.map { it.last().text })
        assertTrue(c.prompts.all { it.first().text.endsWith(CoachPrompts.safetySuffix) })
        assertFalse(c.prompts.flatten().any { "PRIVATE" in it.text })
        assertEquals(listOf(RecognitionBackend.Cloud, RecognitionBackend.Cloud), c.routes)
    }

    @Test
    fun weeklyFallbackAndOneTimeReviewUseTheFrozenSnapshotExactlyOnce() = runTest {
        val c = Capture(granted.copy(includeHealthContext = false), RecognitionBackend.AICore)
        val request = c.narrator.weeklyReport(report)
        val auth = request.authorization(c.settings.value)
        assertEquals(RecognitionBackend.Local, auth.backend)
        assertTrue(auth.weeklyFallback)
        val once = granted.copy(categories = setOf(HealthCategory.Exercise), includeIdentifiers = true)
        val preview = request.build(once, auth.backend)
        assertEquals("PRIVATE_NAME\n\nrecord-exercise-1\n109/178", preview.renderedText)
        assertEquals(listOf("ok"), request.narrate(auth, preview).toList())
        assertEquals(1, c.reads)
        assertEquals(preview.renderedText, c.prompts.single().last().text)
        assertEquals(listOf(RecognitionBackend.Local), c.routes)
        assertFalse(c.settings.value.coachHealthPolicy.includeHealthContext)
        assertTrue(runCatching { request.narrate(auth, preview).toList() }.isFailure)
        assertEquals(1, c.prompts.size)
    }

    @Test
    fun aicoreDailyAndAnomalyStayOnDeviceAndOnlyAuthorizedDataIsIncluded() = runTest {
        val c = Capture(granted, RecognitionBackend.AICore)
        c.narrator.dailyTask(task).narrate().toList()
        c.narrator.narrateAnomalyTip(anomaly).toList()
        assertEquals(listOf(RecognitionBackend.AICore, RecognitionBackend.AICore), c.routes)
        val daily = c.prompts.first().last().text
        assertTrue("record-exercise-1\n47" in daily)
        assertFalse("PRIVATE" in daily)
        val event = c.prompts.last().last().text
        assertTrue("188/116" in event)
        assertFalse("record-exercise" in event)
    }

    @Test
    fun weeklyBpSupplementOnlyAppearsWithBpPermission() = runTest {
        val c = Capture(granted.copy(categories = setOf(HealthCategory.BloodPressure)))
        c.narrator.weeklyReport(report).narrate().toList()
        assertEquals("record-bp-1\n12.75", c.prompts.single().last().text)
    }

    @Test
    fun unavailableWeeklyFallbackReportsLocalModelAndNeverUsesCloud() = runTest {
        val c = Capture(granted, RecognitionBackend.AICore)
        c.ready = false
        val error = runCatching { c.narrator.narrateWeeklyReport(report).toList() }.exceptionOrNull()
        assertEquals(RecognitionBackend.Local, (error as CoachModelUnavailable).backend)
        assertEquals(listOf(RecognitionBackend.Local), c.routes)
        assertTrue(c.prompts.isEmpty())
    }

    @Test
    fun disabledCoachBlocksAllSendsEvenWithSavedAuthorization() = runTest {
        val c = Capture(granted)
        c.settings.value = c.settings.value.copy(enableCoach = false)
        c.narrator.narrateWeeklyReport(report).toList()
        assertEquals(0, c.reads)
        assertTrue(c.prompts.isEmpty())
    }

    @Test
    fun controllerSavesOnlyRememberedChoicesAndEditModeNeverSends() = runTest {
        val c = Capture(granted.copy(includeHealthContext = false))
        val writes = mutableListOf<HealthContextPolicy>()
        val controller = CoachFeedbackController(this, c.settings) { policy, backend ->
            assertEquals(c.settings.value.recognitionBackend, backend)
            writes.add(policy)
            c.settings.value = c.settings.value.copy(coachHealthPolicy = policy)
        }
        val request = c.narrator.dailyTask(task)
        val auth = request.authorization(c.settings.value)
        val chosen = granted.copy(categories = setOf(HealthCategory.Sleep))
        val once = request.build(chosen, auth.backend)
        controller.submit(request, auth, once, remember = false)
        testScheduler.advanceUntilIdle()
        assertEquals("ok", controller.state.value.text)
        assertEquals(once.renderedText, c.prompts.single().last().text)
        assertTrue(writes.isEmpty())

        val remembered = request.build(chosen, auth.backend)
        controller.submit(request, auth, remembered, remember = true)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(chosen), writes)
        assertEquals(remembered.renderedText, c.prompts.last().last().text)

        val updated = request.authorization(c.settings.value)
        val revoke = request.build(chosen.copy(includeHealthContext = false), updated.backend)
        controller.submit(request, updated, revoke, remember = true, send = false)
        testScheduler.advanceUntilIdle()
        assertFalse(c.settings.value.coachHealthPolicy.includeHealthContext)
        assertEquals(2, c.prompts.size)
    }

    @Test
    fun authorizationChangeOrRouteChangeInvalidatesReview() = runTest {
        for (backendChanged in listOf(true, false)) {
            val c = Capture(granted, RecognitionBackend.Local)
            val request = c.narrator.dailyTask(task)
            val auth = request.authorization(c.settings.value)
            val snapshot = request.build(auth.policy, auth.backend)
            c.settings.value = if (backendChanged) c.settings.value.copy(recognitionBackend = RecognitionBackend.Cloud)
                else c.settings.value.copy(coachHealthPolicy = granted.copy(includeHealthContext = false))
            assertTrue(runCatching { request.narrate(auth, snapshot).toList() }.isFailure)
            assertTrue(c.routes.isEmpty())
        }
    }

    @Test fun unconfirmedGeminiBlocksDailyAndWeeklyContentBeforeRecognition() = runTest {
        val c = Capture(granted)
        c.settings.value = c.settings.value.copy(geminiPaidConfirmed = false)
        for (request in listOf(c.narrator.weeklyReport(report), c.narrator.dailyTask(task))) {
            val failure = runCatching { request.narrate().toList() }.exceptionOrNull()
            assertTrue(failure is GeminiPaidTierRequired)
        }
        assertTrue(c.routes.isEmpty())
    }

    @Test fun nativeProvidersApplyCoachReviewToReportsAndRestrictAutomaticTitlesAndAnomalies() = runTest {
        for (provider in listOf(RecognitionBackend.OpenAI, RecognitionBackend.Anthropic, RecognitionBackend.XAI)) {
            val c = Capture(granted.copy(reviewBeforeSend = true), provider)
            c.narrator.dailyTask(task, titleOnly = true).narrate().toList()
            c.narrator.narrateAnomalyTip(anomaly).toList()
            assertTrue(c.routes.isEmpty())
            val request = c.narrator.weeklyReport(report)
            val auth = request.authorization(c.settings.value)
            val review = request.build(auth.policy.copy(categories = setOf(HealthCategory.Exercise)), auth.backend)
            assertTrue(review.isCloud)
            assertEquals(provider, review.backend)
            assertEquals(listOf("ok"), request.narrate(auth, review).toList())
            assertEquals("record-exercise-1\n109/178", c.prompts.single().last().text)

            c.settings.value = c.settings.value.copy(coachHealthPolicy = granted)
            c.narrator.dailyTask(task, titleOnly = true).narrate().toList()
            assertEquals("record-exercise-2\n47", c.prompts.last().last().text)
            c.narrator.narrateAnomalyTip(anomaly).toList()
            assertFalse("exercise" in c.prompts.last().last().text)
            assertTrue("record-bp-3" in c.prompts.last().last().text)
            c.safety = TrainingSafety.Emergency
            c.narrator.dailyTask(task).narrate().toList()
            assertEquals(List(3) { provider }, c.routes)
        }
    }
}
