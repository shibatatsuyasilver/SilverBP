package com.silverbp.android.settings

import com.silverbp.android.backup.auto.AutoBackupFrequency
import com.silverbp.android.chat.HealthContextPolicy
import com.silverbp.android.chat.HealthContextScope
import com.silverbp.android.chat.activeChatModel
import com.silverbp.android.chat.chatEffortFor
import com.silverbp.android.coach.DayOfWeekMask
import com.silverbp.android.core.HypertensionGuideline
import com.silverbp.android.recognition.GeminiCloudRecognizer
import com.silverbp.android.recognition.ModelCatalog
import com.silverbp.android.recognition.NativeCloudClient
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.VisionBackendOverride
import com.silverbp.android.recognition.XaiConfig

data class UserSettings(
    val guideline: HypertensionGuideline = HypertensionGuideline.Taiwan2022,
    /** App color theme. Defaults to Dark — the app is dark-first. */
    val appThemeMode: AppThemeMode = AppThemeMode.Dark,
    val enableHealthConnect: Boolean = false,
    val didOnboard: Boolean = false,
    /**
     * True once the user chose 「稍後再說」 on the first-launch Google sign-in gate
     * (or unlinked from Backup). Lets [com.silverbp.android.ui.nav.AppNavHost]
     * release HOME without a linked account — auto-backup simply stays off until
     * the user links one from the Backup screen.
     */
    val skippedGoogleLink: Boolean = false,
    val modelDownloaded: Boolean = false,
    /**
     * True once the user has been through the first-launch AI backend picker
     * ([com.silverbp.android.ui.onboarding.OnboardingModelScreen]). Gates that
     * one-time screen in [com.silverbp.android.ui.nav.AppNavHost]; the escape
     * hatch ("type readings myself") also sets it so the picker never re-fires.
     */
    val pickedAiBackend: Boolean = false,

    /** Device-local provider for all AI requests. The persisted "cloud" value means Gemini. */
    val recognitionBackend: RecognitionBackend = RecognitionBackend.Local,
    /** Local model id (matches one of [ModelCatalog.variants]). */
    val selectedModelId: String = ModelCatalog.default.id,
    /** Google AI Studio API key for the cloud route. Keystore-wrapped at rest. */
    val geminiApiKey: String = "",
    /** Explicit attestation for the current key, independent of all data sharing grants. */
    val geminiPaidConfirmed: Boolean = false,
    /** Gemini API model ID, including custom and previously saved models. */
    val geminiModel: String = GeminiCloudRecognizer.DEFAULT_MODEL,
    /** Each provider has its own device-local, Keystore-wrapped key. */
    val openAiApiKey: String = "",
    val openAiModel: String = NativeCloudClient.DEFAULT_OPENAI_MODEL,
    val anthropicApiKey: String = "",
    val anthropicModel: String = NativeCloudClient.DEFAULT_ANTHROPIC_MODEL,
    /** Zero means no saved credential. The key itself stays outside observable settings. */
    val xaiKeyVersion: Long = 0,
    /** Last custom ID per provider remains selectable after switching to a catalog model. */
    val customModels: Map<RecognitionBackend, String> = emptyMap(),
    /** Built-in reasoning models have distinct IDs. Unknown custom IDs never receive these controls. */
    val chatEfforts: Map<String, ReasoningEffort> = emptyMap(),
    val coachVoice: CoachVoiceSettings = CoachVoiceSettings(),

    /** LiteRT-LM KV-cache budget. Discrete options exposed in Settings: 1024 / 1536 / 2048 / 3072 / 4096. */
    val maxNumTokens: Int = 2048,
    /** User-edited OCR system prompt; blank → fall back to [com.silverbp.android.recognition.BpPrompt.defaultSystem]. */
    val systemPrompt: String = "",

    /**
     * Advanced override for which backend the LiteRT-LM vision encoder runs on.
     * [VisionBackendOverride.Auto] (default) defers to
     * [com.silverbp.android.recognition.DeviceCapabilities.recommendedVisionBackend]
     * and retries CPU if GPU init fails. Explicit values skip auto-detect.
     */
    val visionBackendOverride: VisionBackendOverride = VisionBackendOverride.Auto,

    /**
     * Enables LiteRT-LM v0.11.0 Multi-Token Prediction (MTP) speculative
     * decoding for variants whose .litertlm file ships MTP heads
     * ([com.silverbp.android.recognition.ModelVariant.supportsSpeculativeDecoding]).
     * Default ON (~2x decode speedup on mobile GPUs); flip OFF here for
     * compatibility debugging. Read at engine init only — toggling requires
     * `ModelBootstrap.reloadCurrentVariant`.
     */
    val enableSpeculativeDecoding: Boolean = true,

    /**
     * When true, the multi-GB model download is allowed to run over a metered
     * (mobile-data) network instead of Wi-Fi only. Default OFF — downloads are
     * gated to unmetered networks ([com.silverbp.android.recognition.ModelDownloadWorker])
     * exactly as before. The UI still shows a per-download confirmation before
     * spending mobile data even when this is on.
     */
    val allowDownloadOverCellular: Boolean = false,

    /** Daily step target used as the streak medal threshold. Tunable in Settings. */
    val dailyStepGoal: Int = 8000,
    /** When true, surface a system notification on medal unlock (perm-gated). */
    val notifyOnMedalUnlock: Boolean = true,
    /**
     * Internal flag — true once the in-app banner has prompted the user about
     * notification permission. Prevents re-asking after a denial.
     */
    val didOfferNotificationPrompt: Boolean = false,

    /**
     * User-edited chat persona. Blank → fall back to
     * [com.silverbp.android.ui.chat.CHAT_SYSTEM_PERSONA]. Applies on the next
     * sent turn — no model reload needed.
     */
    val chatPersona: String = "",
    val chatHealthPolicy: HealthContextPolicy = HealthContextPolicy.defaults(HealthContextScope.Chat),
    val coachHealthPolicy: HealthContextPolicy = HealthContextPolicy.defaults(HealthContextScope.Coach),
    /** Device-local opt-in, separate from both cloud recognition and Coach record access. */
    val trainingCloudConsent: Boolean = false,

    /**
     * Master toggle for the lifestyle Coach feature. When false the Coach tab
     * is hidden from the bottom navigation. Other Coach plumbing (workers,
     * anomaly watcher) inspects this flag before posting notifications.
     */
    val enableCoach: Boolean = true,

    /**
     * Daily coach reminder. Defaults reproduce the legacy hardcoded behaviour
     * (every day at 07:00) so existing users see no change.
     *  - [reminderEnabled]: master switch for the daily task notification.
     *  - [reminderHour] / [reminderMinute]: wall-clock firing time.
     *  - [reminderDaysMask]: ISO-day mask (see [DayOfWeekMask]) of weekdays to
     *    fire on. The worker still runs daily but no-ops on excluded days.
     */
    val reminderEnabled: Boolean = true,
    val reminderHour: Int = 7,
    val reminderMinute: Int = 0,
    val reminderDaysMask: Int = DayOfWeekMask.ALL,

    /** Weekly aerobic-minute target (WHO 2020 default). Used by [com.silverbp.android.coach.CoachEngine]. */
    val weeklyAerobicMinTarget: Int = 150,
    /** Daily sodium ceiling in mg (AHA default 2000). */
    val dailySodiumTargetMg: Int = 2000,
    /** Daily sleep target in hours (NSF: 7–8 h). */
    val targetSleepHours: Float = 7.0f,

    /**
     * Preferred blood-glucose display/entry unit (v19). Raw value of
     * [com.silverbp.android.core.GlucoseUnit] — "mgdl" (default, Taiwan glucose
     * meters' mainstream) or "mmol". Storage is always canonical mg/dL; this
     * drives how values are shown and the default unit when entering a reading.
     */
    val glucoseUnit: String = "mgdl",

    /**
     * Preferred body-weight display/entry unit. Raw value of
     * [com.silverbp.android.core.WeightUnit] — "kg" (default, canonical) or "lb".
     * Storage is always canonical kg; this drives how values are shown and the
     * default unit when entering a reading.
     */
    val weightUnit: String = "kg",

    /** Opt-in: read sleep duration from Health Connect. Off by default — user must grant the perm. */
    val sleepTrackingEnabled: Boolean = false,
    /** Opt-in: read nutrition (sodium) from Health Connect. */
    val dietTrackingEnabled: Boolean = false,

    /**
     * How the coach should address the user (e.g. 阿公 / 王先生 / 小明 / 你).
     * Blank = no nickname; the coach will not address the user by name.
     * Captured in onboarding ([com.silverbp.android.ui.onboarding.OnboardingNicknameScreen])
     * and editable later in Settings. AI use requires identifier permission in the relevant scope.
     */
    val userNickname: String = "",

    /**
     * Privacy policy version the user last accepted. Compared against
     * [com.silverbp.android.legal.CURRENT_PRIVACY_POLICY_VERSION] in the
     * onboarding gate ([com.silverbp.android.ui.nav.AppNavHost]) — when the
     * stored value is lower (or 0 for a fresh install) the user is sent back
     * to the consent step. Bump the constant when policy text changes.
     */
    val acceptedPolicyVersion: Int = 0,

    /**
     * Opt-in app-lock + at-rest encryption. When true the Room DB is
     * SQLCipher-encrypted and the UI requires biometric / device-credential
     * unlock after the app has been backgrounded longer than
     * [appLockTimeoutSeconds]. Sensitive settings are Keystore-wrapped
     * regardless of this toggle. Default off — enabling runs an
     * irreversible-feeling (but reversible) DB migration. The actual
     * "is the DB encrypted" source of truth is the Keystore-backed
     * [com.silverbp.android.security.DbKeyStore] marker; this flag drives the
     * UI gate + Settings row and is kept in lock-step with it.
     */
    val appLockEnabled: Boolean = false,
    /** Grace period before a foregrounded app re-locks. 60 s default (elderly-friendly). */
    val appLockTimeoutSeconds: Int = 60,

    /**
     * Auto-backup cadence to Google Drive (appDataFolder).
     * [AutoBackupFrequency.Off] means the user has not opted into auto-backup
     * (or has turned it off again); the manual export/import flow remains
     * available regardless.
     */
    val autoBackupFrequency: AutoBackupFrequency = AutoBackupFrequency.Off,
    /** Linked Google account email; blank when none. UI shows this in the account row. */
    val googleAccountEmail: String = "",
    /**
     * Stable Google account identifier (sub claim). Persisted alongside the
     * email because emails can change; the scheduler authorizes with this id
     * to make sure we keep targeting the same Drive even after a rename.
     */
    val googleAccountId: String = "",
    /** Epoch ms of the last successful upload, 0 when no backup has succeeded yet. */
    val lastBackupAtMs: Long = 0L,
    /** Last failure message; blank when last attempt succeeded (or none yet). */
    val lastBackupError: String = "",
    /** Epoch ms of the last failure, 0 when no failure has been recorded. */
    val lastBackupErrorAtMs: Long = 0L,

    /**
     * Goal profile captured during onboarding (Phase 4) and read by
     * [com.silverbp.android.coach.CoachEngine] to shape the weekly plan.
     * Enum-backed fields store the enum raw ([com.silverbp.android.settings.PrimaryGoal] etc.);
     * "" / 0 mean unset, so pre-existing users keep the engine defaults.
     */
    val primaryGoal: String = "",
    val experienceLevel: String = "",
    /** Preferred exercise days/week; 0 = unset → engine falls back to its default cadence. */
    val weeklyAvailabilityDays: Int = 0,
    val trainingStyle: String = "",

    /**
     * Last-known subscription tier, cached so [com.silverbp.android.billing.EntitlementManager]
     * can emit *immediately* on cold start (no flicker, no offline lock-out)
     * before the live Play query lands. Stored as the [com.silverbp.android.billing.Entitlement]
     * name string ("Free"/"Premium"); "Free" is the safe default. Device-local —
     * deliberately NOT carried in settings sync (each device resolves its own
     * Play account), mirroring [com.silverbp.android.core.member.CurrentMemberStore].
     */
    val lastKnownEntitlement: String = "Free",

    /**
     * DEBUG-only paywall override. "premium" / "free" force [EntitlementManager.isPremium]
     * regardless of the real Play entitlement; null = follow real. Lets us demo
     * the paywall locally without published Play products even while
     * PREMIUM_ENFORCED is false. Device-local; never synced; ignored in release
     * builds. See the DEBUG card in SettingsScreen.
     */
    val debugPremiumOverride: String? = null,

    /**
     * Device-local rendering fallback for the live exercise map: when true the
     * session screen draws the GL-free
     * [com.silverbp.android.ui.exercise.RouteCanvasMap] instead of the Google
     * Maps live map. It is the safety net for the new-renderer black-screen bug
     * on some GPUs/ROMs (vivo / Android 16 / Adreno) — a user who hits the black
     * map flips the in-session toggle once and the choice sticks across sessions.
     * Deliberately NOT carried in settings sync (the bug is device-specific),
     * mirroring [lastKnownEntitlement].
     */
    val liveMapUseCanvas: Boolean = false,
) {
    // Never include keys, prompts, identifiers or health settings in diagnostic output.
    override fun toString(): String = "UserSettings(redacted)"

    val chatReasoningEffort: ReasoningEffort get() = chatEffortFor(activeChatModel) ?: ReasoningEffort.Low

    val xaiKeyConfigured: Boolean get() = xaiKeyVersion > 0
    internal val activeXaiKeyVersion: Long get() = if (recognitionBackend == RecognitionBackend.XAI) xaiKeyVersion else 0
    val xaiModel: String get() = XaiConfig.TEXT_MODEL

    /** Independent of the active text provider. Calls will still need per-call consent. */
    val coachVoiceEligible: Boolean get() = xaiKeyConfigured

    /** Legacy readers see the effective Chat switch. The policy remains the only source of truth. */
    val chatIncludeRecordsContext: Boolean get() = chatHealthPolicy.enabledCategories.isNotEmpty()

    fun healthPolicy(scope: HealthContextScope): HealthContextPolicy = when (scope) {
        HealthContextScope.Chat -> chatHealthPolicy
        HealthContextScope.Coach -> coachHealthPolicy
    }

    // Do not use a stale key if credentials were removed or a different account was selected.
    internal fun sameCloudProvider(other: UserSettings): Boolean =
        recognitionBackend == other.recognitionBackend && when (recognitionBackend) {
            RecognitionBackend.Cloud -> geminiApiKey == other.geminiApiKey && geminiModel == other.geminiModel &&
                geminiPaidConfirmed == other.geminiPaidConfirmed
            RecognitionBackend.OpenAI -> openAiApiKey == other.openAiApiKey && openAiModel == other.openAiModel
            RecognitionBackend.Anthropic ->
                anthropicApiKey == other.anthropicApiKey && anthropicModel == other.anthropicModel
            RecognitionBackend.XAI -> xaiKeyVersion == other.xaiKeyVersion
            RecognitionBackend.Local, RecognitionBackend.AICore -> false
        }
}
