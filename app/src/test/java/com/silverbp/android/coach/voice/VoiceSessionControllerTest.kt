package com.silverbp.android.coach.voice

import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthCategory.BloodPressure
import com.silverbp.android.chat.HealthCategory.Exercise
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.db.toEntity
import com.silverbp.android.settings.VoiceMode
import com.silverbp.android.training.TrainingSafety
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceSessionControllerTest {
    private class Socket : VoiceConnection {
        lateinit var receive: (GrokEvent) -> Unit
        val versions = mutableListOf<Long>()
        val updates = mutableListOf<VoiceConfig>()
        val input = mutableListOf<ByteArray>()
        var cancels = 0
        var closes = 0
        var writable = true

        override suspend fun connect(keyVersion: Long, onEvent: (GrokEvent) -> Unit) {
            versions += keyVersion
            receive = onEvent
        }

        override fun update(config: VoiceConfig) = updates.add(config) && writable
        override fun append(pcm: ByteArray) = input.add(pcm) && writable
        override fun cancelResponse(): Boolean {
            cancels++
            return writable
        }
        override fun close() { closes++ }
    }

    private class Audio : VoiceAudio {
        lateinit var input: (ByteArray) -> Unit
        lateinit var interrupt: () -> Unit
        var playing = false
        val played = mutableListOf<Byte>()
        val mutes = mutableListOf<Boolean>()
        var releases = 0

        override fun start(onInput: (ByteArray) -> Unit, onInterrupted: () -> Unit) {
            input = onInput
            interrupt = onInterrupted
        }

        override fun mute(muted: Boolean) { mutes += muted }
        override fun play(pcm: ByteArray) {
            played += pcm.first()
            playing = true
        }
        override fun stopPlayback() { playing = false }
        override fun isPlaying() = playing
        override fun release() { releases++ }
    }

    private val grant = VoiceAccess(
        "owner", enabled = true, keyVersion = 7,
        policy = HealthContextPolicy(true, HealthCategory.entries.toSet()), safety = TrainingSafety.Allow,
    )
    private val echo = GrokEvent.Updated(VoiceMode.Ara, 1.0, true)
    private fun pcm(id: String, value: Byte = 1, legacy: Boolean = false) =
        GrokEvent.Audio(id, byteArrayOf(value, 0), 1, legacy)

    private inner class Session(scope: TestScope, initial: VoiceAccess = grant) {
        private val time = scope.testScheduler
        val access = MutableStateFlow(initial)
        val sockets = mutableListOf<Socket>()
        val engines = mutableListOf<Audio>()
        val socket get() = sockets.last()
        val audio get() = engines.last()
        var permission = true
        var summaryReads = 0
        private val queries = VoiceReadQueries(
            currentOwner = { access.value.ownerId },
            readings = { owner, _ ->
                summaryReads++
                listOf(BpReading(systolic = 127, diastolic = 75, timestamp = Instant.EPOCH, memberId = owner).toEntity())
            },
        )
        val controller = VoiceSessionController(
            scope.backgroundScope, access, { permission },
            connectionFactory = { Socket().also(sockets::add) },
            audioFactory = { Audio().also(engines::add) },
            builder = VoiceContextBuilder(queries, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)),
            now = { time.currentTime }, dispatcher = StandardTestDispatcher(time),
        )
        val state get() = controller.state.value
        fun flush() = time.runCurrent()
        fun advance(ms: Long) {
            time.advanceTimeBy(ms)
            flush()
        }
        fun review(): VoiceReview {
            controller.review()
            flush()
            assertEquals(VoicePhase.Reviewing, state.phase)
            return checkNotNull(state.review)
        }
        fun connect() {
            controller.consent(review(), true)
            flush()
            assertEquals(VoicePhase.Connecting, state.phase)
        }
        fun events(vararg events: GrokEvent) {
            events.forEach(socket.receive)
            flush()
        }
        fun start() {
            connect()
            events(GrokEvent.Open, GrokEvent.Created, echo)
            assertEquals(VoicePhase.Listening, state.phase)
        }
        fun failed(error: VoiceError) {
            flush()
            assertEquals(VoicePhase.Error, state.phase)
            assertEquals(error, state.error)
            assertNull(state.review)
            assertEquals("", state.userText)
            assertEquals("", state.coachText)
            assertFalse(state.attached)
            sockets.forEach { assertEquals(1, it.closes) }
            engines.forEach { assertEquals(1, it.releases) }
        }
    }

    @Test fun noOwnerDisabledCoachMissingKeyOrEmergencyCannotStart() = runTest {
        for ((access, error) in listOf(
            grant.copy(ownerId = null) to VoiceError.Owner,
            grant.copy(enabled = false) to VoiceError.Authorization,
            grant.copy(keyVersion = 0) to VoiceError.MissingKey,
            grant.copy(safety = TrainingSafety.Emergency) to VoiceError.Emergency,
        )) with(Session(this, access)) {
            assertEquals(VoicePhase.Idle, state.phase)
            controller.review()
            failed(error)
            assertTrue(sockets.isEmpty() && engines.isEmpty())
        }
    }

    @Test fun cancelDenialAndStalePermissionCallbackNeverOpenASocket() = runTest {
        with(Session(this)) {
            val cancelled = review()
            controller.end()
            flush()
            assertEquals(VoicePhase.Ended, state.phase)
            val fresh = review()
            controller.consent(cancelled, true)
            flush()
            assertEquals(VoicePhase.Reviewing, state.phase)
            controller.consent(fresh, false)
            failed(VoiceError.Permission)
            permission = false
            controller.consent(review(), true)
            failed(VoiceError.Permission)
            assertTrue(sockets.isEmpty() && engines.isEmpty())
        }
    }

    @Test fun perCallReviewOnlySendsTheExactSelectedPreviewOnce() = runTest {
        with(Session(this)) {
            val blank = review()
            assertEquals(setOf(Exercise, BloodPressure), blank.available)
            assertTrue(blank.selected.isEmpty())
            assertEquals(0, summaryReads)
            controller.select(HealthCategory.Medication)
            controller.select(BloodPressure)
            controller.consent(blank, true)
            flush()
            assertTrue(sockets.isEmpty())
            val preview = checkNotNull(state.review)
            assertEquals(setOf(BloodPressure), preview.selected)
            assertTrue(preview.context.summary.contains("127"))
            controller.consent(preview, true)
            controller.consent(preview, true)
            flush()
            assertEquals(listOf(7L), sockets.single().versions)
            events(GrokEvent.Open, GrokEvent.Created, echo)
            assertEquals(preview.context.summary, socket.updates.single().summary)
            assertEquals(1, summaryReads)
            assertNull(state.review)
            assertTrue(state.attached)
            controller.end()
            flush()
            assertFalse(state.attached)
            assertTrue(review().selected.isEmpty())
        }
    }

    @Test fun noAttachmentsDiscloseNeitherTheLocalSafetyVerdictNorAnyRecord() = runTest {
        val frames = listOf(TrainingSafety.Allow, TrainingSafety.Restricted).map { safety ->
            with(Session(this, grant.copy(safety = safety))) {
                start()
                assertEquals(0, summaryReads)
                val request = socket.updates.single()
                assertTrue(request.generalOnly)
                assertEquals("", request.summary)
                GrokRealtimeProtocol.update(request)
            }
        }
        assertTrue(frames.first() == frames.last())
    }

    @Test fun noDataPermissionAndTrainingHoldStillAllowGeneralEducation() = runTest {
        val limited = grant.copy(policy = grant.policy.copy(includeHealthContext = false), safety = TrainingSafety.Block)
        with(Session(this, limited)) {
            val review = review()
            assertTrue(review.generalOnly && review.available.isEmpty())
            controller.select(BloodPressure)
            controller.consent(review, true)
            flush()
            events(GrokEvent.Open, GrokEvent.Created, echo)
            val update = socket.updates.single()
            assertTrue(update.serverVad && update.generalOnly)
            assertEquals("", update.summary)
            assertEquals(0, summaryReads)
            assertFalse(state.attached)
        }
    }

    @Test fun handshakeWaitsForAnAcknowledgedVadSessionAndRechecksPermission() = runTest {
        for (revoked in listOf(false, true)) with(Session(this)) {
            connect()
            events(GrokEvent.Open, echo)
            assertTrue(socket.updates.isEmpty())
            events(GrokEvent.Created)
            assertEquals(1, socket.updates.size)
            permission = !revoked
            events(GrokEvent.Updated(VoiceMode.Ara, 1.0, serverVad = revoked))
            failed(if (revoked) VoiceError.Permission else VoiceError.Protocol)
            assertTrue(engines.isEmpty())
        }
    }

    @Test fun ownerKeyCoachPolicyOrSafetyChangeInvalidatesReviewAndActiveCall() = runTest {
        for (changed in listOf(
            grant.copy(ownerId = null), grant.copy(ownerId = "new owner"),
            grant.copy(keyVersion = 0), grant.copy(keyVersion = 8), grant.copy(enabled = false),
            grant.copy(policy = grant.policy.copy(categories = emptySet())), grant.copy(safety = TrainingSafety.Block),
            grant.copy(safety = TrainingSafety.Emergency),
        )) for (connected in listOf(true, false)) with(Session(this)) {
            if (connected) start() else review()
            access.value = changed
            failed(if (changed.safety == TrainingSafety.Emergency) VoiceError.Emergency else VoiceError.Authorization)
            assertEquals(if (connected) 1 else 0, sockets.size)
        }
    }

    @Test fun echoMismatchShowsActualModeAndSpeakingChangesWaitForTheNextTurn() = runTest {
        with(Session(this)) {
            val review = review()
            val requested = VoiceOptions(VoiceMode.Rex, 0.9)
            controller.changeOptions(requested)
            controller.consent(review, true)
            flush()
            events(GrokEvent.Open, GrokEvent.Created)
            assertEquals(requested, socket.updates.single().options)
            events(GrokEvent.Updated(VoiceMode.Ara, 0.9, true))
            assertEquals(VoiceMode.Ara, state.options.mode)
            assertTrue(state.optionsNotice.orEmpty().contains("Ara"))
            events(GrokEvent.Response("r"), pcm("r"))
            controller.changeOptions(VoiceOptions(VoiceMode.Leo, 0.1))
            flush()
            assertEquals(1, socket.updates.size)
            events(GrokEvent.Done("r", false))
            assertEquals(VoiceOptions(VoiceMode.Leo, 0.7), socket.updates.last().options)
            events(GrokEvent.Updated(VoiceMode.Leo, 0.7, true))
            assertEquals(1, engines.size)
            assertEquals(VoiceMode.Leo, state.options.mode)
        }
    }

    @Test fun userTextReplacesCoachTextAppendsAndDoneWaitsForDeviceDrain() = runTest {
        with(Session(this)) {
            start()
            events(GrokEvent.SpeechStarted, GrokEvent.UserText("u", "一", false), GrokEvent.UserText("u", "二", false))
            assertEquals("二", state.userText)
            events(GrokEvent.SpeechStopped, GrokEvent.UserText("u", "三", true), GrokEvent.UserText("u", "四", false))
            assertEquals("三", state.userText)
            assertEquals(VoicePhase.Thinking, state.phase)
            events(GrokEvent.Response("r"), GrokEvent.CoachText("r", "四", false), GrokEvent.CoachText("r", "五", false))
            assertEquals("四五", state.coachText)
            events(GrokEvent.CoachText("r", "四五。", true), GrokEvent.CoachText("r", "六", false), pcm("r"))
            assertEquals("四五。", state.coachText)
            events(GrokEvent.AudioDone("r"), GrokEvent.Done("r", false))
            advance(1_000)
            assertEquals(VoicePhase.Speaking, state.phase)
            audio.playing = false
            advance(1_000)
            assertEquals(VoicePhase.Listening, state.phase)
        }
    }

    @Test fun vadInterruptAndManualCancelFlushPlaybackAndDropLateAudioAndCaptions() = runTest {
        with(Session(this)) {
            start()
            events(GrokEvent.SpeechStarted, GrokEvent.UserText("old", "舊", false), GrokEvent.SpeechStopped)
            events(GrokEvent.Response("a"), pcm("a"), pcm("a", 2, legacy = true))
            assertTrue(audio.playing)
            events(GrokEvent.SpeechStarted)
            assertFalse(audio.playing)
            assertEquals(0, socket.cancels)
            events(GrokEvent.UserText("old", "不該出現", true), GrokEvent.UserText("new", "新", true), GrokEvent.SpeechStopped)
            assertEquals("新", state.userText)
            events(GrokEvent.Response("b"), GrokEvent.Response("a"), pcm("a", 3))
            events(GrokEvent.CoachText("a", "過期", false), GrokEvent.Done("a", true))
            assertEquals("", state.coachText)
            events(pcm("b", 4, legacy = true))
            controller.interrupt()
            flush()
            assertFalse(audio.playing)
            assertEquals(1, socket.cancels)
            events(pcm("b", 5), GrokEvent.Done("b", false))
            assertEquals(listOf<Byte>(1, 4), audio.played)
            assertEquals(VoicePhase.Listening, state.phase)
        }
    }

    @Test fun cancelWhileThinkingDiscardsThePendingResponseWithoutSilencingTheNextTurn() = runTest {
        with(Session(this)) {
            start()
            events(GrokEvent.SpeechStarted, GrokEvent.SpeechStopped)
            controller.interrupt()
            flush()
            assertEquals(1, socket.cancels)
            events(GrokEvent.Response("late"), pcm("late"), GrokEvent.Done("late", true))
            assertTrue(audio.played.isEmpty())
            events(GrokEvent.SpeechStarted, GrokEvent.SpeechStopped, GrokEvent.Response("fresh"), pcm("fresh", 2))
            assertEquals(listOf<Byte>(2), audio.played)
        }
    }

    @Test fun mutedAudioIsNeverSentAndUnmuteRequiresCurrentPermission() = runTest {
        with(Session(this)) {
            start()
            audio.input(byteArrayOf(1, 0))
            controller.toggleMute()
            audio.input(byteArrayOf(2, 0))
            flush()
            assertTrue(state.muted)
            assertEquals(listOf(true), audio.mutes)
            assertEquals(1, socket.input.size)
            permission = false
            controller.toggleMute()
            failed(VoiceError.Permission)
            assertEquals(listOf(true), audio.mutes)
        }
    }

    @Test fun permissionRevocationDropsQueuedPcmEvenBeforeTheNextTimerTick() = runTest {
        with(Session(this)) {
            start()
            audio.input(byteArrayOf(1, 0))
            permission = false
            failed(VoiceError.Permission)
            assertTrue(socket.input.isEmpty())
        }
    }

    @Test fun repeatedEndStopsDevicesAndOldCallbacksCannotReachANewCall() = runTest {
        with(Session(this)) {
            start()
            val previousSocket = socket
            val previousAudio = audio
            events(GrokEvent.UserText("u", "私人", true), GrokEvent.Response("a"), GrokEvent.CoachText("a", "私人", false))
            assertFalse(state.toString().contains("私人"))
            controller.end()
            controller.end()
            flush()
            assertEquals(VoicePhase.Ended, state.phase)
            assertEquals("", state.coachText + state.userText)
            assertEquals(1, previousAudio.releases)
            assertEquals(1, previousSocket.closes)
            start()
            previousSocket.receive(GrokEvent.Failure(VoiceError.Network))
            previousAudio.input(byteArrayOf(1, 0))
            previousAudio.interrupt()
            flush()
            assertTrue(socket.input.isEmpty())
            assertEquals(VoicePhase.Listening, state.phase)
            audio.interrupt()
            failed(VoiceError.Audio)
        }
    }

    @Test fun networkErrorsDiscardAllContentWithoutAutomaticReconnect() = runTest {
        with(Session(this)) {
            start()
            events(GrokEvent.UserText("u", "私人", true))
            socket.writable = false
            audio.input(byteArrayOf(1, 0))
            failed(VoiceError.Network)
            advance(60_000)
            assertEquals(1, sockets.size)
            start()
            events(GrokEvent.Failure(VoiceError.Quota))
            failed(VoiceError.Quota)
        }
    }

    @Test fun handshakingAndSettingsAndMissingResponsesHaveSeparateDeadlines() = runTest {
        with(Session(this)) {
            connect()
            advance(15_000)
            failed(VoiceError.Timeout)
            assertTrue(engines.isEmpty())
            connect()
            events(GrokEvent.Open, GrokEvent.Created)
            advance(10_000)
            failed(VoiceError.Timeout)
            assertTrue(engines.isEmpty())
            start()
            events(GrokEvent.SpeechStarted, GrokEvent.SpeechStopped, GrokEvent.Response("r"), GrokEvent.Done("r", false))
            advance(20_000)
            failed(VoiceError.Timeout)
        }
    }

    @Test fun silenceMuteNoiseAndAutomaticRemindersDoNotExtendTheCall() = runTest {
        with(Session(this)) {
            start()
            controller.toggleMute()
            advance(45_000)
            assertEquals(15, state.idleRemaining)
            events(GrokEvent.IdleReminder, GrokEvent.Response("prompt"), pcm("prompt"), GrokEvent.Done("prompt", false))
            advance(10_000)
            events(GrokEvent.IdleReminder, GrokEvent.SpeechStarted)
            assertEquals(5, state.idleRemaining)
            advance(5_000)
            assertEquals(VoicePhase.Ended, state.phase)
            assertEquals(0.08, state.estimatedUsd, 1e-8)
        }
    }

    @Test fun realSpeechAndPlaybackDrainRestartLocalIdleCountdown() = runTest {
        with(Session(this)) {
            start()
            advance(50_000)
            events(GrokEvent.SpeechStarted, GrokEvent.UserText("u", "問題", true), GrokEvent.SpeechStopped)
            assertNull(state.idleRemaining)
            events(GrokEvent.Response("a"), pcm("a"), GrokEvent.Done("a", false))
            advance(40_000)
            audio.playing = false
            advance(1_000)
            assertEquals(VoicePhase.Listening, state.phase)
            advance(20_000)
            assertNull(state.idleRemaining)
        }
    }

    @Test fun costStartsAtOpenAndManualContinuationCannotBypassThe15MinuteLimit() = runTest {
        with(Session(this)) {
            connect()
            advance(5_000)
            assertEquals(0L, state.elapsedMs)
            events(GrokEvent.Open, GrokEvent.Created, echo)
            repeat(15) { minute ->
                advance(50_000)
                assertEquals(10, state.idleRemaining)
                controller.continueCall()
                flush()
                assertNull(state.idleRemaining)
                advance(10_000)
                assertEquals((minute + 1) * 0.08, state.estimatedUsd, 1e-8)
                controller.continueCall()
                flush()
            }
            assertEquals(VoicePhase.Ended, state.phase)
            advance(5_000)
            assertEquals(900_000L, state.elapsedMs)
        }
    }

    @Test fun cancellationBeforeReviewEvenStartsLeavesNoPendingCall() = runTest {
        with(Session(this)) {
            controller.review()
            controller.end()
            flush()
            assertEquals(VoicePhase.Ended, state.phase)
            assertTrue(sockets.isEmpty())
            assertTrue(review().selected.isEmpty())
        }
    }

    @Test fun staleAuthorizationCannotSendTheInitialUpdate() = runTest {
        with(Session(this)) {
            connect()
            events(GrokEvent.Open)
            socket.receive(GrokEvent.Created)
            access.value = grant.copy(keyVersion = 8)
            failed(VoiceError.Authorization)
            assertTrue(socket.updates.isEmpty())
            assertTrue(engines.isEmpty())
        }
    }

    @Test fun stalledGenerationAfterPartialPlaybackHasAFiniteDeadline() = runTest {
        with(Session(this)) {
            start()
            events(GrokEvent.UserText("u", "問題", true), GrokEvent.SpeechStopped, GrokEvent.Response("r"), pcm("r"))
            advance(21_000)
            assertEquals(VoicePhase.Speaking, state.phase)
            audio.playing = false
            advance(20_200)
            failed(VoiceError.Timeout)
        }
    }

    @Test fun emergencyStatementStopsTheCallAndPresentsFixedLocalWarning() = runTest {
        with(Session(this)) {
            start()
            events(GrokEvent.UserText("u", "我有胸痛", false), GrokEvent.UserText("u", "我沒有胸痛", true))
            assertEquals(VoicePhase.Listening, state.phase)
            events(GrokEvent.SpeechStarted, GrokEvent.UserText("v", "我現在呼吸困難", true))
            failed(VoiceError.Emergency)
            assertEquals(EMERGENCY_WARNING, state.error?.message)
        }
    }
}
