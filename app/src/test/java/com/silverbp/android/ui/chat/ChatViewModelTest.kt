package com.silverbp.android.ui.chat

import androidx.lifecycle.viewModelScope
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.ChatModelAction
import com.silverbp.android.chat.activeChatModel
import com.silverbp.android.chat.ChatRepository
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.HealthContextSection
import com.silverbp.android.chat.MemoryChatDao
import com.silverbp.android.core.db.ChatMessageEntity
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.ModelLoadStatus
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.settings.UserSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {
    @get:Rule val cache = TemporaryFolder()

    private val defaults = HealthContextPolicy.defaults(HealthContextScope.Chat)
    private val dao = MemoryChatDao()
    private val saved = MutableStateFlow(UserSettings(
        recognitionBackend = RecognitionBackend.Cloud, chatPersona = "persona", geminiPaidConfirmed = true,
        geminiApiKey = "AIza-test", openAiApiKey = "sk-test", anthropicApiKey = "sk-ant-test",
    ))
    private val writes = mutableListOf<HealthContextPolicy>()
    private val calls = mutableListOf<List<ChatMessage>>()
    private val backends = mutableListOf<RecognitionBackend>()
    private val requests = mutableListOf<Pair<ChatModel, ReasoningEffort>>()
    private var downloads = setOf(ModelCatalog.default.id)
    private var reads = 0
    private lateinit var vm: ChatViewModel

    @Before fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After fun tearDown() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun TestScope.start(
        policy: HealthContextPolicy = defaults,
        backend: RecognitionBackend = RecognitionBackend.Cloud,
        failRead: Boolean = false,
        failWrite: Boolean = false,
        beforeEffortSave: suspend (ReasoningEffort) -> Unit = {},
    ) {
        saved.value = saved.value.copy(chatHealthPolicy = policy, recognitionBackend = backend)
        vm = ChatViewModel(
            repo = ChatRepository(dao, cache.root),
            modelStatus = ModelLoadStatus().apply { set(ModelLoadPhase.Ready) },
            settings = saved,
            savePolicy = { choice, backend ->
                check(backend == saved.value.recognitionBackend)
                if (failWrite) error("private input")
                writes.add(choice)
                saved.value = saved.value.copy(chatHealthPolicy = choice)
            },
            isPremium = { true },
            recordsContextBuilder = { approved, route ->
                reads++
                if (failRead) error("private input")
                HealthContextPreview(
                    approved, route,
                    approved.enabledCategories.map { HealthContextSection(it, 1, "${it.raw}-$reads") },
                    identifier = "private name",
                )
            },
            downloadedModels = { downloads },
            saveEffort = { model, effort ->
                beforeEffortSave(effort)
                if (failWrite) error("private input")
                saved.value = saved.value.copy(chatEfforts = saved.value.chatEfforts + (model.id to effort))
            },
            saveModel = { model, effort ->
                val old = saved.value
                saved.value = old.copy(
                    recognitionBackend = model.backend,
                    geminiModel = if (model.backend == RecognitionBackend.Cloud) model.id else old.geminiModel,
                    openAiModel = if (model.backend == RecognitionBackend.OpenAI) model.id else old.openAiModel,
                    chatEfforts = if (effort == null) old.chatEfforts else old.chatEfforts + (model.id to effort),
                    chatHealthPolicy = if (model.backend == old.recognitionBackend) old.chatHealthPolicy
                        else old.chatHealthPolicy.copy(reviewBeforeSend = true),
                )
            },
            recognizerFor = { settings ->
                requests += settings.activeChatModel to settings.chatReasoningEffort
                backends.add(settings.recognitionBackend)
                object : ChatRecognizer {
                    override fun isReady() = true
                    override fun supportsImages() = true
                    override fun chat(messages: List<ChatMessage>) =
                        flowOf("answer-$reads").also { calls.add(messages) }
                }
            },
            string = { "error" },
        )
        runCurrent()
    }

    private suspend fun preview(policy: HealthContextPolicy = defaults): HealthContextPreview {
        val review = requireNotNull(vm.ui.value.review)
        return review.build(policy, review.backend)
    }

    @Test fun geminiGateOverridesReviewWithoutLosingTheDraft() = runTest {
        saved.value = saved.value.copy(geminiPaidConfirmed = false)
        start()
        vm.editDraft("draft")
        vm.send("draft")
        runCurrent()
        assertNull(vm.ui.value.review)
        assertEquals(0, reads)
        assertTrue(dao.rows.isEmpty() && backends.isEmpty() && writes.isEmpty())
        assertEquals("draft", vm.ui.value.draft)
        assertEquals("error", vm.ui.value.errorMessage)
        saved.value = saved.value.copy(geminiPaidConfirmed = true)
        runCurrent()
        vm.send("draft")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        assertEquals(listOf(RecognitionBackend.Cloud), backends)
    }

    @Test fun liveEffortPersistsForActiveAndPreviewedModelsWithoutSelecting() = runTest {
        start(defaults.copy(reviewBeforeSend = false))
        vm.editDraft("draft")
        val active = saved.value.activeChatModel
        val astra = ChatModel(RecognitionBackend.OpenAI, "gpt-6.3-astra")
        vm.setModelEffort(active, ReasoningEffort.Medium)
        vm.setModelEffort(astra, ReasoningEffort.High)
        vm.setModelEffort(astra, ReasoningEffort.ExtraHigh)
        runCurrent()
        val directory = requireNotNull(vm.ui.value.models)
        assertEquals(active, directory.active.model)
        assertEquals(ReasoningEffort.Medium, directory.active.effort)
        assertEquals(ReasoningEffort.ExtraHigh, directory.find(astra)?.effort)
        assertFalse(vm.ui.value.switchingModel)
        assertFalse(saved.value.chatHealthPolicy.reviewBeforeSend)
        assertEquals("draft", vm.ui.value.draft)
        vm.selectModel(astra)
        runCurrent()
        assertEquals(astra, saved.value.activeChatModel)
        assertEquals(ReasoningEffort.ExtraHigh, saved.value.chatReasoningEffort)
    }

    @Test fun liveEffortHonorsCapabilitiesAndLeavesGeminiGated() = runTest {
        saved.value = saved.value.copy(geminiPaidConfirmed = false, xaiKeyVersion = 1)
        start()
        vm.setModelEffort(ChatModel(RecognitionBackend.XAI, "grok-4.7"), ReasoningEffort.High)
        vm.setModelEffort(ChatModel(RecognitionBackend.Cloud, "gemini-4-carbon"), ReasoningEffort.ExtraHigh)
        vm.setModelEffort(saved.value.activeChatModel, ReasoningEffort.High)
        runCurrent()
        assertEquals(mapOf("gemini-helium" to ReasoningEffort.High), saved.value.chatEfforts)
        assertEquals(ChatModelAction.ConfirmGemini, vm.ui.value.models!!.active.action)
        assertFalse(vm.ui.value.canSend("draft"))
    }

    @Test fun immediateSendWaitsForRapidEffortEditsInOrder() = runTest {
        val firstSave = CompletableDeferred<Unit>()
        start(defaults.copy(reviewBeforeSend = false), beforeEffortSave = {
            if (it == ReasoningEffort.Medium) firstSave.await()
        })
        val active = saved.value.activeChatModel
        vm.setModelEffort(active, ReasoningEffort.Medium)
        vm.setModelEffort(active, ReasoningEffort.High)
        vm.send("draft")
        runCurrent()
        assertTrue(requests.isEmpty() && dao.rows.isEmpty())
        assertEquals("draft", vm.ui.value.draft)

        firstSave.complete(Unit)
        runCurrent()
        assertEquals(active to ReasoningEffort.High, requests.single())
        assertEquals(ReasoningEffort.High, saved.value.chatReasoningEffort)
    }

    @Test fun confirmingModelCannotBeOverwrittenByAnEarlierEffortEdit() = runTest {
        val firstSave = CompletableDeferred<Unit>()
        start(beforeEffortSave = { firstSave.await() })
        val neon = ChatModel(RecognitionBackend.Cloud, "gemini-4-neon")
        vm.setModelEffort(neon, ReasoningEffort.Medium)
        vm.selectModel(neon, ReasoningEffort.High)
        runCurrent()
        assertTrue(vm.ui.value.switchingModel)

        firstSave.complete(Unit)
        runCurrent()
        assertFalse(vm.ui.value.switchingModel)
        assertEquals(neon, saved.value.activeChatModel)
        assertEquals(ReasoningEffort.High, saved.value.chatReasoningEffort)
    }

    @Test fun effortSaveCompletingDuringReviewKeepsTheApprovedPreviewValid() = runTest {
        start()
        val active = saved.value.activeChatModel
        vm.setModelEffort(active, ReasoningEffort.High)
        vm.send("draft")
        val approved = preview()
        runCurrent()
        assertEquals(ReasoningEffort.High, vm.ui.value.models!!.active.effort)
        vm.confirmReview(approved, remember = false)
        runCurrent()
        assertEquals(active to ReasoningEffort.High, requests.single())
    }

    @Test fun failedEffortSaveSignalsRollbackWhenDirectoryIsUnchanged() = runTest {
        start(failWrite = true)
        val before = vm.ui.value
        vm.setModelEffort(saved.value.activeChatModel, ReasoningEffort.High)
        runCurrent()
        assertEquals(before.models, vm.ui.value.models)
        assertEquals(before.effortSyncNonce + 1, vm.ui.value.effortSyncNonce)
        assertEquals("error", vm.ui.value.errorMessage)
    }

    @Test fun pickerSwitchesNextRequestPreservingSessionAndDraftButNotCrossProviderHistory() = runTest {
        start(defaults.copy(reviewBeforeSend = false))
        vm.send("first")
        runCurrent()
        val session = requireNotNull(vm.ui.value.sessionId)
        // MemoryChatDao.observeMessages emits the initial snapshot only. Read the stored turns.
        val prior = dao.messagesFor(session)
        assertEquals(2, prior.size)
        vm.editDraft("second")
        val astra = ChatModel(RecognitionBackend.OpenAI, "gpt-6.3-astra")
        assertEquals(ChatModelAction.Select, vm.selectModel(astra, ReasoningEffort.ExtraHigh))
        assertFalse(vm.ui.value.canSend("second"))
        vm.send("second")
        runCurrent()
        assertEquals(listOf(RecognitionBackend.Cloud), backends)
        assertEquals(session, vm.ui.value.sessionId)
        assertEquals(prior, dao.messagesFor(session))
        assertEquals("second", vm.ui.value.draft)
        assertEquals(astra, vm.ui.value.models!!.active.model)
        vm.send("second")
        val approved = preview()
        assertEquals(RecognitionBackend.OpenAI, approved.backend)
        vm.confirmReview(approved, remember = false)
        runCurrent()
        assertEquals(astra to ReasoningEffort.ExtraHigh, requests.last())
        assertEquals(listOf("second"), calls.last().drop(1).map { it.text })
        assertEquals(4, dao.messagesFor(session).size)
    }

    @Test fun switchingToUnconfirmedGeminiBlocksEvenAutomaticSendingAndRequiresFreshReview() = runTest {
        saved.value = saved.value.copy(geminiPaidConfirmed = false)
        start(defaults.copy(reviewBeforeSend = false), RecognitionBackend.OpenAI)
        val neon = ChatModel(RecognitionBackend.Cloud, "gemini-4-neon")
        vm.editDraft("draft")
        assertEquals(ChatModelAction.ConfirmGemini, vm.selectModel(neon, ReasoningEffort.High))
        runCurrent()
        assertEquals(ChatModelAction.ConfirmGemini, vm.ui.value.models!!.active.action)
        assertFalse(vm.ui.value.canSend("draft"))
        vm.send("draft")
        runCurrent()
        assertTrue(dao.rows.isEmpty() && calls.isEmpty() && writes.isEmpty())
        assertEquals(0, reads)
        saved.value = saved.value.copy(geminiPaidConfirmed = true)
        runCurrent()
        assertTrue(calls.isEmpty())
        vm.send("draft")
        val fresh = preview()
        assertTrue(calls.isEmpty())
        vm.confirmReview(fresh, remember = false)
        runCurrent()
        assertEquals(neon to ReasoningEffort.High, requests.single())
    }

    @Test fun refreshedMissingCredentialsAndFilesOnlyNavigateToSettings() = runTest {
        start()
        val local = ChatModel(RecognitionBackend.Local, ModelCatalog.default.id)
        val custom = ChatModel(RecognitionBackend.OpenAI, "saved-custom")
        assertTrue(vm.ui.value.models!!.find(local)!!.available)
        downloads = emptySet()
        saved.value = saved.value.copy(openAiApiKey = "", openAiModel = custom.id)
        vm.refreshModels()
        runCurrent()
        assertEquals(ChatModelAction.OpenSettings, vm.selectModel(local))
        assertEquals(ChatModelAction.OpenSettings, vm.selectModel(custom))
        assertEquals(ChatModelAction.OpenSettings, vm.selectModel(ChatModel(RecognitionBackend.XAI, "grok-4.7")))
        runCurrent()
        assertEquals(RecognitionBackend.Cloud, saved.value.recognitionBackend)
        assertTrue(requests.isEmpty())
    }

    @Test fun switchingToXaiKeepsPhotoRemovableButBlocksSendingUntilCleared() = runTest {
        saved.value = saved.value.copy(xaiKeyVersion = 1)
        start()
        vm.stageImage("cached-photo")
        val grok = ChatModel(RecognitionBackend.XAI, "grok-4.7")
        vm.selectModel(grok)
        runCurrent()
        assertEquals("cached-photo", vm.ui.value.stagedImagePath)
        assertFalse(vm.ui.value.canSend("draft"))
        vm.send("draft")
        assertNull(vm.ui.value.review)
        vm.clearStagedImage()
        vm.send("draft")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        assertEquals(grok, requests.single().first)
        assertTrue(calls.single().none { it.imagePath != null })
    }

    @Test fun changingModelWithinProviderInvalidatesOpenPreview() = runTest {
        start()
        vm.send("draft")
        val stale = preview()
        saved.value = saved.value.copy(geminiModel = "gemini-4-carbon")
        runCurrent()
        assertNull(vm.ui.value.review)
        vm.confirmReview(stale, remember = true)
        runCurrent()
        assertTrue(writes.isEmpty() && calls.isEmpty())
    }

    @Test fun xaiRejectsPhotosAndKeyReplacementInvalidatesReviewAndHistory() = runTest {
        saved.value = saved.value.copy(xaiKeyVersion = 1)
        start(backend = RecognitionBackend.XAI)
        vm.stageImage("photo")
        assertNull(vm.ui.value.stagedImagePath)
        assertEquals("error", vm.ui.value.errorMessage)
        vm.send("first")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        vm.send("next")
        val stale = preview()
        saved.value = saved.value.copy(xaiKeyVersion = 2)
        runCurrent()
        assertNull(vm.ui.value.review)
        vm.confirmReview(stale, remember = false)
        runCurrent()
        assertEquals(1, calls.size)
        vm.send("next")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        assertEquals(List(2) { RecognitionBackend.XAI }, backends)
        assertEquals(listOf("next"), calls.last().filter { it.role == ChatMessage.Role.User }.map { it.text })
    }

    @Test fun reviewHappensBeforeWritingAndDismissalPreservesTextAndPhoto() = runTest {
        start()
        val image = File(cache.root, "chat-images/01234567-89ab-cdef-0123-456789abcdef.jpg")
        image.parentFile!!.mkdirs()
        image.writeText("image")
        vm.stageImage(image.absolutePath)
        vm.send("draft")
        val snapshot = preview()
        assertTrue(snapshot.isCloud)
        assertTrue(vm.ui.value.review!!.sending)
        vm.dismissReview()
        vm.confirmReview(snapshot, remember = true)
        runCurrent()
        assertEquals("draft", vm.ui.value.draft)
        assertEquals(image.absolutePath, vm.ui.value.stagedImagePath)
        assertTrue(dao.rows.isEmpty())
        assertTrue(calls.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test fun onceWithoutDataSkipsRecordsPriorTurnsAndCustomInstructionsEvenAfterEditing() = runTest {
        start()
        vm.send("first")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        vm.send("second")
        preview(defaults.copy(includeIdentifiers = true))
        vm.sendWithoutContext()
        vm.sendWithoutContext()
        runCurrent()
        assertEquals(2, calls.size)
        assertEquals(listOf(CHAT_SYSTEM_PERSONA, "second"), calls.last().map { it.text })
        assertEquals(2, reads)
        assertTrue(writes.isEmpty())
        assertEquals(defaults, vm.ui.value.policy)
        assertEquals("", vm.ui.value.draft)
        assertFalse(vm.ui.value.isGenerating)
        vm.send("third")
        assertTrue(vm.ui.value.review!!.sending)
    }

    @Test fun onlyLatestPreviewCanBeSentAndSingleUseDoesNotPersist() = runTest {
        start(backend = RecognitionBackend.AICore)
        vm.send("hello")
        val old = preview()
        val snapshot = preview(defaults.copy(categories = setOf(HealthCategory.Weight)))
        vm.confirmReview(old, remember = true)
        vm.confirmReview(snapshot.copy(), remember = true)
        runCurrent()
        assertTrue(calls.isEmpty())
        assertTrue(writes.isEmpty())
        vm.confirmReview(snapshot, remember = false)
        vm.confirmReview(snapshot, remember = true)
        runCurrent()
        assertEquals(listOf(RecognitionBackend.AICore), backends)
        assertEquals("persona\n\nweight-2", calls.single().first().text)
        assertEquals("persona\n\n" + snapshot.renderedText, calls.single().first().text)
        assertEquals(2, reads)
        assertTrue(writes.isEmpty())
        assertEquals(defaults, saved.value.chatHealthPolicy)
        assertFalse(dao.rows.any { "weight-2" in it.text })
    }

    @Test fun rememberingAppliesImmediatelyToChatOnlyAndManualReviewStaysAvailable() = runTest {
        start(backend = RecognitionBackend.Local)
        val chosen = defaults.copy(
            categories = setOf(HealthCategory.Sleep),
            includeIdentifiers = true,
            reviewBeforeSend = false,
        )
        vm.send("first")
        val snapshot = preview(chosen)
        vm.confirmReview(snapshot, remember = true)
        runCurrent()
        assertEquals(listOf(chosen), writes)
        assertEquals(chosen, vm.ui.value.policy)
        assertFalse(saved.value.coachHealthPolicy.includeHealthContext)
        assertEquals("persona\n\nprivate name\n\nsleep-1", calls.single().first().text)
        assertEquals(RecognitionBackend.Local, snapshot.backend)
        vm.send("next")
        runCurrent()
        assertNull(vm.ui.value.review)
        assertEquals("persona\n\nprivate name\n\nsleep-2", calls.last().first().text)
        assertEquals(listOf("first", "answer-1", "next"), calls.last().drop(1).map { it.text })
        vm.editDraft("manual")
        vm.openReview()
        assertTrue(vm.ui.value.review!!.sending)
        vm.sendWithoutContext()
        runCurrent()
        assertEquals(3, calls.size)
        assertEquals(2, reads)
        assertEquals(listOf(chosen), writes)
    }

    @Test fun badgeWithNoMessageEditsDefaultsOnlyAndDisabledPolicySkipsEveryRecordRead() = runTest {
        start()
        vm.openReview()
        assertFalse(vm.ui.value.review!!.sending)
        val off = defaults.copy(includeHealthContext = false, reviewBeforeSend = false)
        vm.confirmReview(preview(off), remember = true)
        assertFalse(vm.ui.value.canSend("while saving"))
        vm.send("while saving")
        runCurrent()
        assertEquals(listOf(off), writes)
        assertTrue(dao.rows.isEmpty())
        vm.send("hello")
        runCurrent()
        assertEquals(0, reads)
        assertEquals(listOf("persona", "hello"), calls.single().map { it.text })
    }

    @Test fun backendChangeAndExternalRevocationInvalidatePriorApproval() = runTest {
        start(backend = RecognitionBackend.Local)
        vm.send("question")
        val local = preview()
        saved.value = saved.value.copy(recognitionBackend = RecognitionBackend.Cloud)
        runCurrent()
        assertNull(vm.ui.value.review)
        vm.confirmReview(local, remember = false)
        vm.send("question")
        val cloud = preview()
        vm.confirmReview(cloud, remember = false)
        saved.value = saved.value.copy(chatHealthPolicy = defaults.copy(includeHealthContext = false))
        runCurrent()
        assertTrue(backends.isEmpty())
        assertTrue(writes.isEmpty())
        assertEquals("question", vm.ui.value.draft)
    }

    @Test fun importedRowsAndAnswersFromDifferentPermissionsAreNotReplayed() = runTest {
        start()
        vm.send("first")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        val id = vm.ui.value.sessionId!!
        dao.rows.add(ChatMessageEntity("remote", id, "user", "other device", null, Long.MAX_VALUE))
        vm.send("next")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        assertEquals(listOf("first", "answer-1", "next"), calls.last().drop(1).map { it.text })
        vm.send("different")
        vm.confirmReview(preview(defaults.copy(categories = setOf(HealthCategory.Diet))), remember = false)
        runCurrent()
        assertEquals(listOf("persona\n\ndiet-3", "different"), calls.last().map { it.text })
    }

    @Test fun failedPreviewDoesNotPersistOrSendAndTheSameDraftCanBeSentAlone() = runTest {
        start(defaults.copy(reviewBeforeSend = false), failRead = true)
        vm.send("draft")
        runCurrent()
        assertEquals("error", vm.ui.value.errorMessage)
        assertEquals("draft", vm.ui.value.draft)
        assertTrue(dao.rows.isEmpty())
        assertTrue(calls.isEmpty())
        vm.openReview()
        vm.sendWithoutContext()
        runCurrent()
        assertEquals(1, reads)
        assertEquals(listOf(CHAT_SYSTEM_PERSONA, "draft"), calls.single().map { it.text })
        assertTrue(writes.isEmpty())
    }

    @Test fun failedRememberDoesNotSendAndKeepsTheDraft() = runTest {
        start(failWrite = true)
        vm.send("question")
        vm.confirmReview(preview(defaults.copy(includeHealthContext = false)), remember = true)
        runCurrent()
        assertTrue(dao.rows.isEmpty())
        assertTrue(calls.isEmpty())
        assertEquals("error", vm.ui.value.errorMessage)
        assertEquals("question", vm.ui.value.draft)
        assertTrue(vm.ui.value.canSend("question"))
    }

    @Test fun photoOnlyReviewKeepsTheExplicitAttachmentAndDoesNotReplayIt() = runTest {
        start()
        val image = File(cache.root, "chat-images/01234567-89ab-cdef-0123-456789abcdef.jpg")
        image.parentFile!!.mkdirs()
        image.writeText("image")
        vm.stageImage(image.absolutePath)
        vm.send("")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        assertEquals(image.canonicalPath, calls.single().last().imagePath)
        assertNull(vm.ui.value.stagedImagePath)
        vm.send("next")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        assertTrue(calls.last().none { it.imagePath != null })
    }

    @Test fun newCloudChatUsesOnlyReviewedDataAndNeverTransfersHistoryOrApprovals() = runTest {
        start(backend = RecognitionBackend.OpenAI)
        val image = File(cache.root, "chat-images/01234567-89ab-cdef-0123-456789abcdef.jpg")
        image.parentFile!!.mkdirs()
        image.writeText("test")
        vm.stageImage(image.absolutePath)
        vm.send("First question?")
        val first = preview(defaults.copy(categories = setOf(HealthCategory.Weight)))
        assertTrue(first.isCloud)
        assertEquals(RecognitionBackend.OpenAI, first.backend)
        assertTrue(calls.isEmpty())
        vm.confirmReview(first, remember = false)
        runCurrent()
        assertEquals(listOf("persona\n\nweight-1", "First question?"), calls.single().map { it.text })
        assertEquals(image.canonicalPath, calls.single().last().imagePath)
        val session = vm.ui.value.sessionId!!
        assertEquals("First question", dao.getSession(session)?.title)

        vm.send("Second")
        val stale = preview()
        saved.value = saved.value.copy(recognitionBackend = RecognitionBackend.Anthropic)
        runCurrent()
        vm.confirmReview(stale, remember = true)
        assertNull(vm.ui.value.review)
        assertTrue(writes.isEmpty())
        vm.send("Second")
        val fresh = preview(first.policy)
        assertTrue(fresh.isCloud)
        assertEquals(RecognitionBackend.Anthropic, fresh.backend)
        vm.confirmReview(fresh, remember = false)
        runCurrent()
        assertEquals(listOf(RecognitionBackend.OpenAI, RecognitionBackend.Anthropic), backends)
        assertEquals(listOf("persona\n\nweight-3", "Second"), calls.last().map { it.text })
        assertTrue(calls.last().all { it.imagePath == null })
        assertEquals("First question", dao.getSession(session)?.title)
        assertFalse(first.toString().contains("weight-1"))
        assertFalse(calls.first().toString().contains("persona"))
    }
}
