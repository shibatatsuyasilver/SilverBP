package com.silverbp.android.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.security.KeystoreStringCipher
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.ui.capture.PhotoConsent
import com.silverbp.android.ui.settings.providerKey
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderSettingsTest {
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

    @Test fun onlyMissingOrBlankModelChoicesUseTheNewDefaults() = runTest {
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
        repo.setCloudProvider(RecognitionBackend.Cloud, "AIza-google", "gemini-2.5-pro")
        repo.setCloudProvider(RecognitionBackend.OpenAI, "sk-openai", "gpt-custom")
        repo.setCloudProvider(RecognitionBackend.Anthropic, "sk-ant-private", "claude-custom", select = true)
        repo.setTrainingCloudConsent(true, RecognitionBackend.Anthropic)

        val reopened = repository()
        val s = reopened.flow.first()
        assertEquals(RecognitionBackend.Anthropic, s.recognitionBackend)
        assertEquals("sk-openai", s.openAiApiKey)
        assertEquals("sk-ant-private", s.anthropicApiKey)
        assertEquals("AIza-google", s.geminiApiKey)
        assertEquals("gpt-custom", s.openAiModel)
        assertEquals("claude-custom", s.anthropicModel)
        assertTrue(s.trainingCloudConsent)
        for (name in listOf("gemini_api_key", "openai_api_key", "anthropic_api_key")) {
            assertTrue(KeystoreStringCipher.isEncrypted(store.data.value[stringPreferencesKey(name)].orEmpty()))
            reopened.applyKvSingle(name, KvValue.T("overwritten"))
            reopened.removeKv(name)
        }
        reopened.applyKvSingle("recognition_backend", KvValue.T("cloud"))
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
            broken.setCloudProvider(RecognitionBackend.OpenAI, "sk-test", "custom", select = true)
        }.isFailure)
        assertEquals(initial, repo.flow.first())
        store.edit {
            it[stringPreferencesKey("openai_api_key")] = "plaintext"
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
        assertEquals(listOf(active), RecognitionBackend.entries.filter { settings.providerKey(it).isNotEmpty() })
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
