package com.silverbp.android.ui.chat

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.ChatModelAction
import com.silverbp.android.chat.ChatModelDirectory
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.activeChatModel
import com.silverbp.android.chat.chatModelDirectory
import com.silverbp.android.chat.ChatRepository
import com.silverbp.android.chat.ChatSessionSummary
import com.silverbp.android.chat.ChatTitleGenerator
import com.silverbp.android.chat.ChatTranscriptBuilder
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.HealthContextSource
import com.silverbp.android.chat.chatFailureMessage
import com.silverbp.android.chat.chatOptional
import com.silverbp.android.chat.whileAuthorized
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.ModelBootstrap
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.ModelDownloader
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.ModelLoadStatus
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.GeminiUsagePolicy
import com.silverbp.android.recognition.ImageProviderRequired
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.settings.UserSettings
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A new instance per review. A dismissed or superseded preview cannot authorize a send. */
class ChatReview internal constructor(
    val sending: Boolean,
    val backend: RecognitionBackend,
    val defaults: HealthContextPolicy,
    private val source: HealthContextSource,
) : HealthContextSource {
    private var latest: HealthContextPreview? = null

    override suspend fun build(policy: HealthContextPolicy, backend: RecognitionBackend): HealthContextPreview {
        check(this.backend == backend)
        latest = null
        val preview = if (policy.enabledCategories.isEmpty()) {
            HealthContextPreview(policy, backend)
        } else {
            source.build(policy, backend)
        }
        currentCoroutineContext().ensureActive()
        check(preview.policy == policy && preview.backend == backend)
        latest = preview
        return preview
    }

    internal fun accepts(preview: HealthContextPreview) = preview === latest
}

data class ChatUiState(
    val sessionId: String? = null,
    val sessions: List<ChatSessionSummary> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val streamingAssistantId: String? = null,
    val streamingText: String = "",
    val isGenerating: Boolean = false,
    val modelPhase: ModelLoadPhase = ModelLoadPhase.Idle,
    val backend: RecognitionBackend = RecognitionBackend.Local,
    val activeXaiKeyVersion: Long = 0,
    val models: ChatModelDirectory? = null,
    val switchingModel: Boolean = false,
    val effortSyncNonce: Int = 0,
    val policy: HealthContextPolicy = HealthContextPolicy.defaults(HealthContextScope.Chat),
    val review: ChatReview? = null,
    val savingPolicy: Boolean = false,
    val draft: String = "",
    val sendingPolicy: HealthContextPolicy? = null,
    val sendingBackend: RecognitionBackend? = null,
    val stagedImagePath: String? = null,
    val errorMessage: String? = null,
) {
    override fun toString() = "ChatUiState(backend=$backend)"

    /** A ready session can send either text or an image, one request at a time. */
    fun canSend(input: String): Boolean {
        if (isGenerating || savingPolicy || switchingModel || review != null || sessionId == null) return false
        if (models != null && models.active.action != ChatModelAction.Select) return false
        if (stagedImagePath != null && !backend.supportsImages) return false
        if (input.isBlank() && stagedImagePath == null) return false
        return backend.isCloud || modelPhase == ModelLoadPhase.Ready
    }
}

