package com.silverbp.android.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.silverbp.android.backup.auto.AutoBackupFrequency
import com.silverbp.android.billing.EntitlementSnapshot
import com.silverbp.android.billing.EntitlementStore
import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.assistantProviders
import com.silverbp.android.chat.catalogIds
import com.silverbp.android.chat.chatModelDirectory
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.coach.DayOfWeekMask
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.supportsExtraHigh
import com.silverbp.android.recognition.supportsReasoning
import com.silverbp.android.recognition.VisionBackendOverride
import com.silverbp.android.recognition.XaiConfig
import com.silverbp.android.security.KeystoreStringCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "user_settings")

class UserSettingsRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val encrypt: (String) -> String,
    private val decrypt: (String) -> String,
) : EntitlementStore {
    constructor(context: Context) : this(
        context.dataStore, KeystoreStringCipher::encrypt, KeystoreStringCipher::decrypt,
    )

    private fun protect(v: String): String =
        if (v.isNotEmpty()) encrypt(v) else v

    private fun reveal(v: String): String =
        if (KeystoreStringCipher.isEncrypted(v)) decrypt(v) else v

    private object Keys {
        val GUIDELINE = stringPreferencesKey("guideline")
        val APP_THEME_MODE = stringPreferencesKey("app_theme_mode")
        val HC = booleanPreferencesKey("enable_health_connect")
        val ONBOARD = booleanPreferencesKey("did_onboard")
        val SKIPPED_GOOGLE_LINK = booleanPreferencesKey("skipped_google_link")
        val MODEL_DOWNLOADED = booleanPreferencesKey("model_downloaded")
        val PICKED_AI_BACKEND = booleanPreferencesKey("picked_ai_backend")
        val BACKEND = stringPreferencesKey("recognition_backend")
        val MODEL_ID = stringPreferencesKey("selected_model_id")
        val GEMINI_KEY = stringPreferencesKey("gemini_api_key")
        val GEMINI_PAID_CONFIRMED = booleanPreferencesKey("gemini_paid_confirmed")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val OPENAI_KEY = stringPreferencesKey("openai_api_key")
        val OPENAI_MODEL = stringPreferencesKey("openai_model")
        val ANTHROPIC_KEY = stringPreferencesKey("anthropic_api_key")
        val ANTHROPIC_MODEL = stringPreferencesKey("anthropic_model")
        fun customId(backend: RecognitionBackend) = stringPreferencesKey("custom_model_${backend.raw}")
        fun effort(id: String) = stringPreferencesKey("chat_effort_$id")
        val XAI_KEY = stringPreferencesKey("xai_api_key")
        val XAI_KEY_VERSION = longPreferencesKey("xai_key_version")
        val COACH_VOICE_MODE = stringPreferencesKey("coach_voice_mode")
        val MAX_NUM_TOKENS = intPreferencesKey("max_num_tokens")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val VISION_OVERRIDE = stringPreferencesKey("vision_backend_override")
        val SPECULATIVE_DECODING = booleanPreferencesKey("enable_speculative_decoding")
        val ALLOW_CELLULAR_DOWNLOAD = booleanPreferencesKey("allow_cellular_download")
        val DAILY_STEP_GOAL = intPreferencesKey("daily_step_goal")
        val NOTIFY_MEDAL_UNLOCK = booleanPreferencesKey("notify_medal_unlock")
        val DID_OFFER_NOTIF_PROMPT = booleanPreferencesKey("did_offer_notif_prompt")
        val CHAT_PERSONA = stringPreferencesKey("chat_persona")
        val CHAT_INCLUDE_RECORDS = booleanPreferencesKey(PortableSettingsPolicy.CHAT_INCLUDE_RECORDS)
        val CHAT_HEALTH_POLICY = stringPreferencesKey(PortableSettingsPolicy.CHAT_HEALTH_POLICY)
        val COACH_HEALTH_POLICY = stringPreferencesKey(PortableSettingsPolicy.COACH_HEALTH_POLICY)
        // Never in PortableSettingsPolicy, snapshotKv or the sync/backup stream.
        val TRAINING_CLOUD_CONSENT = booleanPreferencesKey("training_cloud_consent") // legacy Gemini only
        val TRAINING_CLOUD_BACKEND = stringPreferencesKey("training_cloud_backend")
        val ENABLE_COACH = booleanPreferencesKey("enable_coach")
        val REMINDER_ENABLED = booleanPreferencesKey("coach_reminder_enabled")
        val REMINDER_HOUR = intPreferencesKey("coach_reminder_hour")
        val REMINDER_MINUTE = intPreferencesKey("coach_reminder_minute")
        val REMINDER_DAYS_MASK = intPreferencesKey("coach_reminder_days_mask")
        val WEEKLY_AEROBIC_MIN = intPreferencesKey("weekly_aerobic_min")
        val DAILY_SODIUM_MG = intPreferencesKey("daily_sodium_mg")
        val TARGET_SLEEP_HOURS = floatPreferencesKey("target_sleep_hours")
        val GLUCOSE_UNIT = stringPreferencesKey("glucose_unit")
        val WEIGHT_UNIT = stringPreferencesKey("weight_unit")
        val SLEEP_TRACKING = booleanPreferencesKey("sleep_tracking_enabled")
        val DIET_TRACKING = booleanPreferencesKey("diet_tracking_enabled")
        val USER_NICKNAME = stringPreferencesKey("user_nickname")
        val ACCEPTED_POLICY_VERSION = intPreferencesKey("accepted_policy_version")
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val APP_LOCK_TIMEOUT = intPreferencesKey("app_lock_timeout_seconds")

        // Auto-backup (Google Drive appDataFolder). FREQ is the user-facing
        // cadence; ACCOUNT_* identify the linked Google account; LAST_BACKUP_*
        // back the status row in BackupScreen.
        val AUTO_BACKUP_FREQ = stringPreferencesKey("auto_backup_frequency")
        val GOOGLE_ACCOUNT_EMAIL = stringPreferencesKey("google_account_email")
        val GOOGLE_ACCOUNT_ID = stringPreferencesKey("google_account_id")
        val LAST_BACKUP_AT_MS = longPreferencesKey("last_backup_at_ms")
        val LAST_BACKUP_ERROR = stringPreferencesKey("last_backup_error")
        val LAST_BACKUP_ERROR_AT_MS = longPreferencesKey("last_backup_error_at_ms")

        // Goal profile (onboarding Phase 4) — feeds CoachEngine plan generation.
        val PRIMARY_GOAL = stringPreferencesKey("primary_goal")
        val EXPERIENCE_LEVEL = stringPreferencesKey("experience_level")
        val WEEKLY_AVAILABILITY_DAYS = intPreferencesKey("weekly_availability_days")
        val TRAINING_STYLE = stringPreferencesKey("training_style")

        // Play Billing (Phase 3). Both device-local — intentionally absent from
        // snapshotKv/applyKvSingle so they never ride settings sync (each device
        // resolves its own Play account; the debug override is local-only too).
        val LAST_KNOWN_ENTITLEMENT = stringPreferencesKey("last_known_entitlement")
        val DEBUG_PREMIUM_OVERRIDE = stringPreferencesKey("debug_premium_override")

        // Live-map rendering fallback (new-renderer black-screen safety net).
        // Device-local — deliberately absent from snapshotKv/applyKvSingle so it
        // never rides settings sync (the GPU/ROM bug is device-specific).
        val LIVE_MAP_USE_CANVAS = booleanPreferencesKey("live_map_use_canvas")
    }

    private fun Preferences.backend() = RecognitionBackend.fromRaw(this[Keys.BACKEND].orEmpty())

    // A custom deployment with the same ID on another provider is unrelated to Gemini.
    private fun Preferences.modelId(key: Preferences.Key<String>): String? {
        val id = this[key] ?: return null
        return when (key) {
            Keys.GEMINI_MODEL, Keys.customId(RecognitionBackend.Cloud) -> GeminiCloudRecognizer.migrateRetiredModel(id)
            else -> id
        }
    }

    private fun Preferences.apiKey(key: Preferences.Key<String>, backend: RecognitionBackend): String {
        val stored = this[key] ?: return ""
        // Only Gemini predates Keystore storage.
        if (key != Keys.GEMINI_KEY && !KeystoreStringCipher.isEncrypted(stored)) return ""
        return reveal(stored).takeIf { NativeCloudClient.isValidApiKey(it, backend) }.orEmpty()
    }

    private val reasoningModels = assistantProviders.flatMap { backend ->
        backend.catalogIds().filter { supportsReasoning(backend, it) }.map { ChatModel(backend, it) }
    }

    val flow: Flow<UserSettings> = dataStore.data.map { readSettings(it) }

    private fun readSettings(prefs: Preferences): UserSettings {
        val backend = prefs.backend()
        val geminiKey = prefs.apiKey(Keys.GEMINI_KEY, RecognitionBackend.Cloud)
        return UserSettings(
            guideline = prefs[Keys.GUIDELINE]
                ?.let { runCatching { HypertensionGuideline.fromRaw(it) }.getOrNull() }
                ?: HypertensionGuideline.Taiwan2022,
            appThemeMode = AppThemeMode.fromRaw(prefs[Keys.APP_THEME_MODE]),
            enableHealthConnect = prefs[Keys.HC] ?: false,
            didOnboard = prefs[Keys.ONBOARD] ?: false,
            skippedGoogleLink = prefs[Keys.SKIPPED_GOOGLE_LINK] ?: false,
            modelDownloaded = prefs[Keys.MODEL_DOWNLOADED] ?: false,
            pickedAiBackend = prefs[Keys.PICKED_AI_BACKEND] ?: false,
            recognitionBackend = backend,
            selectedModelId = prefs[Keys.MODEL_ID] ?: ModelCatalog.default.id,
            geminiApiKey = geminiKey,
            geminiPaidConfirmed = geminiKey.isNotEmpty() && prefs[Keys.GEMINI_PAID_CONFIRMED] == true,
            geminiModel = prefs.modelId(Keys.GEMINI_MODEL).orEmpty().ifBlank { GeminiCloudRecognizer.DEFAULT_MODEL },
            openAiApiKey = prefs.apiKey(Keys.OPENAI_KEY, RecognitionBackend.OpenAI),
            openAiModel = prefs[Keys.OPENAI_MODEL].orEmpty().ifBlank { NativeCloudClient.DEFAULT_OPENAI_MODEL },
            anthropicApiKey = prefs.apiKey(Keys.ANTHROPIC_KEY, RecognitionBackend.Anthropic),
            anthropicModel = prefs[Keys.ANTHROPIC_MODEL].orEmpty().ifBlank { NativeCloudClient.DEFAULT_ANTHROPIC_MODEL },
            customModels = assistantProviders.mapNotNull { provider ->
                prefs.modelId(Keys.customId(provider))?.takeIf(NativeCloudClient::isValidModelId)?.let { provider to it }
            }.toMap(),
            chatEfforts = reasoningModels.mapNotNull { (provider, id) ->
                val saved = prefs[Keys.effort(id)]
                ReasoningEffort.entries.find { it.name == saved }?.let { id to it.normalizedFor(provider, id) }
            }.toMap(),
            xaiKeyVersion = prefs[Keys.XAI_KEY_VERSION]?.takeIf {
                KeystoreStringCipher.isEncrypted(prefs[Keys.XAI_KEY].orEmpty())
            } ?: 0L,
            coachVoice = CoachVoiceSettings(VoiceMode.fromRaw(prefs[Keys.COACH_VOICE_MODE])),
            maxNumTokens = (prefs[Keys.MAX_NUM_TOKENS] ?: 2048).coerceIn(512, 8192),
            systemPrompt = reveal(prefs[Keys.SYSTEM_PROMPT] ?: ""),
            visionBackendOverride = prefs[Keys.VISION_OVERRIDE]
                ?.let { VisionBackendOverride.fromRaw(it) }
                ?: VisionBackendOverride.Auto,
            enableSpeculativeDecoding = prefs[Keys.SPECULATIVE_DECODING] ?: true,
            allowDownloadOverCellular = prefs[Keys.ALLOW_CELLULAR_DOWNLOAD] ?: false,
            dailyStepGoal = prefs[Keys.DAILY_STEP_GOAL] ?: 8000,
            notifyOnMedalUnlock = prefs[Keys.NOTIFY_MEDAL_UNLOCK] ?: true,
            didOfferNotificationPrompt = prefs[Keys.DID_OFFER_NOTIF_PROMPT] ?: false,
            chatPersona = reveal(prefs[Keys.CHAT_PERSONA] ?: ""),
            chatHealthPolicy = prefs.chatPolicy(),
            coachHealthPolicy = HealthContextPolicy.fromStored(
                HealthContextScope.Coach, prefs[Keys.COACH_HEALTH_POLICY],
            ),
            enableCoach = prefs[Keys.ENABLE_COACH] ?: true,
            trainingCloudConsent = backend.isCloud && when (val target = prefs[Keys.TRAINING_CLOUD_BACKEND]) {
                null -> backend == RecognitionBackend.Cloud && prefs[Keys.TRAINING_CLOUD_CONSENT] == true
                else -> target == backend.raw
            },
            reminderEnabled = prefs[Keys.REMINDER_ENABLED] ?: true,
            reminderHour = prefs[Keys.REMINDER_HOUR] ?: 7,
            reminderMinute = prefs[Keys.REMINDER_MINUTE] ?: 0,
            reminderDaysMask = prefs[Keys.REMINDER_DAYS_MASK] ?: DayOfWeekMask.ALL,
            weeklyAerobicMinTarget = prefs[Keys.WEEKLY_AEROBIC_MIN] ?: 150,
            dailySodiumTargetMg = prefs[Keys.DAILY_SODIUM_MG] ?: 2000,
            targetSleepHours = prefs[Keys.TARGET_SLEEP_HOURS] ?: 7.0f,
            glucoseUnit = prefs[Keys.GLUCOSE_UNIT] ?: "mgdl",
            weightUnit = prefs[Keys.WEIGHT_UNIT] ?: "kg",
            sleepTrackingEnabled = prefs[Keys.SLEEP_TRACKING] ?: false,
            dietTrackingEnabled = prefs[Keys.DIET_TRACKING] ?: false,
            userNickname = reveal(prefs[Keys.USER_NICKNAME] ?: ""),
            acceptedPolicyVersion = prefs[Keys.ACCEPTED_POLICY_VERSION] ?: 0,
            appLockEnabled = prefs[Keys.APP_LOCK_ENABLED] ?: false,
            appLockTimeoutSeconds = prefs[Keys.APP_LOCK_TIMEOUT] ?: 60,
            autoBackupFrequency = AutoBackupFrequency.fromRaw(prefs[Keys.AUTO_BACKUP_FREQ]),
            googleAccountEmail = prefs[Keys.GOOGLE_ACCOUNT_EMAIL] ?: "",
            googleAccountId = prefs[Keys.GOOGLE_ACCOUNT_ID] ?: "",
            lastBackupAtMs = prefs[Keys.LAST_BACKUP_AT_MS] ?: 0L,
            lastBackupError = prefs[Keys.LAST_BACKUP_ERROR] ?: "",
            lastBackupErrorAtMs = prefs[Keys.LAST_BACKUP_ERROR_AT_MS] ?: 0L,
            primaryGoal = prefs[Keys.PRIMARY_GOAL] ?: "",
            experienceLevel = prefs[Keys.EXPERIENCE_LEVEL] ?: "",
            weeklyAvailabilityDays = prefs[Keys.WEEKLY_AVAILABILITY_DAYS] ?: 0,
            trainingStyle = prefs[Keys.TRAINING_STYLE] ?: "",
            lastKnownEntitlement = prefs[Keys.LAST_KNOWN_ENTITLEMENT] ?: "Free",
            debugPremiumOverride = prefs[Keys.DEBUG_PREMIUM_OVERRIDE],
            liveMapUseCanvas = prefs[Keys.LIVE_MAP_USE_CANVAS] ?: false,
        )
    }

    suspend fun setGuideline(g: HypertensionGuideline) {
        dataStore.edit { it[Keys.GUIDELINE] = g.raw }
    }
    suspend fun setAppThemeMode(v: AppThemeMode) {
        dataStore.edit { it[Keys.APP_THEME_MODE] = v.raw }
    }
    suspend fun setHealthConnectEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.HC] = enabled }
    }
    suspend fun setDidOnboard(value: Boolean) {
        dataStore.edit { it[Keys.ONBOARD] = value }
    }
    suspend fun setSkippedGoogleLink(value: Boolean) {
        dataStore.edit { it[Keys.SKIPPED_GOOGLE_LINK] = value }
    }
    suspend fun setModelDownloaded(value: Boolean) {
        dataStore.edit { it[Keys.MODEL_DOWNLOADED] = value }
    }
    suspend fun setPickedAiBackend(value: Boolean) {
        dataStore.edit { it[Keys.PICKED_AI_BACKEND] = value }
    }

    private fun MutablePreferences.requireReview(key: Preferences.Key<String>) {
        val policy = this[key]?.let(HealthContextPolicy::decode) ?: return
        if (!policy.reviewBeforeSend) this[key] = policy.copy(reviewBeforeSend = true).encode()
    }

    private fun MutablePreferences.resetCloudGrants() {
        requireReview(Keys.CHAT_HEALTH_POLICY)
        requireReview(Keys.COACH_HEALTH_POLICY)
        remove(Keys.TRAINING_CLOUD_CONSENT)
        remove(Keys.TRAINING_CLOUD_BACKEND)
    }

    private fun MutablePreferences.selectBackend(newBackend: RecognitionBackend) {
        if (newBackend != backend()) resetCloudGrants()
        this[Keys.BACKEND] = newBackend.raw
    }

    suspend fun setRecognitionBackend(b: RecognitionBackend) {
        dataStore.edit { it.selectBackend(b) }
    }
    suspend fun setSelectedModelId(id: String) {
        dataStore.edit { it[Keys.MODEL_ID] = id }
    }

    private fun MutablePreferences.saveModel(backend: RecognitionBackend, id: String) {
        val key = when (backend) {
            RecognitionBackend.Cloud -> Keys.GEMINI_MODEL
            RecognitionBackend.OpenAI -> Keys.OPENAI_MODEL
            RecognitionBackend.Anthropic -> Keys.ANTHROPIC_MODEL
            RecognitionBackend.Local -> Keys.MODEL_ID
            RecognitionBackend.XAI -> return // fixed text model
            RecognitionBackend.AICore -> error("System-managed model")
        }
        val selected = if (backend == RecognitionBackend.Cloud) GeminiCloudRecognizer.migrateRetiredModel(id) else id
        if (backend.isCloud) {
            // Also preserve IDs from before the picker existed or restored via settings sync.
            val custom = listOfNotNull(selected, modelId(key)).firstOrNull {
                it !in backend.catalogIds() && NativeCloudClient.isValidModelId(it)
            }
            if (custom != null) this[Keys.customId(backend)] = custom
        }
        this[key] = selected
    }

    /** Editing a model's preference must never change the destination or its health-data grants. */
    internal suspend fun setChatEffort(model: ChatModel, effort: ReasoningEffort) {
        require(supportsReasoning(model.backend, model.id))
        require(effort != ReasoningEffort.ExtraHigh || supportsExtraHigh(model.backend, model.id))
        dataStore.edit { it[Keys.effort(model.id)] = effort.name }
    }

    /** Revalidate the directory inside the same edit that switches the app and resets F06 grants. */
    internal suspend fun selectChatModel(
        model: ChatModel,
        effort: ReasoningEffort?,
        downloaded: () -> Set<String>,
    ) {
        dataStore.edit { prefs ->
            val local = if (model.backend == RecognitionBackend.Local) downloaded() else emptySet()
            val item = readSettings(prefs).chatModelDirectory(local).find(model)
            require(item != null && item.available)
            if (effort != null) {
                require(item.effort != null)
                prefs[Keys.effort(model.id)] = effort.normalizedFor(model.backend, model.id).name
            }
            prefs.saveModel(model.backend, model.id)
            prefs.selectBackend(model.backend)
        }
    }

    /** Null fields are unchanged. An empty key explicitly deletes the stored credential. */
    suspend fun setCloudProvider(
        backend: RecognitionBackend,
        key: String? = null,
        modelId: String? = null,
        select: Boolean = false,
        // Only onboarding submits a new key and its explicit confirmation in one edit.
        confirmGeminiPaid: Boolean = false,
    ) {
        val credential = when (backend) {
            RecognitionBackend.Cloud -> Keys.GEMINI_KEY
            RecognitionBackend.OpenAI -> Keys.OPENAI_KEY
            RecognitionBackend.Anthropic -> Keys.ANTHROPIC_KEY
            RecognitionBackend.XAI -> Keys.XAI_KEY
            else -> error("Expected a cloud provider")
        }
        require(key.isNullOrEmpty() || NativeCloudClient.isValidApiKey(key, backend))
        require(modelId == null || NativeCloudClient.isValidModelId(modelId))
        require(backend != RecognitionBackend.XAI || modelId == null || modelId == XaiConfig.TEXT_MODEL)
        require(!confirmGeminiPaid || (backend == RecognitionBackend.Cloud && !key.isNullOrEmpty()))
        dataStore.edit { prefs ->
            if (key != null) {
                if (key.isEmpty()) prefs.remove(credential) else {
                    val wrapped = protect(key)
                    check(KeystoreStringCipher.isEncrypted(wrapped))
                    prefs[credential] = wrapped
                }
                if (backend == RecognitionBackend.Cloud) {
                    prefs[Keys.GEMINI_PAID_CONFIRMED] = confirmGeminiPaid
                }
                if (backend == RecognitionBackend.XAI) {
                    // Keep advancing across deletion to invalidate outstanding tests and requests.
                    prefs[Keys.XAI_KEY_VERSION] = (prefs[Keys.XAI_KEY_VERSION] ?: 0L) + 1
                    if (prefs.backend() == backend) prefs.resetCloudGrants()
                }
            }
            if (modelId != null) prefs.saveModel(backend, modelId)
            if (select) prefs.selectBackend(backend)
        }
    }

    suspend fun setGeminiPaidConfirmed(confirmed: Boolean, expectedKey: String) {
        dataStore.edit { prefs ->
            check(expectedKey.isNotEmpty() && prefs.apiKey(Keys.GEMINI_KEY, RecognitionBackend.Cloud) == expectedKey)
            prefs[Keys.GEMINI_PAID_CONFIRMED] = confirmed
        }
    }

    /** Only request builders need the cleartext. Never substitute a newer credential. */
    internal suspend fun readXaiApiKey(version: Long): String {
        val prefs = dataStore.data.first()
        if (version <= 0L || prefs[Keys.XAI_KEY_VERSION] != version) return ""
        return prefs.apiKey(Keys.XAI_KEY, RecognitionBackend.XAI)
    }

    suspend fun setCoachVoiceSettings(settings: CoachVoiceSettings) {
        dataStore.edit { it[Keys.COACH_VOICE_MODE] = settings.mode.raw }
    }

    suspend fun setMaxNumTokens(v: Int) {
        dataStore.edit { it[Keys.MAX_NUM_TOKENS] = v.coerceIn(512, 8192) }
    }
    suspend fun setSystemPrompt(v: String) {
        dataStore.edit { it[Keys.SYSTEM_PROMPT] = protect(v) }
    }
    suspend fun setVisionBackendOverride(v: VisionBackendOverride) {
        dataStore.edit { it[Keys.VISION_OVERRIDE] = v.raw }
    }
    suspend fun setEnableSpeculativeDecoding(v: Boolean) {
        dataStore.edit { it[Keys.SPECULATIVE_DECODING] = v }
    }
    suspend fun setAllowDownloadOverCellular(v: Boolean) {
        dataStore.edit { it[Keys.ALLOW_CELLULAR_DOWNLOAD] = v }
    }
    suspend fun setDailyStepGoal(v: Int) {
        dataStore.edit { it[Keys.DAILY_STEP_GOAL] = v.coerceIn(2_000, 30_000) }
    }
    suspend fun setNotifyOnMedalUnlock(v: Boolean) {
        dataStore.edit { it[Keys.NOTIFY_MEDAL_UNLOCK] = v }
    }
    suspend fun setDidOfferNotificationPrompt(v: Boolean) {
        dataStore.edit { it[Keys.DID_OFFER_NOTIF_PROMPT] = v }
    }
    suspend fun setChatPersona(v: String) {
        dataStore.edit { it[Keys.CHAT_PERSONA] = protect(v) }
    }

    private fun Preferences.chatPolicy() = HealthContextPolicy.fromStored(
        HealthContextScope.Chat, this[Keys.CHAT_HEALTH_POLICY], this[Keys.CHAT_INCLUDE_RECORDS],
    )

    private fun MutablePreferences.writeChatPolicy(policy: HealthContextPolicy) {
        this[Keys.CHAT_HEALTH_POLICY] = policy.encode()
        this[Keys.CHAT_INCLUDE_RECORDS] = policy.enabledCategories.isNotEmpty()
    }

    suspend fun setHealthContextPolicy(
        scope: HealthContextScope,
        policy: HealthContextPolicy,
        expectedBackend: RecognitionBackend,
    ) {
        dataStore.edit { prefs ->
            check(prefs.backend() == expectedBackend)
            when (scope) {
                HealthContextScope.Chat -> prefs.writeChatPolicy(policy)
                HealthContextScope.Coach -> prefs[Keys.COACH_HEALTH_POLICY] = policy.encode()
            }
        }
    }

    /** Older callers only change Chat's master switch, preserving all other choices. */
    suspend fun setChatIncludeRecordsContext(v: Boolean) {
        dataStore.edit { it.writeChatPolicy(it.chatPolicy().copy(includeHealthContext = v)) }
    }

    suspend fun setTrainingCloudConsent(enabled: Boolean, expectedBackend: RecognitionBackend? = null) {
        dataStore.edit { prefs ->
            prefs.remove(Keys.TRAINING_CLOUD_CONSENT)
            if (enabled) {
                check(expectedBackend != null && expectedBackend.isCloud && expectedBackend == prefs.backend())
                prefs[Keys.TRAINING_CLOUD_BACKEND] = expectedBackend.raw
            } else {
                prefs.remove(Keys.TRAINING_CLOUD_BACKEND)
            }
        }
    }

    suspend fun setEnableCoach(v: Boolean) {
        dataStore.edit { it[Keys.ENABLE_COACH] = v }
    }
    suspend fun setReminderEnabled(v: Boolean) {
        dataStore.edit { it[Keys.REMINDER_ENABLED] = v }
    }
    suspend fun setReminderTime(hour: Int, minute: Int) {
        dataStore.edit {
            it[Keys.REMINDER_HOUR] = hour.coerceIn(0, 23)
            it[Keys.REMINDER_MINUTE] = minute.coerceIn(0, 59)
        }
    }
    suspend fun setReminderDaysMask(mask: Int) {
        dataStore.edit { it[Keys.REMINDER_DAYS_MASK] = mask and DayOfWeekMask.ALL }
    }
    suspend fun setWeeklyAerobicMinTarget(v: Int) {
        dataStore.edit { it[Keys.WEEKLY_AEROBIC_MIN] = v.coerceIn(60, 600) }
    }
    suspend fun setDailySodiumTargetMg(v: Int) {
        dataStore.edit { it[Keys.DAILY_SODIUM_MG] = v.coerceIn(1000, 4000) }
    }
    suspend fun setTargetSleepHours(v: Float) {
        require(v.isFinite()) { "Invalid sleep target" }
        dataStore.edit { it[Keys.TARGET_SLEEP_HOURS] = v.coerceIn(4f, 12f) }
    }
    suspend fun setGlucoseUnit(raw: String) {
        dataStore.edit { it[Keys.GLUCOSE_UNIT] = raw }
    }
    suspend fun setWeightUnit(raw: String) {
        dataStore.edit { it[Keys.WEIGHT_UNIT] = raw }
    }
    suspend fun setSleepTrackingEnabled(v: Boolean) {
        dataStore.edit { it[Keys.SLEEP_TRACKING] = v }
    }
    suspend fun setDietTrackingEnabled(v: Boolean) {
        dataStore.edit { it[Keys.DIET_TRACKING] = v }
    }
    suspend fun setUserNickname(v: String) {
        val sanitized = v.trim().take(MAX_NICKNAME_LEN)
        dataStore.edit { it[Keys.USER_NICKNAME] = protect(sanitized) }
    }
    suspend fun setAcceptedPolicyVersion(v: Int) {
        dataStore.edit { it[Keys.ACCEPTED_POLICY_VERSION] = v }
    }

    suspend fun setPrimaryGoal(v: PrimaryGoal) {
        dataStore.edit { it[Keys.PRIMARY_GOAL] = v.raw }
    }
    suspend fun setExperienceLevel(v: ExperienceLevel) {
        dataStore.edit { it[Keys.EXPERIENCE_LEVEL] = v.raw }
    }
    suspend fun setWeeklyAvailabilityDays(v: Int) {
        dataStore.edit { it[Keys.WEEKLY_AVAILABILITY_DAYS] = v.coerceIn(0, 7) }
    }
    suspend fun setTrainingStyle(v: TrainingStyle) {
        dataStore.edit { it[Keys.TRAINING_STYLE] = v.raw }
    }

    // ============================================================
    // Play Billing (Phase 3) — both device-local, NOT in settings sync.
    // [EntitlementStore] surfaces just these two to EntitlementManager.
    // ============================================================

    override val entitlementSnapshots: Flow<EntitlementSnapshot> = dataStore.data.map { prefs ->
        EntitlementSnapshot(
            lastKnownEntitlement = prefs[Keys.LAST_KNOWN_ENTITLEMENT] ?: "Free",
            debugPremiumOverride = prefs[Keys.DEBUG_PREMIUM_OVERRIDE],
        )
    }

    /** Cache the resolved tier so the manager can emit it on the next cold start. */
    override suspend fun setLastKnownEntitlement(raw: String) {
        dataStore.edit { it[Keys.LAST_KNOWN_ENTITLEMENT] = raw }
    }

    /** DEBUG-only paywall override: "premium" / "free" / null (=follow real). */
    suspend fun setDebugPremiumOverride(v: String?) {
        dataStore.edit {
            if (v == null) it.remove(Keys.DEBUG_PREMIUM_OVERRIDE) else it[Keys.DEBUG_PREMIUM_OVERRIDE] = v
        }
    }

    suspend fun setAppLockEnabled(v: Boolean) {
        dataStore.edit { it[Keys.APP_LOCK_ENABLED] = v }
    }
    suspend fun setAppLockTimeoutSeconds(v: Int) {
        dataStore.edit { it[Keys.APP_LOCK_TIMEOUT] = v.coerceIn(0, 600) }
    }

    /** Device-local live-map fallback toggle (black-screen safety net). */
    suspend fun setLiveMapUseCanvas(v: Boolean) {
        dataStore.edit { it[Keys.LIVE_MAP_USE_CANVAS] = v }
    }

    // ============================================================
    // Auto-backup (Google Drive) setters
    // ============================================================

    suspend fun setAutoBackupFrequency(v: AutoBackupFrequency) {
        dataStore.edit { it[Keys.AUTO_BACKUP_FREQ] = v.raw }
    }
    suspend fun setGoogleAccount(email: String, id: String) {
        dataStore.edit {
            it[Keys.GOOGLE_ACCOUNT_EMAIL] = email
            it[Keys.GOOGLE_ACCOUNT_ID] = id
        }
    }
    suspend fun clearGoogleAccount() {
        dataStore.edit {
            it.remove(Keys.GOOGLE_ACCOUNT_EMAIL)
            it.remove(Keys.GOOGLE_ACCOUNT_ID)
        }
    }
    /** Worker writes both timestamp + clears prior error on success. */
    suspend fun recordBackupSuccess(atMs: Long) {
        dataStore.edit {
            it[Keys.LAST_BACKUP_AT_MS] = atMs
            it[Keys.LAST_BACKUP_ERROR] = ""
            it[Keys.LAST_BACKUP_ERROR_AT_MS] = 0L
        }
    }
    /** Worker writes error text + timestamp on failure; leaves last-success untouched. */
    suspend fun recordBackupFailure(message: String, atMs: Long) {
        dataStore.edit {
            it[Keys.LAST_BACKUP_ERROR] = message
            it[Keys.LAST_BACKUP_ERROR_AT_MS] = atMs
        }
    }

    /**
     * Rewrite legacy plaintext sensitive free-text fields into their current
     * Keystore-wrapped form. App-lock controls the UI/DB gate; user secrets stay
     * wrapped by Android Keystore regardless of that setting.
     */
    suspend fun migrateSensitiveFields() {
        val sensitive = listOf(Keys.GEMINI_KEY, Keys.SYSTEM_PROMPT, Keys.CHAT_PERSONA, Keys.USER_NICKNAME)
        dataStore.edit { prefs ->
            for (k in sensitive) {
                val current = prefs[k] ?: continue
                prefs[k] = protect(reveal(current))
            }
        }
    }

    // ============================================================
    // Backup / SETTINGS_KV sync helpers
    // ============================================================
    //
    // snapshotKv() / applyKvSingle() / removeKv() 由 SettingsKvSyncMapper 呼叫,
    // 把 DataStore 變成可被 backup snapshot 攜帶的 type-erased KV map.
    //
    // API keys and provider selection stay local.
    // 敏感欄位(system prompt, chat persona, nickname) 在 snapshot
    // 時 reveal 為明文(AES-GCM 容器保護整體機密性);在 applyKvBatch 時走 protect
    // 重新包裝為目標裝置的 Keystore 加密格式.

    /**
     * 抓 DataStore 目前的非預設值,以鍵名 → [KvValue] 的形式回傳.
     * 預設值的鍵不會出現在輸出中(備份體積、跨版本 schema 兼容性).
     */
    suspend fun snapshotKv(): Map<String, KvValue> = snapshotKv(dataStore.data.first())

    private fun snapshotKv(prefs: Preferences): Map<String, KvValue> {
        val out = LinkedHashMap<String, KvValue>()

        // strings
        prefs[Keys.GUIDELINE]?.let { out[Keys.GUIDELINE.name] = KvValue.T(it) }
        prefs[Keys.APP_THEME_MODE]?.let { out[Keys.APP_THEME_MODE.name] = KvValue.T(it) }
        prefs[Keys.MODEL_ID]?.let { out[Keys.MODEL_ID.name] = KvValue.T(it) }
        for (key in listOf(Keys.GEMINI_MODEL, Keys.OPENAI_MODEL, Keys.ANTHROPIC_MODEL)) {
            prefs.modelId(key)?.takeIf(NativeCloudClient::isValidModelId)?.let { out[key.name] = KvValue.T(it) }
        }
        prefs[Keys.VISION_OVERRIDE]?.let { out[Keys.VISION_OVERRIDE.name] = KvValue.T(it) }
        prefs[Keys.PRIMARY_GOAL]?.let { out[Keys.PRIMARY_GOAL.name] = KvValue.T(it) }
        prefs[Keys.EXPERIENCE_LEVEL]?.let { out[Keys.EXPERIENCE_LEVEL.name] = KvValue.T(it) }
        prefs[Keys.TRAINING_STYLE]?.let { out[Keys.TRAINING_STYLE.name] = KvValue.T(it) }
        prefs[Keys.GLUCOSE_UNIT]?.let { out[Keys.GLUCOSE_UNIT.name] = KvValue.T(it) }
        prefs[Keys.WEIGHT_UNIT]?.let { out[Keys.WEIGHT_UNIT.name] = KvValue.T(it) }
        prefs[Keys.CHAT_HEALTH_POLICY]?.let { out[Keys.CHAT_HEALTH_POLICY.name] = KvValue.T(it) }
        prefs[Keys.COACH_HEALTH_POLICY]?.let { out[Keys.COACH_HEALTH_POLICY.name] = KvValue.T(it) }
        // Auto-backup frequency is the only auto-backup key that's portable
        // across devices — restoring on a new phone should remember the user's
        // preferred cadence even though the Google account link must be redone.
        prefs[Keys.AUTO_BACKUP_FREQ]?.let { out[Keys.AUTO_BACKUP_FREQ.name] = KvValue.T(it) }

        // sensitive strings — reveal to plaintext for backup; AES-GCM container
        // protects the snapshot file as a whole.
        prefs[Keys.SYSTEM_PROMPT]?.let {
            val plain = reveal(it)
            if (plain.isNotEmpty()) out[Keys.SYSTEM_PROMPT.name] = KvValue.T(plain)
        }
        prefs[Keys.CHAT_PERSONA]?.let {
            val plain = reveal(it)
            if (plain.isNotEmpty()) out[Keys.CHAT_PERSONA.name] = KvValue.T(plain)
        }
        prefs[Keys.USER_NICKNAME]?.let {
            val plain = reveal(it)
            if (plain.isNotEmpty()) out[Keys.USER_NICKNAME.name] = KvValue.T(plain)
        }

        // booleans
        prefs[Keys.HC]?.let { out[Keys.HC.name] = KvValue.B(it) }
        prefs[Keys.ONBOARD]?.let { out[Keys.ONBOARD.name] = KvValue.B(it) }
        prefs[Keys.SKIPPED_GOOGLE_LINK]?.let { out[Keys.SKIPPED_GOOGLE_LINK.name] = KvValue.B(it) }
        prefs[Keys.MODEL_DOWNLOADED]?.let { out[Keys.MODEL_DOWNLOADED.name] = KvValue.B(it) }
        prefs[Keys.SPECULATIVE_DECODING]?.let { out[Keys.SPECULATIVE_DECODING.name] = KvValue.B(it) }
        prefs[Keys.ALLOW_CELLULAR_DOWNLOAD]?.let { out[Keys.ALLOW_CELLULAR_DOWNLOAD.name] = KvValue.B(it) }
        prefs[Keys.NOTIFY_MEDAL_UNLOCK]?.let { out[Keys.NOTIFY_MEDAL_UNLOCK.name] = KvValue.B(it) }
        prefs[Keys.DID_OFFER_NOTIF_PROMPT]?.let { out[Keys.DID_OFFER_NOTIF_PROMPT.name] = KvValue.B(it) }
        prefs[Keys.CHAT_INCLUDE_RECORDS]?.let { out[Keys.CHAT_INCLUDE_RECORDS.name] = KvValue.B(it) }
        prefs[Keys.ENABLE_COACH]?.let { out[Keys.ENABLE_COACH.name] = KvValue.B(it) }
        prefs[Keys.REMINDER_ENABLED]?.let { out[Keys.REMINDER_ENABLED.name] = KvValue.B(it) }
        prefs[Keys.SLEEP_TRACKING]?.let { out[Keys.SLEEP_TRACKING.name] = KvValue.B(it) }
        prefs[Keys.DIET_TRACKING]?.let { out[Keys.DIET_TRACKING.name] = KvValue.B(it) }
        // App-lock is device-local; restoring a backup must not change it.

        // ints
        prefs[Keys.MAX_NUM_TOKENS]?.let { out[Keys.MAX_NUM_TOKENS.name] = KvValue.I(it) }
        prefs[Keys.DAILY_STEP_GOAL]?.let { out[Keys.DAILY_STEP_GOAL.name] = KvValue.I(it) }
        prefs[Keys.REMINDER_HOUR]?.let { out[Keys.REMINDER_HOUR.name] = KvValue.I(it) }
        prefs[Keys.REMINDER_MINUTE]?.let { out[Keys.REMINDER_MINUTE.name] = KvValue.I(it) }
        prefs[Keys.REMINDER_DAYS_MASK]?.let { out[Keys.REMINDER_DAYS_MASK.name] = KvValue.I(it) }
        prefs[Keys.WEEKLY_AEROBIC_MIN]?.let { out[Keys.WEEKLY_AEROBIC_MIN.name] = KvValue.I(it) }
        prefs[Keys.DAILY_SODIUM_MG]?.let { out[Keys.DAILY_SODIUM_MG.name] = KvValue.I(it) }
        prefs[Keys.ACCEPTED_POLICY_VERSION]?.let { out[Keys.ACCEPTED_POLICY_VERSION.name] = KvValue.I(it) }
        prefs[Keys.WEEKLY_AVAILABILITY_DAYS]?.let { out[Keys.WEEKLY_AVAILABILITY_DAYS.name] = KvValue.I(it) }

        // floats
        prefs[Keys.TARGET_SLEEP_HOURS]?.let { out[Keys.TARGET_SLEEP_HOURS.name] = KvValue.F(it) }

        return out
    }

    /**
     * 寫入單一鍵的值(來自備份匯入). 鍵名用 [Keys] 內的 name 字串對應.
     * 敏感字串會走 [protect] 重新加密;其他直接寫.
     * 未知鍵安靜忽略(跨版本 forward-compat).
     */
    suspend fun applyKvSingle(keyName: String, value: KvValue) {
        val normalized = PortableSettingsPolicy.normalize(keyName, value) ?: return
        applyKvBatch(mapOf(keyName to normalized))
    }

    suspend fun removeKv(keyName: String) {
        if (PortableSettingsPolicy.allows(keyName)) applyKvBatch(mapOf(keyName to null))
    }

    /**
     * One edit for the whole portable batch. Null means reset to default.
     * Check the original values inside DataStore's serialized edit, so even a
     * delayed retry cannot overwrite intervening changes to the affected keys.
     */
    internal suspend fun applyKvBatch(
        changes: Map<String, KvValue?>,
        expectedFingerprint: String? = null,
    ) {
        if (changes.isEmpty()) return
        require(changes.all { (key, value) ->
            PortableSettingsPolicy.allows(key) &&
                (value == null || PortableSettingsPolicy.normalize(key, value) == value)
        })
        dataStore.edit { prefs ->
            if (expectedFingerprint != null) {
                val current = snapshotKv(prefs).filterKeys { it in changes }
                check(PortableSettingsPolicy.fingerprint(current) == expectedFingerprint) {
                    "Portable settings changed during restore"
                }
            }
            // A legacy switch can re-enable a previously disabled Chat policy.
            if (Keys.CHAT_INCLUDE_RECORDS.name in changes) prefs.requireReview(Keys.CHAT_HEALTH_POLICY)
            for ((key, value) in changes) {
                when (value) {
                    null -> prefs.asMap().keys.firstOrNull { it.name == key }?.let { prefs.remove(it) }
                    is KvValue.B -> prefs[booleanPreferencesKey(key)] = value.value
                    is KvValue.I -> prefs[intPreferencesKey(key)] = value.value
                    is KvValue.F -> prefs[floatPreferencesKey(key)] = value.value
                    is KvValue.T -> prefs[stringPreferencesKey(key)] =
                        if (PortableSettingsPolicy.isSensitive(key)) protect(value.value) else value.value
                    is KvValue.L -> error("Unsupported portable setting type")
                }
            }
        }
    }

    companion object {
        const val MAX_NICKNAME_LEN: Int = 20
    }
}
