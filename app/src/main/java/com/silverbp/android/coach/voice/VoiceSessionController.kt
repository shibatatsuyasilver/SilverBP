package com.silverbp.android.coach.voice

import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.training.TrainingSafety
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Match explicit current symptom statements in a completed turn. This is a reminder,
// never a diagnosis or clearance. The fixed warning remains visible for missed speech.
private val emergencyStatement = Regex(
    "(?:我(?:現在|现在|突然|正在)?|現在|现在)(?:感到|覺得|觉得|有點|有点|有|出現|出现)?" +
        "(?:胸痛|胸口痛|呼吸困難|呼吸困难|突然單側無力|突然单侧无力|說話困難|说话困难|昏厥)",
)

internal enum class VoicePhase {
    Idle, Reviewing, Connecting, Listening, Thinking, Speaking, Ending, Ended, Error
}

internal data class VoiceAccess(
    val ownerId: String?,
    val enabled: Boolean,
    val keyVersion: Long,
    val policy: HealthContextPolicy,
    val safety: TrainingSafety,
    val preferences: VoiceOptions = VoiceOptions(),
) {
    val problem: VoiceError? get() = when {
        ownerId.isNullOrBlank() -> VoiceError.Owner
        !enabled -> VoiceError.Authorization
        keyVersion <= 0 -> VoiceError.MissingKey
        safety == TrainingSafety.Emergency -> VoiceError.Emergency
        else -> null
    }

    override fun toString() = "VoiceAccess(redacted)"
}

internal class VoiceReview(
    val available: Set<HealthCategory>,
    val selected: Set<HealthCategory> = emptySet(),
    val context: VoiceContext = VoiceContext(),
    val generalOnly: Boolean,
    val loading: Boolean = false,
)

internal data class VoiceState(
    val phase: VoicePhase = VoicePhase.Idle,
    val review: VoiceReview? = null,
    val options: VoiceOptions = VoiceOptions(),
    val optionsNotice: String? = null,
    val attached: Boolean = false,
    val muted: Boolean = false,
    val userText: String = "",
    val coachText: String = "",
    val elapsedMs: Long = 0,
    val idleRemaining: Int? = null,
    val error: VoiceError? = null,
    val endReason: String? = null,
) {
    val estimatedUsd: Double get() = elapsedMs / 60_000.0 * 0.08
    val live: Boolean get() = phase == VoicePhase.Listening || phase == VoicePhase.Thinking || phase == VoicePhase.Speaking
    override fun toString() = "VoiceState($phase)"
}

/**
 * One bounded mailbox per review. Callbacks retain only their own mailbox, so a late
 * packet, permission result or audio buffer cannot be delivered into a later session.
 */