private fun downloadedGemmaIds(): Set<String> {
    val downloader = ModelDownloader(ServiceLocator.context)
    return ModelCatalog.variants.filter(downloader::isDownloaded).mapTo(mutableSetOf()) { it.id }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val repo: ChatRepository = ServiceLocator.chatRepository,
    private val modelStatus: ModelLoadStatus = ServiceLocator.modelLoadStatus,
    private val settings: Flow<UserSettings> = ServiceLocator.userSettings.flow,
    private val savePolicy: suspend (HealthContextPolicy, RecognitionBackend) -> Unit = { policy, backend ->
        ServiceLocator.userSettings.setHealthContextPolicy(HealthContextScope.Chat, policy, backend)
    },
    private val isPremium: () -> Boolean = { ServiceLocator.entitlementManager.isPremium() },
    private val recordsContextBuilder: HealthContextSource = RecordsContextBuilder(),
    private val recognizerFor: (UserSettings) -> ChatRecognizer = ChatRecognizerFactory::forAssistant,
    private val downloadedModels: suspend () -> Set<String> = { withContext(Dispatchers.IO) { downloadedGemmaIds() } },
    private val saveModel: suspend (ChatModel, ReasoningEffort?) -> Unit = { model, effort ->
        ServiceLocator.userSettings.selectChatModel(model, effort, ::downloadedGemmaIds)
        if (model.backend == RecognitionBackend.Local) {
            // Never reuse a ready flag belonging to Nano or another Gemma variant.
            ServiceLocator.modelLoadStatus.set(ModelLoadPhase.Loading)
            ModelBootstrap.reloadCurrentVariant(ServiceLocator.context)
        }
    },
    private val string: (Int) -> String = { ServiceLocator.context.getString(it) },
    private val saveEffort: suspend (ChatModel, ReasoningEffort) -> Unit = { model, effort ->
        ServiceLocator.userSettings.setChatEffort(model, effort)
    },
) : ViewModel() {

    private val _ui = MutableStateFlow(ChatUiState())
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    /**
     * Source of truth for which session is shown. flatMapLatest on this flow
     * auto-unsubscribes the prior session's observeMessages collector — that's
     * how we avoid leaking subscriptions across switches.
     */
    private val currentSessionId = MutableStateFlow<String?>(null)

    private var currentJob: Job? = null
    private var pendingModelSave: Job? = null
    private val refresh = MutableStateFlow(0)

    /**
     * Reserved for the model's output. Total budget = maxNumTokens − this.
     * Not user-visible — same value across all backends. AICore caps output at
     * 256 anyway, but we keep a generous reserve for Local/Cloud.
     */
    private val reservedOutputTokens: Int = 384

    /**
     * Free-tier context divisor (Phase 3). Premium gets the FULL history budget
     * (today's behaviour); a free *production* user gets a narrower window — the
     * post-reserve budget divided by this, then re-clamped to the 256 floor.
     *
     * This direction is deliberate so the "zero behaviour change while not
     * enforced" rule holds: with PREMIUM_ENFORCED=false isPremium() is always true,
     * so the divisor is NEVER applied and the budget is byte-for-byte what it is
     * today. Only when enforced=true AND the user is Free does the window shrink.
     */
    private val freeContextDivisor: Int = 2

    init {
        // Resolve the active session lazily and feed currentSessionId.
        viewModelScope.launch {
            val id = repo.ensureActiveSession()
            currentSessionId.value = id
        }

        // Wire reactive streams. Messages depend on currentSessionId via
        // flatMapLatest — switching sessions cancels the prior collector.
        val messagesFlow = currentSessionId
            .flatMapLatest { id ->
                if (id == null) flowOf(emptyList()) else repo.observeMessages(id)
            }
        val sessionsFlow = repo.observeSessions().onStart { emit(emptyList()) }

        viewModelScope.launch {
            combine(currentSessionId, messagesFlow, sessionsFlow, ::Triple).collect { (sid, msgs, sessions) ->
                _ui.update {
                    it.copy(
                        sessionId = sid, messages = msgs, sessions = sessions,
                        review = if (sid == it.sessionId) it.review else null,
                    )
                }
            }
        }
        viewModelScope.launch {
            modelStatus.phase.collect { phase -> _ui.update { it.copy(modelPhase = phase) } }
        }

        viewModelScope.launch {
            // Re-open the settings flow on refresh, including Keystore reads. File presence is
            // independent of the last selected variant and the legacy modelDownloaded flag.
            refresh.flatMapLatest {
                combine(
                    settings,
                    modelStatus.phase.map { it::class }.distinctUntilChanged()
                        .map { downloadedModels() },
                ) { saved, files ->
                    Triple(saved.chatModelDirectory(files), saved.chatHealthPolicy, saved.activeXaiKeyVersion)
                }
            }.distinctUntilChanged().collect { (models, policy, keyVersion) ->
                val backend = models.active.model.backend
                _ui.update {
                    it.copy(
                        models = models, backend = backend, activeXaiKeyVersion = keyVersion, policy = policy,
                        review = it.review?.takeIf { request ->
                            request.backend == backend && request.defaults == policy &&
                                keyVersion == it.activeXaiKeyVersion &&
                                models.active.model == it.models?.active?.model &&
                                models.active.action == it.models.active.action
                        },
                    )
                }
            }
        }
    }

    fun refreshModels() = refresh.update { it + 1 }

    /** The carousel may be previewing a different provider. Only a body tap selects it. */
    fun setModelEffort(model: ChatModel, effort: ReasoningEffort) {
        val state = ui.value
        if (state.switchingModel || state.isGenerating || state.savingPolicy || state.review != null) return
        val option = state.models?.find(model) ?: return
        if (effort !in effortLevelsFor(model, option.effort != null)) return
        enqueueModelSave { saveEffort(model, effort) }
    }

    /** Unavailable rows are navigation only, even if a stale popup is still on screen. */
    fun selectModel(model: ChatModel, effort: ReasoningEffort? = null): ChatModelAction? {
        val state = ui.value
        if (state.switchingModel || state.isGenerating || state.savingPolicy || state.review != null) return null
        val option = state.models?.find(model) ?: return ChatModelAction.OpenSettings
        if (!option.available) return ChatModelAction.OpenSettings
        if (effort != null && option.effort == null) return null
        if (model.backend == RecognitionBackend.Local && modelStatus.isBusy) {
            _ui.update { it.copy(errorMessage = string(R.string.chat_err_model_not_ready)) }
            return null
        }
        enqueueModelSave(switching = true) { saveModel(model, effort) }
        return option.action
    }

    // Serialize rapid edits so joining the last save also waits for every earlier choice.
    private fun enqueueModelSave(switching: Boolean = false, save: suspend () -> Unit) {
        val previous = pendingModelSave
        if (switching) _ui.update { it.copy(switchingModel = true) }
        pendingModelSave = viewModelScope.launch {
            try {
                previous?.join()
                if (chatOptional { save() } == null) {
                    refreshModels()
                    // An unchanged directory won't emit again after a failed write.
                    _ui.update {
                        it.copy(
                            effortSyncNonce = it.effortSyncNonce + 1,
                            errorMessage = string(R.string.provider_save_error),
                        )
                    }
                }
            } finally {
                if (switching) _ui.update { it.copy(switchingModel = false) }
            }
        }
    }

    fun editDraft(text: String) {
        _ui.update { it.copy(draft = text, review = null) }
    }

    fun canAttachImage(): Boolean {
        if (ui.value.backend.supportsImages) return true
        _ui.update { it.copy(errorMessage = string(R.string.photo_image_provider_required)) }
        return false
    }

    fun stageImage(path: String) {
        if (!canAttachImage()) return
        _ui.update { it.copy(stagedImagePath = path, errorMessage = null, review = null) }
    }

    fun clearStagedImage() {
        _ui.update { it.copy(stagedImagePath = null, review = null) }
    }

    fun dismissError() {
        _ui.update { it.copy(errorMessage = null) }
    }

    /** Switch to an existing session. No-op if same id. Cancels any in-flight generation. */
    fun switchTo(id: String) {
        if (id == currentSessionId.value) return
        currentJob?.cancel()
        clearStreamingState()
        currentSessionId.value = id
    }

    /** Always create a new (empty) session and switch to it. */
    fun newSession() {
        currentJob?.cancel()
        clearStreamingState()
        viewModelScope.launch {
            val id = repo.newSession()
            currentSessionId.value = id
        }
    }

    fun renameSession(id: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            repo.renameSession(id, trimmed.take(40))
        }
    }

    /**
     * Delete a session. If it's the active one, switch to the next-most-recent
     * remaining session, or create a fresh one if none remain.
     */
    fun deleteSession(id: String) {
        viewModelScope.launch {
            val wasActive = id == currentSessionId.value
            if (wasActive) {
                currentJob?.cancel()
                clearStreamingState()
            }
            repo.deleteSession(id)
            historyWindows.remove(id)
            if (wasActive) {
                val remaining = repo.observeSessions().first().firstOrNull()?.id
                currentSessionId.value = remaining ?: repo.newSession()
            }
        }
    }

    /** With a draft, the badge offers a one-time send even if automatic review is off. */
    fun openReview() {
        val state = ui.value
        if (state.models == null || state.sessionId == null || state.review != null ||
            state.isGenerating || state.savingPolicy || state.switchingModel
        ) return
        val review = ChatReview(state.canSend(state.draft), state.backend, state.policy, recordsContextBuilder)
        _ui.update { it.copy(review = review) }
    }

    fun dismissReview() {
        _ui.update { it.copy(review = null) }
    }

    fun send(text: String) {
        val state = ui.value
        if (state.models == null) return
        if (state.models.active.action == ChatModelAction.ConfirmGemini) {
            _ui.update { it.copy(errorMessage = string(R.string.gemini_paid_required)) }
            return
        }
        if (!state.canSend(text)) return
        editDraft(text)
        if (state.policy.reviewBeforeSend) openReview() else startSend()
    }

    fun confirmReview(preview: HealthContextPreview, remember: Boolean) {
        val request = ui.value.review ?: return
        if (!request.accepts(preview)) return
        if (request.sending) {
            startSend(preview, remember)
        } else {
            // Do not let a quick follow-up send use the old grant while a revocation is saving.
            _ui.update { it.copy(review = null, savingPolicy = true) }
            viewModelScope.launch {
                try {
                    persistPolicy(preview.policy, preview.backend)
                } finally {
                    _ui.update { it.copy(savingPolicy = false) }
                }
            }
        }
    }

    private suspend fun persistPolicy(policy: HealthContextPolicy, backend: RecognitionBackend): Boolean {
        if (chatOptional { savePolicy(policy, backend) } == null) {
            _ui.update { it.copy(errorMessage = string(R.string.ai_data_save_error)) }
            return false
        }
        _ui.update { if (it.backend == backend) it.copy(policy = policy) else it }
        return true
    }

    fun sendWithoutContext() {
        val request = ui.value.review?.takeIf { it.sending } ?: return
        val off = request.defaults.copy(includeHealthContext = false)
        startSend(HealthContextPreview(off, request.backend), isolated = true)
    }

    // An answer may quote the previous health block. Only replay turns known to
    // have used the same permissions and destination during this chat session.
    private data class HistoryWindow(
        val policy: HealthContextPolicy,
        val backend: RecognitionBackend,
        val activeXaiKeyVersion: Long,
        val messageIds: List<String>,
    )
    private val historyWindows = mutableMapOf<String, HistoryWindow>()

    private fun startSend(
        reviewed: HealthContextPreview? = null,
        remember: Boolean = false,
        isolated: Boolean = false,
    ) {
        val state = ui.value
        val sessionId = currentSessionId.value ?: return
        if (state.sessionId != sessionId || state.isGenerating) return
        val trimmed = state.draft.trim()
        val image = state.stagedImagePath
        if (trimmed.isBlank() && image == null) return
        _ui.update {
            it.copy(
                isGenerating = true,
                sendingPolicy = reviewed?.policy ?: state.policy,
                sendingBackend = state.backend,
                review = null,
                errorMessage = null,
            )
        }
        currentJob?.cancel()
        currentJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val generationJob = currentCoroutineContext()[Job]
            var assistantId: String? = null
            val acc = StringBuilder()
            try {
                pendingModelSave?.join()
                // Resolve the exact preview before writing a turn. Re-check consent
                // after asynchronous reads, including a restore/backend change.
                val preview = reviewed ?: if (state.policy.enabledCategories.isEmpty()) {
                    HealthContextPreview(state.policy, state.backend)
                } else {
                    recordsContextBuilder.build(state.policy, state.backend)
                }
                check(preview.backend == state.backend && (reviewed != null || preview.policy == state.policy))
                val settingsSnap = settings.first()
                check(settingsSnap.recognitionBackend == state.backend && settingsSnap.chatHealthPolicy == state.policy)
                check(settingsSnap.activeXaiKeyVersion == state.activeXaiKeyVersion)
                check(settingsSnap.activeChatModel == state.models?.active?.model)
                if (state.backend == RecognitionBackend.Local) {
                    check(settingsSnap.activeChatModel.id in downloadedModels())
                }
                if (!GeminiUsagePolicy.allows(settingsSnap)) throw GeminiPaidTierRequired()
                if (image != null && !state.backend.supportsImages) throw ImageProviderRequired()
                if (remember && !persistPolicy(preview.policy, preview.backend)) return@launch

                val persona = if (isolated) CHAT_SYSTEM_PERSONA else settingsSnap.chatPersona.ifBlank { CHAT_SYSTEM_PERSONA }
                val systemBlock = if (preview.renderedText.isEmpty()) {
                    persona
                } else {
                    persona.trimEnd() + "\n\n" + preview.renderedText
                }

                val userId = repo.appendUser(sessionId, trimmed, image)
                _ui.update {
                    it.copy(
                        draft = if (it.draft == state.draft) "" else it.draft,
                        stagedImagePath = it.stagedImagePath?.takeUnless { path -> path == image },
                    )
                }
                val prior = historyWindows[sessionId]?.takeIf {
                    !isolated && it.policy == preview.policy && it.backend == preview.backend &&
                        it.activeXaiKeyVersion == state.activeXaiKeyVersion
                }
                // Rebuild in send order, ignoring rows from other devices or a restore.
                // Images are explicit attachments to one turn only.
                val history = repo.messagesFor(sessionId).associateBy { it.id }
                val historyDb = prior?.messageIds.orEmpty().mapNotNull { id ->
                    history[id]?.takeUnless { it.role == ChatMessage.Role.System }?.copy(imagePath = null)
                } + history.getValue(userId)
                // Premium tiering (Phase 3): Premium keeps the full context window;
                // a free production user gets a narrower one. isPremium() is read here
                // (not cached) so a runtime entitlement change is picked up on the next
                // send and can never crash if settings shift. While not enforced this
                // is always premium → identical budget to today.
                val fullBudget = (settingsSnap.maxNumTokens - reservedOutputTokens).coerceAtLeast(256)
                val budget = if (isPremium()) {
                    fullBudget
                } else {
                    (fullBudget / freeContextDivisor).coerceAtLeast(256)
                }
                val transcript = ChatTranscriptBuilder.build(systemBlock, historyDb, budget)

                // Insert assistant placeholder we'll stream into.
                val responseId = repo.appendAssistantPlaceholder(sessionId)
                assistantId = responseId
                _ui.update { it.copy(streamingAssistantId = assistantId, streamingText = "") }

                val latest = settings.first()
                check(latest.recognitionBackend == preview.backend)
                check(latest.activeChatModel == settingsSnap.activeChatModel)
                check(latest.activeXaiKeyVersion == state.activeXaiKeyVersion)
                if (!GeminiUsagePolicy.allows(latest)) throw GeminiPaidTierRequired()
                val expectedPolicy = if (remember) preview.policy else state.policy
                check(latest.chatHealthPolicy == expectedPolicy)
                currentCoroutineContext().ensureActive()
                val recognizer = recognizerFor(latest)
                if (!recognizer.isReady()) {
                    val msg = string(
                        if (preview.isCloud) R.string.chat_err_no_api_key else R.string.chat_err_model_not_ready,
                    )
                    repo.updateAssistantText(responseId, msg)
                    _ui.update {
                        it.copy(
                            streamingText = msg,
                            streamingAssistantId = null,
                            isGenerating = false,
                            errorMessage = msg,
                        )
                    }
                    return@launch
                }

                if (image != null && !recognizer.supportsImages()) {
                    _ui.update { it.copy(errorMessage = string(R.string.chat_err_images_unsupported)) }
                }

                settings.whileAuthorized(latest, HealthContextScope.Chat) {
                    recognizer.chat(transcript).collect { delta ->
                        if (delta.isEmpty()) return@collect
                        acc.append(delta)
                        val snapshot = acc.toString()
                        _ui.update { it.copy(streamingText = snapshot) }
                        repo.updateAssistantText(responseId, snapshot)
                    }
                }
                if (acc.isEmpty()) {
                    val fallback = string(R.string.chat_empty_response)
                    repo.updateAssistantText(responseId, fallback)
                }
                // Only complete answers may trigger title generation.
                if (acc.isNotEmpty()) {
                    // An image-only question would become an invalid empty turn without its photo.
                    if (!isolated && trimmed.isNotEmpty()) {
                        val ids = transcript.filter { it.id in history }.map { it.id } + responseId
                        historyWindows[sessionId] = HistoryWindow(preview.policy, preview.backend, state.activeXaiKeyVersion, ids)
                    }
                    maybeAutoTitle(sessionId, trimmed)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                val msg = string(chatFailureMessage(error))
                // Keep the partial answer, clearly marked as incomplete; never append a retry.
                assistantId?.let { id ->
                    repo.updateAssistantText(id, if (acc.isEmpty()) msg else "$acc\n\n$msg")
                }
                _ui.update { it.copy(errorMessage = msg) }
            } finally {
                // A cancelled old session must not clear a newer request's state.
                if (currentJob == generationJob) clearStreamingState()
            }
        }
        currentJob?.start()
    }

    /** Never forward an answer that could quote records to a second, unreviewed AI request. */
    private fun maybeAutoTitle(sessionId: String, firstUserMsg: String) {
        val title = ChatTitleGenerator.generate(firstUserMsg) ?: return
        viewModelScope.launch {
            val session = repo.getSession(sessionId) ?: return@launch
            if (session.title !in ChatRepository.DEFAULT_TITLES) return@launch
            if (repo.messagesFor(sessionId).size != 2) return@launch
            repo.renameSession(sessionId, title)
        }
    }

    private fun clearStreamingState() {
        _ui.update {
            it.copy(
                isGenerating = false,
                sendingPolicy = null,
                sendingBackend = null,
                review = null,
                streamingAssistantId = null,
                streamingText = "",
            )
        }
    }

    fun cancelGeneration() {
        currentJob?.cancel()
        clearStreamingState()
    }

    /**
     * Persist a freshly-attached Bitmap to `cacheDir/chat-images/<uuid>.jpg`
     * and stage its path. Runs off the main thread.
     */
    suspend fun persistAndStageBitmap(context: Context, bitmap: Bitmap) {
        if (!canAttachImage()) return
        val path = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "chat-images").apply { mkdirs() }
            val file = File(dir, "${UUID.randomUUID()}.jpg")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            file.absolutePath
        }
        stageImage(path)
    }
}
