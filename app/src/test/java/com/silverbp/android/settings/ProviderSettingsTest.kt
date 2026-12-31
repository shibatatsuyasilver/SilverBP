package com.silverbp.android.settings

import android.content.ContextWrapper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.silverbp.android.chat.ChatMessage
import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.ChatModelAction
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.activeChatModel
import com.silverbp.android.chat.chatModelDirectory
import com.silverbp.android.recognition.GeminiPaidTierRequired
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.ModelDownloader
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.chat.ChatRecognizerFactory
import com.silverbp.android.security.KeystoreStringCipher
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.ui.capture.PhotoConsent
import com.silverbp.android.ui.settings.hasProviderKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProviderSettingsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val store = object : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    // An opaque token stands in for Android Keystore on the JVM. The repository
    // and its real Preferences edit, snapshot, restore and decryption paths run here.
    private val secrets = mutableMapOf<String, String>()
    private fun repository() = UserSettingsRepository(
        store,
        encrypt = { value ->
            (KeystoreStringCipher.SENTINEL + secrets.size).also { secrets[it] = value }
        },
        decrypt = { token -> secrets[token].orEmpty() },
    )

    private val automatic = HealthContextPolicy(
        includeHealthContext = true,
        categories = setOf(HealthCategory.BloodPressure),
        includeNotes = true,
        includeIdentifiers = true,
        reviewBeforeSend = false,
    )

    @Test fun effortOnlyEditPreservesActiveModelAndHealthGrants() = runTest {
        val repo = repository()
        repo.setCloudProvider(RecognitionBackend.OpenAI, "sk-test", select = true)
        repo.setHealthContextPolicy(HealthContextScope.Chat, automatic, RecognitionBackend.OpenAI)
        val before = repo.flow.first().activeChatModel
        val preview = ChatModel(RecognitionBackend.Anthropic, "claude-opus-5-6")
        repo.setChatEffort(preview, ReasoningEffort.ExtraHigh)
        val reopened = repository().flow.first()
        assertEquals(before, reopened.activeChatModel)
        assertEquals(automatic, reopened.chatHealthPolicy)
        assertEquals(ReasoningEffort.ExtraHigh, reopened.chatEfforts[preview.id])
    }

    @Test fun legacyCarbonExtraHighReadsAsHighForThePickerAndAssistant() = runTest {
        val id = "gemini-4-carbon"
        repository().setCloudProvider(RecognitionBackend.Cloud, "AIza-test", id, select = true)
        store.edit { it[stringPreferencesKey("chat_effort_$id")] = "ExtraHigh" }

        val saved = repository().flow.first()
        assertEquals(ReasoningEffort.High, saved.chatEfforts[id])
        assertEquals(ReasoningEffort.High, saved.chatModelDirectory(emptySet()).active.effort)
        assertEquals(ReasoningEffort.High, saved.chatReasoningEffort)
    }

    @Test fun pickerRemembersEffortPerModelAcrossProviderChangesAndReopening() = runTest {
        val repo = repository()
        repo.setCloudProvider(RecognitionBackend.OpenAI, "sk-test", select = true)
        repo.setCloudProvider(RecognitionBackend.Anthropic, "sk-ant-test")
        repo.setHealthContextPolicy(HealthContextScope.Chat, automatic, RecognitionBackend.OpenAI)
        val astra = ChatModel(RecognitionBackend.OpenAI, "gpt-6.3-astra")
        val sol = ChatModel(RecognitionBackend.OpenAI, "gpt-6.2-sol")
        val opus = ChatModel(RecognitionBackend.Anthropic, "claude-opus-5-6")

        repo.selectChatModel(astra, ReasoningEffort.ExtraHigh) { emptySet() }
        repo.selectChatModel(sol, ReasoningEffort.Medium) { emptySet() }
        assertEquals(automatic, repo.flow.first().chatHealthPolicy)
        repo.selectChatModel(opus, ReasoningEffort.High) { emptySet() }
        val reopened = repository()
        val saved = reopened.flow.first()
        assertEquals(opus, saved.activeChatModel)
        assertEquals(opus.id, saved.anthropicModel)
        assertEquals(sol.id, saved.openAiModel)
        assertEquals(ReasoningEffort.High, saved.chatReasoningEffort)
        val menu = saved.chatModelDirectory(emptySet())
        assertEquals(ReasoningEffort.ExtraHigh, menu.find(astra)?.effort)
        assertEquals(ReasoningEffort.Medium, menu.find(sol)?.effort)

        reopened.selectChatModel(astra, null) { emptySet() }
        val selected = repository().flow.first()
        assertEquals(RecognitionBackend.OpenAI, selected.recognitionBackend)
        assertEquals(astra.id, selected.openAiModel)
        assertEquals(ReasoningEffort.ExtraHigh, selected.chatReasoningEffort)
        assertEquals("sk-test", selected.openAiApiKey)
    }

    @Test fun customAndPrePickerIdsCanBeReselectedAfterSwitchingToTheCatalog() = runTest {
        val repo = repository()
        val openAi = RecognitionBackend.OpenAI
        val anthropic = RecognitionBackend.Anthropic
        repo.setCloudProvider(openAi, "sk-test")
        store.edit { it[stringPreferencesKey("openai_model")] = "gpt-5.4-mini" }
        repo.setCloudProvider(anthropic, "sk-ant-test", "my-claude")
        repo.selectChatModel(ChatModel(openAi, "gpt-6.2-sol"), null) { emptySet() }
        repo.selectChatModel(ChatModel(anthropic, "claude-sonnet-5-6"), null) { emptySet() }
        val reopened = repository()
        for (model in listOf(ChatModel(openAi, "gpt-5.4-mini"), ChatModel(anthropic, "my-claude"))) {
            val row = checkNotNull(reopened.flow.first().chatModelDirectory(emptySet()).find(model))
            assertTrue(row.available && row.custom)
            assertNull(row.effort)
            reopened.selectChatModel(model, null) { emptySet() }
            assertEquals(model, repository().flow.first().activeChatModel)
        }
    }

    @Test fun pickerRechecksKeysAndRejectsUnlistedModelsWithoutChangingSettings() = runTest {
        val repo = repository()
        val model = ChatModel(RecognitionBackend.OpenAI, "gpt-6.3-astra")
        repo.setCloudProvider(model.backend, "sk-test")
        assertTrue(checkNotNull(repo.flow.first().chatModelDirectory(emptySet()).find(model)).available)
        repo.setCloudProvider(model.backend, "")
        val before = store.data.value
        for (row in repo.flow.first().chatModelDirectory(emptySet()).groups.values.flatten()) {
            assertEquals(ChatModelAction.OpenSettings, row.action)
            assertTrue(runCatching { repo.selectChatModel(row.model, null) { emptySet() } }.isFailure)
        }
        assertEquals(before, store.data.value)
        repo.setCloudProvider(model.backend, "sk-test")
        val restored = store.data.value
        assertTrue(runCatching {
            repo.selectChatModel(model.copy(id = "unsaved-model"), ReasoningEffort.High) { emptySet() }
        }.isFailure)
        assertEquals(restored, store.data.value)
    }

    @Test fun pickerChecksTheChosenGemmaFileAgainAtSelectionTime() = runTest {
        val downloader = ModelDownloader(object : ContextWrapper(null) {
            override fun getFilesDir(): File = tmp.root
        })
        fun downloaded() = ModelCatalog.variants.filter(downloader::isDownloaded).map { it.id }.toSet()
        val variant = ModelCatalog.variants.first { it.id != ModelCatalog.default.id }
        val target = downloader.targetFile(variant)
        val model = ChatModel(RecognitionBackend.Local, variant.id)
        val repo = repository()
        repo.setCloudProvider(RecognitionBackend.OpenAI, "sk-test", select = true)
        repo.setModelDownloaded(true)
        target.parentFile?.mkdirs()
        File(target.parentFile, "${target.name}.part").writeText("partial")
        target.createNewFile()
        assertTrue(runCatching { repo.selectChatModel(model, null, ::downloaded) }.isFailure)
        target.writeText("downloaded")
        val directory = repo.flow.first().chatModelDirectory(downloaded())
        assertTrue(checkNotNull(directory.find(model)).available)
        assertTrue(target.delete())
        assertTrue(runCatching { repo.selectChatModel(model, null, ::downloaded) }.isFailure)
        assertEquals(RecognitionBackend.OpenAI, repo.flow.first().recognitionBackend)
        target.writeText("downloaded")
        repo.selectChatModel(model, null, ::downloaded)
        val selected = repository().flow.first()
        assertEquals(RecognitionBackend.Local, selected.recognitionBackend)
        assertEquals(variant.id, selected.selectedModelId)
        assertNull(selected.chatModelDirectory(downloaded()).active.effort)
    }

    @Test fun pickerOnlyAcceptsTheFixedTextModelWithoutEffortForXai() = runTest {
        val repo = repository()
        val model = ChatModel(RecognitionBackend.XAI, "grok-4.7")
        repo.setCloudProvider(model.backend, "xai-fixture")
        val before = store.data.value
        assertTrue(runCatching { repo.selectChatModel(model, ReasoningEffort.High) { emptySet() } }.isFailure)
        assertTrue(runCatching { repo.selectChatModel(model.copy(id = "grok-voice-latest"), null) { emptySet() } }.isFailure)
        assertEquals(before, store.data.value)
        repo.selectChatModel(model, null) { emptySet() }
        val saved = repository().flow.first()
        assertEquals(model, saved.activeChatModel)
        assertEquals("xai-fixture", repo.readXaiApiKey(saved.xaiKeyVersion))
        val recognizer = ChatRecognizerFactory.forAssistant(saved)
        assertTrue(recognizer.isReady())
        assertFalse(recognizer.supportsImages())
    }

    @Test fun switchingToUnconfirmedGeminiBlocksChatAndRestoresBothPreSendReviews() = runTest {
        val repo = repository()
        val previous = RecognitionBackend.OpenAI
        repo.setCloudProvider(previous, "sk-test", select = true)
        for (scope in HealthContextScope.entries) repo.setHealthContextPolicy(scope, automatic, previous)
        repo.setTrainingCloudConsent(true, previous)
        val gemini = ChatModel(RecognitionBackend.Cloud, "gemini-4-neon")
        repo.setCloudProvider(gemini.backend, "AIza-test")
        repo.selectChatModel(gemini, ReasoningEffort.High) { emptySet() }
        val selected = repository().flow.first()
        assertEquals(gemini, selected.activeChatModel)
        assertEquals(ReasoningEffort.High, selected.chatReasoningEffort)
        assertFalse(selected.geminiPaidConfirmed)
        assertEquals(ChatModelAction.ConfirmGemini, selected.chatModelDirectory(emptySet()).active.action)
        assertFalse(selected.trainingCloudConsent)
        for (scope in HealthContextScope.entries) {
            assertEquals(automatic.copy(reviewBeforeSend = true), selected.healthPolicy(scope))
            assertTrue(runCatching { repo.setHealthContextPolicy(scope, automatic, previous) }.isFailure)
        }
        val recognizer = ChatRecognizerFactory.forAssistant(selected)
        assertFalse(recognizer.isReady())
        val failure = runCatching {
            recognizer.chat(listOf(ChatMessage(role = ChatMessage.Role.User, text = "test"))).first()
        }.exceptionOrNull()
        assertTrue(failure is GeminiPaidTierRequired)
        repo.setGeminiPaidConfirmed(true, selected.geminiApiKey)
        val confirmed = repository().flow.first()
        assertEquals(ChatModelAction.Select, confirmed.chatModelDirectory(emptySet()).active.action)
        assertTrue(ChatRecognizerFactory.forAssistant(confirmed).isReady())
        assertTrue(confirmed.chatHealthPolicy.reviewBeforeSend)
    }

    @Test fun retiredGeminiChoicesAndSavedCustomIdsMigrateToHeliumOnReadAndRestore() = runTest {
        val cloud = RecognitionBackend.Cloud
        val repo = repository()
        repo.setCloudProvider(cloud, key = "AIza-test", select = true)
        for (id in listOf("gemini-3.8-flash", "gemini-3.5-flash-lite")) {
            store.edit {
                it[stringPreferencesKey("gemini_model")] = id
                it[stringPreferencesKey("custom_model_cloud")] = id
                it[stringPreferencesKey("custom_model_openai")] = id
            }
            val saved = repository().flow.first()
            assertEquals("gemini-helium", saved.geminiModel)
            assertEquals("gemini-helium", saved.customModels[cloud])
            assertEquals(id, saved.customModels[RecognitionBackend.OpenAI])
            assertEquals(ChatModelAction.ConfirmGemini, saved.chatModelDirectory(emptySet()).active.action)
            assertEquals(KvValue.T("gemini-helium"), repo.snapshotKv()["gemini_model"])
            repo.applyKvSingle("gemini_model", KvValue.T(id))
            assertEquals("gemini-helium", store.data.value[stringPreferencesKey("gemini_model")])
        }
    }

    @Test fun switchingAwayFromRetiredGeminiDoesNotOverwriteAnExistingCustomModel() = runTest {
        store.edit {
            it[stringPreferencesKey("gemini_model")] = "gemini-3.8-flash"
            it[stringPreferencesKey("custom_model_cloud")] = "private-model"
        }
        repository().setCloudProvider(RecognitionBackend.Cloud, modelId = "gemini-4-carbon")
        val saved = repository().flow.first()
        assertEquals("gemini-4-carbon", saved.geminiModel)
        assertEquals("private-model", saved.customModels[RecognitionBackend.Cloud])
    }

    @Test fun missingOrBlankChoicesUseDefaultsWhileOtherLegacyModelsRemainUnchanged() = runTest {
        val keys = listOf("gemini_model", "openai_model", "anthropic_model").map { stringPreferencesKey(it) }
        suspend fun models() = repository().flow.first().let { listOf(it.geminiModel, it.openAiModel, it.anthropicModel) }
        val defaults = listOf("gemini-helium", "gpt-6.2-sol", "claude-sonnet-5-6")
        assertEquals(defaults, models())
        store.edit { prefs -> keys.forEach { prefs[it] = " " } }
        assertEquals(defaults, models())
        val legacy = listOf("gemini-2.5-flash", "gpt-5.4-mini", "claude-haiku-4-5")
        store.edit { prefs -> keys.zip(legacy).forEach { (key, id) -> prefs[key] = id } }
        assertEquals(legacy, models())
        repository().setCloudProvider(RecognitionBackend.Cloud, modelId = "custom-vision")
        assertEquals(listOf("custom-vision") + legacy.drop(1), models())
    }

    @Test fun oldSettingsKeepGeminiAndLegacyTrainingGrantOnlyForGemini() = runTest {
        store.edit {
            it[stringPreferencesKey("recognition_backend")] = "cloud"
            it[stringPreferencesKey("gemini_api_key")] = "AIza-legacy"
            it[stringPreferencesKey("gemini_model")] = "gemma-4-31b-it"
            it[booleanPreferencesKey("training_cloud_consent")] = true
        }
        val repo = repository()
        repo.migrateSensitiveFields()
        val s = repo.flow.first()
        assertEquals(RecognitionBackend.Cloud, s.recognitionBackend)
        assertEquals("AIza-legacy", s.geminiApiKey)
        assertFalse(s.geminiPaidConfirmed)
        assertEquals("gemma-4-31b-it", s.geminiModel)
        assertTrue(s.trainingCloudConsent)
        assertEquals("", s.openAiApiKey)
        assertEquals("", s.anthropicApiKey)
        assertEquals(NativeCloudClient.DEFAULT_OPENAI_MODEL, s.openAiModel)
        assertEquals(NativeCloudClient.DEFAULT_ANTHROPIC_MODEL, s.anthropicModel)
        repo.setRecognitionBackend(RecognitionBackend.Anthropic)
        assertFalse(repo.flow.first().trainingCloudConsent)
        repo.setRecognitionBackend(RecognitionBackend.Cloud)
        assertFalse(repo.flow.first().trainingCloudConsent)
    }

    @Test fun credentialsAreWrappedIndependentAndExcludedFromBackupsAndSync() = runTest {
        val repo = repository()
        repo.setCloudProvider(RecognitionBackend.Cloud, "AIza-google", "gemini-2.5-pro", confirmGeminiPaid = true)
        repo.setCloudProvider(RecognitionBackend.XAI, "xai-fixture")
        repo.setCloudProvider(RecognitionBackend.OpenAI, "sk-openai", "gpt-custom")
        repo.setCloudProvider(RecognitionBackend.Anthropic, "sk-ant-private", "claude-custom", select = true)
        repo.setTrainingCloudConsent(true, RecognitionBackend.Anthropic)

        val reopened = repository()
        val s = reopened.flow.first()
        assertEquals(RecognitionBackend.Anthropic, s.recognitionBackend)
        assertEquals("sk-openai", s.openAiApiKey)
        assertEquals("sk-ant-private", s.anthropicApiKey)
        assertEquals("AIza-google", s.geminiApiKey)
        assertTrue(s.geminiPaidConfirmed)
        assertTrue(s.hasProviderKey(RecognitionBackend.XAI))
        assertEquals("xai-fixture", reopened.readXaiApiKey(s.xaiKeyVersion))
        assertEquals("gpt-custom", s.openAiModel)
        assertEquals("claude-custom", s.anthropicModel)
        assertTrue(s.trainingCloudConsent)
        for (name in listOf("gemini_api_key", "openai_api_key", "anthropic_api_key", "xai_api_key")) {
            assertTrue(KeystoreStringCipher.isEncrypted(store.data.value[stringPreferencesKey(name)].orEmpty()))
            reopened.applyKvSingle(name, KvValue.T("overwritten"))
            reopened.removeKv(name)
        }
        reopened.applyKvSingle("recognition_backend", KvValue.T("cloud"))
        reopened.applyKvSingle("gemini_paid_confirmed", KvValue.B(false))
        reopened.applyKvSingle("xai_key_version", KvValue.L(99L))
        assertEquals(s, reopened.flow.first())
        val allowed = setOf("gemini_model", "openai_model", "anthropic_model")
        assertEquals(allowed, reopened.snapshotKv().keys)
        val records = SettingsKvSyncMapper(reopened).snapshotRecords(HlcClock(nodeId = 1L, now = { 1L }))
        assertEquals(allowed, records.map { it.pk }.toSet())
        assertEquals("UserSettings(redacted)", s.copy(chatPersona = "private", systemPrompt = "secret").toString())

        reopened.setCloudProvider(RecognitionBackend.OpenAI, key = "")
        val deleted = reopened.flow.first()
        assertEquals("", deleted.openAiApiKey)
        assertEquals(s.anthropicApiKey, deleted.anthropicApiKey)
        assertEquals(s.openAiModel, deleted.openAiModel)
    }

    @Test fun geminiConfirmationIsLocalRevocableAndBoundToTheSavedKey() = runTest {
        val repo = repository()
        val provider = RecognitionBackend.Cloud
        repo.setCloudProvider(provider, "first", select = true)
        assertFalse(repo.flow.first().geminiPaidConfirmed)
        repo.applyKvSingle("gemini_paid_confirmed", KvValue.B(true))
        assertFalse(repo.flow.first().geminiPaidConfirmed)
        repo.setGeminiPaidConfirmed(true, "first")
        repo.setCloudProvider(provider, modelId = "different-model")
        assertTrue(repository().flow.first().geminiPaidConfirmed)
        repo.setGeminiPaidConfirmed(false, "first")
        assertFalse(repo.flow.first().geminiPaidConfirmed)
        repo.setGeminiPaidConfirmed(true, "first")
        repo.setCloudProvider(provider, "second")
        assertTrue(runCatching { repo.setGeminiPaidConfirmed(true, "first") }.isFailure)
        assertFalse(repo.flow.first().geminiPaidConfirmed)
        repo.setGeminiPaidConfirmed(true, "second")
        repo.setCloudProvider(provider, "")
        assertFalse(repo.flow.first().geminiPaidConfirmed)
        assertTrue(runCatching { repo.setGeminiPaidConfirmed(true, "") }.isFailure)
    }

    @Test fun xaiKeyVersionsAndVoiceSettingsAreDeviceLocalAndIndependentOfTextConsent() = runTest {
        val repo = repository()
        val provider = RecognitionBackend.XAI
        assertFalse(repo.flow.first().coachVoiceEligible)
        assertEquals(VoiceMode.Ara, repo.flow.first().coachVoice.mode)
        assertEquals(listOf("ara", "rex", "eve", "leo"), VoiceMode.entries.map { it.raw })
        for (mode in VoiceMode.entries) {
            repo.setCoachVoiceSettings(CoachVoiceSettings(mode))
            assertEquals(mode, repository().flow.first().coachVoice.mode)
        }
        store.edit { it[stringPreferencesKey("coach_voice_mode")] = "unknown" }
        assertEquals(VoiceMode.Ara, repo.flow.first().coachVoice.mode)
        repo.setRecognitionBackend(RecognitionBackend.OpenAI)
        repo.setTrainingCloudConsent(true, RecognitionBackend.OpenAI)
        repo.setCloudProvider(provider, "xai-first")
        val saved = repo.flow.first()
        assertEquals(RecognitionBackend.OpenAI, saved.recognitionBackend)
        assertTrue(saved.trainingCloudConsent)
        assertTrue(saved.coachVoiceEligible)
        assertEquals("grok-4.7", saved.xaiModel)
        assertTrue(repo.snapshotKv().isEmpty())
        repo.setRecognitionBackend(provider)
        assertFalse(repo.flow.first().trainingCloudConsent)
        for (scope in HealthContextScope.entries) repo.setHealthContextPolicy(scope, automatic, provider)
        repo.setTrainingCloudConsent(true, provider)
        val before = repo.flow.first()
        repo.setCloudProvider(provider, "xai-second")
        val changed = repo.flow.first()
        assertFalse(before.sameCloudProvider(changed))
        assertEquals("", repo.readXaiApiKey(before.xaiKeyVersion))
        assertEquals("xai-second", repo.readXaiApiKey(changed.xaiKeyVersion))
        assertFalse(changed.trainingCloudConsent)
        for (scope in HealthContextScope.entries) assertTrue(changed.healthPolicy(scope).reviewBeforeSend)
        repo.setCloudProvider(provider, "")
        assertFalse(repo.flow.first().coachVoiceEligible)
        assertEquals("", repo.readXaiApiKey(changed.xaiKeyVersion))
        repo.setCloudProvider(provider, "xai-third")
        assertEquals("", repo.readXaiApiKey(changed.xaiKeyVersion))
    }

    @Test fun invalidInputAndKeystoreFailureCannotPartiallySaveOrSwitchProviders() = runTest {
        val repo = repository()
        val initial = repo.flow.first()
        val invalid = runCatching {
            repo.setCloudProvider(RecognitionBackend.OpenAI, "sk-ant-private", "gpt-test", select = true)
        }.exceptionOrNull()
        assertTrue(invalid is IllegalArgumentException)
        assertFalse(invalid.toString().contains("sk-ant-private"))
        for (model in listOf("", "https://example.org", "sk-ant-private", "x\nY")) {
            assertTrue(runCatching {
                repo.setCloudProvider(RecognitionBackend.Anthropic, "sk-ant-test", model, select = true)
            }.isFailure)
            assertNull(PortableSettingsPolicy.normalize("openai_model", KvValue.T(model)))
        }
        val broken = UserSettingsRepository(store, { error("Keystore unavailable") }, { "" })
        assertTrue(runCatching {
            broken.setCloudProvider(RecognitionBackend.XAI, "xai-test", select = true)
        }.isFailure)
        assertTrue(runCatching {
            repo.setCloudProvider(RecognitionBackend.XAI, "xai-test", "grok-voice-latest", select = true)
        }.isFailure)
        assertTrue(runCatching {
            broken.setCloudProvider(RecognitionBackend.OpenAI, "sk-test", "custom", select = true)
        }.isFailure)
        assertEquals(initial, repo.flow.first())
        store.edit {
            it[stringPreferencesKey("openai_api_key")] = "plaintext"
            it[stringPreferencesKey("xai_api_key")] = "plaintext"
            it[stringPreferencesKey("anthropic_api_key")] = KeystoreStringCipher.SENTINEL + "corrupt"
        }
        assertEquals(initial, repo.flow.first())
    }

    @Test fun switchingProvidersResetsAutomaticSendingAndRejectsStaleApprovals() = runTest {
        val repo = repository()
        val openAi = RecognitionBackend.OpenAI
        repo.setRecognitionBackend(openAi)
        for (scope in HealthContextScope.entries) repo.setHealthContextPolicy(scope, automatic, openAi)
        repo.setTrainingCloudConsent(true, openAi)
        repo.setRecognitionBackend(openAi)
        assertTrue(repo.flow.first().trainingCloudConsent)
        assertEquals(automatic, repo.flow.first().chatHealthPolicy)

        repo.setCloudProvider(RecognitionBackend.Anthropic, "sk-ant-test", select = true)
        assertTrue(runCatching { repo.setTrainingCloudConsent(true, openAi) }.isFailure)
        assertFalse(repo.flow.first().trainingCloudConsent)
        for (scope in HealthContextScope.entries) {
            assertTrue(runCatching { repo.setHealthContextPolicy(scope, automatic, openAi) }.isFailure)
            assertEquals(automatic.copy(reviewBeforeSend = true), repo.flow.first().healthPolicy(scope))
        }
        repo.setTrainingCloudConsent(true, RecognitionBackend.Anthropic)
        repo.setRecognitionBackend(RecognitionBackend.Local)
        assertFalse(repo.flow.first().trainingCloudConsent)
        assertTrue(runCatching { repo.setTrainingCloudConsent(true, RecognitionBackend.Local) }.isFailure)
    }

    @Test fun checkingKeysAndEditingAnInactiveProviderPreservePendingReviewAndGrants() = runTest {
        val repo = repository()
        val active = RecognitionBackend.OpenAI
        repo.setCloudProvider(active, "sk-test", select = true)
        repo.setHealthContextPolicy(HealthContextScope.Chat, automatic, active)
        repo.setTrainingCloudConsent(true, active)
        val consent = PhotoConsent<String>(repo.flow)
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            consent.recognizer("photo", { it.recognitionBackend }) { true }
        }
        val review = checkNotNull(consent.pending.value)
        val before = store.data.value
        val settings = repo.flow.first()
        assertEquals(listOf(active), RecognitionBackend.entries.filter { settings.hasProviderKey(it) })
        assertEquals(before, store.data.value)

        repo.setCloudProvider(RecognitionBackend.Anthropic, "sk-ant-test", "claude-custom")
        val after = repo.flow.first()
        assertEquals(automatic, after.chatHealthPolicy)
        assertTrue(after.trainingCloudConsent)
        assertFalse(pending.isCompleted)
        review.decide(true)
        assertEquals(active, pending.await())
    }

    @Test fun importedPoliciesAndLegacySwitchCannotEnableAutomaticSends() = runTest {
        val repo = repository()
        repo.setRecognitionBackend(RecognitionBackend.OpenAI)
        for (key in listOf("chat_health_policy", "coach_health_policy")) {
            repo.applyKvSingle(key, KvValue.T(automatic.encode()))
        }
        val reviewed = automatic.copy(reviewBeforeSend = true)
        assertEquals(reviewed, repo.flow.first().chatHealthPolicy)
        assertEquals(reviewed, repo.flow.first().coachHealthPolicy)
        repo.setHealthContextPolicy(HealthContextScope.Chat, automatic, RecognitionBackend.OpenAI)
        repo.applyKvSingle("chat_include_records", KvValue.B(true))
        assertEquals(reviewed, repo.flow.first().chatHealthPolicy)
    }
}
