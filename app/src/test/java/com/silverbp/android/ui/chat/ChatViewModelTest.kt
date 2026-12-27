package com.silverbp.android.ui.chat

import androidx.lifecycle.viewModelScope
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.ChatRepository
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextPreview
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.HealthContextSection
import com.silverbp.android.chat.MemoryChatDao
import com.silverbp.android.core.db.ChatMessageEntity
import com.silverbp.android.recognition.ModelLoadPhase
import com.silverbp.android.recognition.ModelLoadStatus
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.chat.ChatRecognizer
import com.silverbp.android.settings.UserSettings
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
    ))
    private val writes = mutableListOf<HealthContextPolicy>()
    private val calls = mutableListOf<List<ChatMessage>>()
    private val backends = mutableListOf<RecognitionBackend>()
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
            recognizerFor = { settings ->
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
        vm.send("draft")
        vm.confirmReview(preview(), remember = true)
        runCurrent()
        assertTrue(dao.rows.isEmpty() && backends.isEmpty() && writes.isEmpty())
        assertEquals("draft", vm.ui.value.draft)
        assertEquals("error", vm.ui.value.errorMessage)
        saved.value = saved.value.copy(geminiPaidConfirmed = true)
        vm.send("draft")
        vm.confirmReview(preview(), remember = false)
        runCurrent()
        assertEquals(listOf(RecognitionBackend.Cloud), backends)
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