internal class VoiceSessionController(
    private val scope: CoroutineScope,
    private val access: Flow<VoiceAccess>,
    private val hasPermission: () -> Boolean,
    private val connectionFactory: () -> VoiceConnection,
    private val audioFactory: () -> VoiceAudio,
    private val builder: VoiceContextBuilder = VoiceContextBuilder(),
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutableState = MutableStateFlow(VoiceState())
    val state = mutableState.asStateFlow()
    @Volatile private var current: Call? = null

    @Synchronized
    fun review() {
        if (current?.job?.isCompleted == false) return
        mutableState.value = VoiceState()
        val call = Call()
        call.job = scope.launch(dispatcher, start = CoroutineStart.LAZY) { call.run() }
        current = call
        call.job.invokeOnCompletion { finished(call) }
        call.job.start()
    }

    @Synchronized
    private fun finished(call: Call) {
        if (current !== call) return
        current = null
        // Cancellation before the dispatcher starts the body skips its finally block.
        if (state.value.phase == VoicePhase.Idle) mutableState.value = VoiceState(phase = VoicePhase.Ended)
    }

    fun select(category: HealthCategory) = current?.post { selectCategory(category) }

    /** The exact reviewed object must still be current after the Android permission dialog. */
    fun consent(review: VoiceReview, permissionGranted: Boolean) = current?.post {
        if (state.value.review === review && !review.loading) connect(review, permissionGranted)
    }

    fun changeOptions(options: VoiceOptions) = current?.post { change(options) }

    fun toggleMute() = current?.post { toggleMicrophone() }

    fun interrupt() = current?.post { interruptCoach(manual = true) }

    fun continueCall() = current?.post { if (state.value.live) resetIdle() }

    fun end() { current?.job?.cancel() }

    private inner class Call {
        lateinit var job: Job
        private val mailbox = Channel<suspend Call.() -> Unit>(64)
        private var ui: VoiceState
            get() = mutableState.value
            set(value) { mutableState.value = value }
        private lateinit var grant: VoiceAccess
        private var summary = ""
        private var network: VoiceConnection? = null
        private var audio: VoiceAudio? = null
        private var connectingAt = 0L
        private var connectedAt: Long? = null
        private var pending: VoiceOptions? = null
        private var optionsQueued = false
        private var updateAt = 0L
        private var waitingAt: Long? = null
        private var stalledAt: Long? = null
        private var idleAt = 0L
        private var heardUser = false
        private var userItem = ""
        private val previousItems = mutableSetOf<String>()
        private val seenResponses = mutableSetOf<String>()
        private var userFinal = false
        private var coachFinal = false
        private var responseId: String? = null
        private var generated = false
        private var primaryAudio = false
        private var discardNext = false
        @Volatile private var failure: VoiceError? = null
        private var reason: String? = null

        fun post(action: suspend Call.() -> Unit) {
            if (mailbox.trySend(action).isFailure && job.isActive) stop(VoiceError.Network)
        }

        private fun stop(error: VoiceError? = null, message: String? = null) {
            failure = error
            reason = message
            job.cancel()
        }

        suspend fun run() {
            try {
                coroutineScope {
                    grant = access.first()
                    grant.problem?.let { stop(it); return@coroutineScope }
                    val allowed = grant.policy.enabledCategories.intersect(
                        setOf(HealthCategory.Exercise, HealthCategory.BloodPressure),
                    )
                    ui = VoiceState(
                        phase = VoicePhase.Reviewing,
                        review = VoiceReview(allowed, generalOnly = !grant.safety.canProgress),
                        options = grant.preferences,
                    )
                    launch {
                        access.collect {
                            if (it != grant) stop(if (it.safety == TrainingSafety.Emergency) VoiceError.Emergency else VoiceError.Authorization)
                        }
                    }
                    launch {
                        while (isActive) {
                            delay(200)
                            post { tick() }
                        }
                    }
                    for (action in mailbox) {
                        ensureActive()
                        action()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = VoiceError.Service
            } finally {
                mailbox.cancel()
                val elapsed = elapsed()
                ui = VoiceState(phase = VoicePhase.Ending, elapsedMs = elapsed)
                runCatching { network?.close() }
                runCatching { audio?.release() }
                network = null
                audio = null
                summary = ""
                previousItems.clear()
                seenResponses.clear()
                ui = VoiceState(
                    phase = if (failure == null) VoicePhase.Ended else VoicePhase.Error,
                    elapsedMs = elapsed, error = failure, endReason = reason,
                )
            }
        }

        suspend fun selectCategory(category: HealthCategory) {
            val review = ui.review ?: return
            if (category !in review.available) return
            val selected = if (category in review.selected) review.selected - category else review.selected + category
            ui = ui.copy(review = VoiceReview(review.available, selected, generalOnly = review.generalOnly, loading = true))
            val context = builder.build(checkNotNull(grant.ownerId), grant.policy, selected)
            ui = ui.copy(review = VoiceReview(review.available, selected, context, review.generalOnly))
        }

        private suspend fun authorized(): Boolean {
            val actual = access.first()
            if (actual != grant) {
                stop(if (actual.safety == TrainingSafety.Emergency) VoiceError.Emergency else VoiceError.Authorization)
                return false
            }
            if (!hasPermission()) {
                stop(VoiceError.Permission)
                return false
            }
            currentCoroutineContext().ensureActive()
            return true
        }

        suspend fun connect(review: VoiceReview, granted: Boolean) {
            if (!granted) return stop(VoiceError.Permission)
            ui = ui.copy(phase = VoicePhase.Connecting, review = null, attached = review.context.summary.isNotBlank())
            if (!authorized()) return
            summary = review.context.summary
            connectingAt = now()
            val client = connectionFactory()
            network = client
            client.connect(grant.keyVersion) { event -> post { receive(event) } }
        }

        fun change(options: VoiceOptions) {
            if (!ui.live && ui.review == null && ui.phase != VoicePhase.Connecting) return
            val selected = options.copy(speed = options.boundedSpeed)
            if (selected == ui.options) return
            ui = ui.copy(options = selected, optionsNotice = if (ui.live) "下一輪生效" else null)
            optionsQueued = ui.live || pending != null
            applyQueuedOptions()
        }

        private fun applyQueuedOptions() {
            if (optionsQueued && pending == null && (responseId == null || generated)) update()
        }

        private fun update() {
            optionsQueued = false
            pending = ui.options
            updateAt = now()
            // With no attachment, the general-education prompt is identical for all local
            // safety states. A call without a summary discloses no personalized restriction.
            val generalOnly = summary.isEmpty() || !grant.safety.canProgress
            if (network?.update(VoiceConfig(ui.options, summary, generalOnly)) != true) stop(VoiceError.Network)
        }

        private suspend fun acknowledge(event: GrokEvent.Updated) {
            val requested = pending ?: return
            if (!event.serverVad) return stop(VoiceError.Protocol)
            pending = null
            val changedAgain = requested != ui.options
            if (!changedAgain) {
                val actual = VoiceOptions(event.mode, event.speed ?: requested.boundedSpeed)
                ui = ui.copy(
                    options = actual,
                    optionsNotice = if (actual == requested) null else "已採用服務回傳的聲線與語速 · ${actual.mode.name}",
                )
            }
            if (audio == null) {
                if (!authorized()) return
                try {
                    val engine = audioFactory()
                    audio = engine
                    engine.start(
                        onInput = { pcm ->
                            post {
                                if (ui.live && !ui.muted) {
                                    if (!hasPermission()) stop(VoiceError.Permission)
                                    else if (network?.append(pcm) != true) stop(VoiceError.Network)
                                }
                            }
                        },
                        onInterrupted = { stop(VoiceError.Audio) },
                    )
                } catch (_: Exception) {
                    return stop(VoiceError.Audio)
                }
                ui = ui.copy(phase = VoicePhase.Listening)
                resetIdle()
            }
            applyQueuedOptions()
        }

        suspend fun toggleMicrophone() {
            if (!ui.live || (ui.muted && !authorized())) return
            val muted = !ui.muted
            ui = ui.copy(muted = muted)
            audio?.mute(muted)
        }

        private suspend fun receive(event: GrokEvent) {
            when (event) {
                is GrokEvent.Failure -> stop(event.error)
                GrokEvent.Open -> if (connectedAt == null) connectedAt = now()
                GrokEvent.Created -> if (connectedAt != null && pending == null && audio == null && authorized()) update()
                is GrokEvent.Updated -> acknowledge(event)
                else -> if (ui.live) turn(event)
            }
        }

        private fun turn(event: GrokEvent) {
            when (event) {
                GrokEvent.SpeechStarted -> {
                    interruptCoach(manual = false)
                    if (userItem.isNotEmpty()) previousItems.add(userItem)
                    userItem = ""
                    userFinal = false
                    discardNext = false
                    ui = ui.copy(userText = "", coachText = "")
                }
                GrokEvent.SpeechStopped -> {
                    waitingAt = now()
                    ui = ui.copy(phase = VoicePhase.Thinking)
                }
                is GrokEvent.UserText -> {
                    if (userFinal || event.itemId in previousItems) return
                    if (userItem.isNotEmpty() && event.itemId.isNotEmpty() && event.itemId != userItem) return
                    if (event.itemId.isNotEmpty()) userItem = event.itemId
                    userFinal = event.final
                    if (event.final && emergencyStatement.containsMatchIn(event.text)) return stop(VoiceError.Emergency)
                    if (event.text.isNotBlank()) {
                        heardUser = true
                        resetIdle()
                        ui = ui.copy(userText = event.text)
                    }
                }
                is GrokEvent.Response -> {
                    if (event.id.isBlank() || !seenResponses.add(event.id)) return
                    if (discardNext) {
                        discardNext = false
                        return
                    }
                    responseId = event.id
                    generated = false
                    stalledAt = null
                    primaryAudio = false
                    coachFinal = false
                    ui = ui.copy(coachText = "")
                }
                is GrokEvent.CoachText -> if (event.id == responseId && !generated && !coachFinal) {
                    coachFinal = event.final
                    val text = if (event.final) event.text.ifEmpty { ui.coachText } else ui.coachText + event.text
                    ui = ui.copy(coachText = text)
                }
                is GrokEvent.Audio -> if (event.id == responseId && !generated && !(event.legacy && primaryAudio)) {
                    if (!event.legacy) primaryAudio = true
                    waitingAt = null
                    stalledAt = null
                    audio?.play(event.pcm)
                    ui = ui.copy(phase = VoicePhase.Speaking)
                }
                is GrokEvent.Done -> if (event.id == responseId) {
                    if (event.cancelled) {
                        interruptCoach(manual = false)
                    } else {
                        generated = true
                        applyQueuedOptions()
                        finishPlayback()
                    }
                }
                GrokEvent.IdleReminder -> if (ui.idleRemaining == null) {
                    idleAt = minOf(idleAt, now() - 45_000)
                    tick()
                }
                else -> Unit // AudioDone ends transmission, not playback.
            }
        }

        fun interruptCoach(manual: Boolean) {
            if (!ui.live) return
            val responding = responseId != null || waitingAt != null
            if (manual && !responding) return
            discardNext = manual && responseId == null
            responseId = null
            waitingAt = null
            audio?.stopPlayback()
            ui = ui.copy(phase = VoicePhase.Listening)
            if (manual && network?.cancelResponse() != true) return stop(VoiceError.Network)
            if (heardUser) resetIdle()
            heardUser = false
            applyQueuedOptions()
        }

        private fun finishPlayback() {
            if (responseId == null || !generated || audio?.isPlaying() == true) return
            responseId = null
            if (waitingAt != null && ui.coachText.isBlank()) return
            waitingAt = null
            if (heardUser) resetIdle()
            heardUser = false
            ui = ui.copy(phase = VoicePhase.Listening)
        }

        fun resetIdle() {
            idleAt = now()
            ui = ui.copy(idleRemaining = null)
        }

        private fun elapsed() = connectedAt?.let { (now() - it).coerceAtLeast(0) } ?: 0L

        private fun tick() {
            if (!ui.live && ui.phase != VoicePhase.Connecting) return
            val time = now()
            val duration = elapsed()
            ui = ui.copy(elapsedMs = duration)
            when {
                duration >= 900_000 -> return stop(message = "已達 15 分鐘通話上限")
                pending != null && time - updateAt >= 10_000 -> return stop(VoiceError.Timeout)
                ui.phase == VoicePhase.Connecting && pending == null && time - connectingAt >= 15_000 ->
                    return stop(VoiceError.Timeout)
                waitingAt?.let { time - it >= 20_000 } == true -> return stop(VoiceError.Timeout)
                !hasPermission() -> return stop(VoiceError.Permission)
            }
            if (!ui.live) return
            finishPlayback()
            // A single delta followed by an open but stalled socket must not suppress
            // both the response deadline and the local idle limit.
            if (responseId != null && !generated && ui.phase == VoicePhase.Speaking) {
                if (audio?.isPlaying() == true) stalledAt = null
                else if (stalledAt == null) stalledAt = time
                else if (time - checkNotNull(stalledAt) >= 20_000) return stop(VoiceError.Timeout)
            }
            if (heardUser && (responseId != null || waitingAt != null)) return
            val idle = time - idleAt
            if (idle >= 60_000) stop(message = "閒置超過 60 秒，通話已結束")
            else if (idle >= 45_000) ui = ui.copy(idleRemaining = ((60_999 - idle) / 1000L).toInt())
        }
    }
}
