package com.silverbp.android.di

import android.content.Context
import com.silverbp.android.achievements.AchievementStore
import com.silverbp.android.achievements.StepBaselineStore
import com.silverbp.android.analytics.MeasurementCoverageRepository
import com.silverbp.android.analytics.toBpSession
import com.silverbp.android.chat.ChatRepository
import com.silverbp.android.coach.BpAnomalyWatcher
import com.silverbp.android.coach.BpWorkoutAssociationRepository
import com.silverbp.android.coach.CoachEngine
import com.silverbp.android.coach.CoachNarrator
import com.silverbp.android.coach.CoachRepository
import com.silverbp.android.training.TrainingRepository
import com.silverbp.android.training.TrainingAnalytics
import com.silverbp.android.training.TrainingRoutines
import com.silverbp.android.training.WeeklyTrainingCoordinator
import kotlinx.coroutines.launch
import com.silverbp.android.coach.MedicationHistoryRepository
import com.silverbp.android.coach.MedicationReminderScheduler
import com.silverbp.android.coach.MedicationRepository
import com.silverbp.android.coach.TodayExerciseTaskGenerator
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.GlucoseRepository
import com.silverbp.android.core.WeightRepository
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.toDomain
import com.silverbp.android.core.measurement.BpSessionRepository
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.exchange.CsvStore
import com.silverbp.android.exchange.RoomCsvStore
import com.silverbp.android.exercise.ExerciseController
import com.silverbp.android.exercise.ExerciseRepository
import com.silverbp.android.exercise.ExerciseSessionLiveStore
import com.silverbp.android.exercise.SessionCheckpointStore
import com.silverbp.android.exercise.HealthConnectExerciseBridge
import com.silverbp.android.exercise.StepCounterReader
import com.silverbp.android.health.HealthConnectBpBridge
import com.silverbp.android.health.HealthConnectGlucoseBridge
import com.silverbp.android.health.HealthConnectWeightBridge
import com.silverbp.android.health.HealthConnectBridge
import com.silverbp.android.health.HealthConnectNutritionBridge
import com.silverbp.android.nutrition.MealTemplateRepository
import com.silverbp.android.nutrition.NutritionRepository
import com.silverbp.android.recognition.ModelLoadStatus
import com.silverbp.android.security.DbKeyStore
import com.silverbp.android.security.LockManager
import com.silverbp.android.settings.UserSettingsRepository
import com.silverbp.android.strength.ExerciseLibraryRepository
import com.silverbp.android.strength.StrengthCheckpointStore
import com.silverbp.android.strength.WorkoutTemplateRepository
import com.silverbp.android.strength.StrengthSeed
import com.silverbp.android.strength.StrengthWorkoutLiveStore
import com.silverbp.android.strength.StrengthWorkoutRepository
import com.silverbp.android.ui.history.DataRangeFilterStore
import com.silverbp.android.backup.BackupManager
import com.silverbp.android.backup.auto.AutoBackupScheduler
import com.silverbp.android.backup.auto.GoogleAuthClient
import com.silverbp.android.backup.auto.GoogleDriveBackupClient
import com.silverbp.android.billing.BillingClientWrapper
import com.silverbp.android.billing.EntitlementManager
import com.silverbp.android.sync.HlcClockStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import com.silverbp.android.sync.AchievementSyncMapper
import com.silverbp.android.sync.BpReadingSyncMapper
import com.silverbp.android.sync.GlucoseReadingSyncMapper
import com.silverbp.android.sync.WeightReadingSyncMapper
import com.silverbp.android.sync.BpWorkoutAssociationSyncMapper
import com.silverbp.android.sync.ChatMessageSyncMapper
import com.silverbp.android.sync.ChatSessionSyncMapper
import com.silverbp.android.sync.CoachPlanSyncMapper
import com.silverbp.android.sync.CoachTaskSyncMapper
import com.silverbp.android.sync.DailyStepLogSyncMapper
import com.silverbp.android.sync.DietCheckSyncMapper
import com.silverbp.android.sync.ExerciseCatalogItemSyncMapper
import com.silverbp.android.sync.FoodLogSyncMapper
import com.silverbp.android.sync.SetLogSyncMapper
import com.silverbp.android.sync.StrengthWorkoutSessionSyncMapper
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.SleepLogSyncMapper
import com.silverbp.android.sync.ExerciseSessionSyncMapper
import com.silverbp.android.sync.MedicationDoseSyncMapper
import com.silverbp.android.sync.MedicationRevisionSyncMapper
import com.silverbp.android.sync.MedicationScheduleSyncMapper
import com.silverbp.android.sync.MedicationSyncMapper
import com.silverbp.android.sync.MemberSyncMapper
import com.silverbp.android.sync.RoutePointSyncMapper
import com.silverbp.android.sync.RoomLocalSyncWriter
import com.silverbp.android.sync.SyncCoordinator
import com.silverbp.android.sync.TrainingSyncMappers
import com.silverbp.android.sync.pairing.PairingKeyStore

/**
 * Hand-rolled DI. Database-dependent services belong to one database generation;
 * after a cipher migration their accessors rebuild them with the current database.
 * Non-database services retain their application-scoped identity.
 * Replace with Hilt once the Hilt Gradle
 * plugin catches up to AGP 9.
 */
object ServiceLocator {
    private val syncModule by lazy { SyncModule(this) }
    private val backupModule by lazy { BackupModule(this) }
    private val careModule by lazy { CareModule(this) }

    @Volatile private var appCtx: Context? = null

    fun init(context: Context) {
        appCtx = context.applicationContext
    }

    val context: Context
        get() = appCtx ?: error("ServiceLocator not initialised — did SilverBpApplication.onCreate run?")

    /**
     * Keystore-wrapped SQLCipher passphrase + "is the DB encrypted" marker.
     * Constructed before [database] is first touched; the marker decides
     * whether Room opens the file with a cipher key. Also used by the
     * opt-in/opt-out migration and the Settings toggle.
     */
    val dbKeyStore: DbKeyStore by lazy { DbKeyStore.create(context) }

    /** Process-wide app-lock UI state for the opt-in biometric gate. */
    val lockManager: LockManager by lazy { LockManager() }

    /**
     * Process-lifetime scope for「必須跑完」的背景工作(例如備份還原).
     * 跟 viewModelScope 不同,使用者離開畫面不會取消正在進行的工作.
     */
    val applicationScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    val database: SilverBpDatabase
        get() = SilverBpDatabase.get(context)

    val careGrantRepository: com.silverbp.android.care.CareGrantRepository
        get() = careModule.careGrantRepository

    internal val careDashboardRepository: com.silverbp.android.care.CareDashboardRepository
        get() = careModule.careDashboardRepository

    /** Member (family) profiles + the single-owner invariant; anchor for the HC mirror guard. */
    val memberRepository: MemberRepository by SilverBpDatabase.generationLazy {
        val db = database
        MemberRepository(
            db.memberDao(),
            localSyncWriter,
            inTransaction = { block -> db.withGatedTransaction { block() } },
        )
    }

    /**
     * Currently-selected member, persisted device-locally (NOT in settings sync).
     * Falls back to the owner when unset; survives process death.
     */
    val currentMemberStore: CurrentMemberStore by SilverBpDatabase.generationLazy {
        CurrentMemberStore(context, memberRepository)
    }

    /**
     * Shared in-memory date-range filter for the Data hub, so the 紀錄 and 分析
     * segments stay in sync ("連動共用"). In-memory (not persisted), mirroring the
     * previously non-persisted 紀錄 filter.
     */
    val dataRangeFilterStore: DataRangeFilterStore by lazy { DataRangeFilterStore() }

    val csvStore: CsvStore by SilverBpDatabase.generationLazy {
        RoomCsvStore(database, localSyncWriter)
    }

    val bpRepository: BpRepository by SilverBpDatabase.generationLazy {
        val db = database
        BpRepository(
            dao = db.bpDao(),
            inTransaction = { block -> db.withGatedTransaction { block() } },
            members = memberRepository,
            healthConnect = healthConnectBpBridge,
            // Coarse gate: only mirror to Health Connect when the user has the
            // integration switched on. The bridge still independently checks
            // the BP write permission before inserting.
            healthConnectEnabled = { userSettings.flow.first().enableHealthConnect },
            localSync = localSyncWriter,
        )
    }

    val bpSessionRepository: BpSessionRepository by SilverBpDatabase.generationLazy {
        val bp = bpRepository
        BpSessionRepository(bp::observeSession, bp::observeOpenSession, bp::endSession)
    }

    /**
     * Blood-glucose readings (v19), member-scoped with the same owner-only
     * Health Connect mirror guard as [bpRepository]. The mirror writes a
     * [androidx.health.connect.client.records.BloodGlucoseRecord] via
     * [healthConnectGlucoseBridge]; the bridge independently checks the glucose
     * write permission, and the owner-only guard lives in the repository.
     */
    val glucoseRepository: GlucoseRepository by SilverBpDatabase.generationLazy {
        GlucoseRepository(
            dao = database.glucoseDao(),
            members = memberRepository,
            healthConnect = healthConnectGlucoseBridge,
            healthConnectEnabled = { userSettings.flow.first().enableHealthConnect },
            localSync = localSyncWriter,
        )
    }

    /**
     * Body-weight readings (kg canonical), member-scoped with the same owner-only
     * Health Connect mirror guard as [glucoseRepository]. The mirror writes a
     * [androidx.health.connect.client.records.WeightRecord] via
     * [healthConnectWeightBridge]; the bridge independently checks the weight
     * write permission, and the owner-only guard lives in the repository.
     */
    val weightRepository: WeightRepository by SilverBpDatabase.generationLazy {
        WeightRepository(
            dao = database.weightDao(),
            members = memberRepository,
            healthConnect = healthConnectWeightBridge,
            healthConnectEnabled = { userSettings.flow.first().enableHealthConnect },
            localSync = localSyncWriter,
        )
    }

    val measurementCoverageRepository: MeasurementCoverageRepository by SilverBpDatabase.generationLazy {
        MeasurementCoverageRepository(
            bpRepository::observeRange,
            glucoseRepository::observeRange,
            weightRepository::observeRange,
        )
    }

    val chatRepository: ChatRepository by SilverBpDatabase.generationLazy { ChatRepository(database.chatDao(), context.cacheDir) }

    val nutritionRepository: NutritionRepository by SilverBpDatabase.generationLazy {
        val db = database
        NutritionRepository(
            dao = db.foodLogDao(),
            dietDao = db.dietDao(),
            inTransaction = { block -> db.withGatedTransaction { block() } },
            healthConnect = healthConnectNutritionBridge,
            healthConnectEnabled = { userSettings.flow.first().enableHealthConnect },
            localSync = localSyncWriter,
        )
    }

    val mealTemplateRepository: MealTemplateRepository by lazy {
        MealTemplateRepository(context.noBackupFilesDir.resolve("meal-templates.json"))
    }

    val userSettings: UserSettingsRepository by lazy { UserSettingsRepository(context) }

    // ============================================================
    // Play Billing (Phase 3) — subscription + entitlement resolution.
    // ============================================================

    /**
     * Wraps the Play [com.android.billingclient.api.BillingClient] for the single
     * "silverbp_premium" sub. Uses [applicationScope] so an in-flight
     * acknowledge/refresh outlives any UI scope. Degrades to empty results on the
     * emulator (no products) — never crashes.
     */
    val billingClient: BillingClientWrapper by lazy {
        BillingClientWrapper(context, applicationScope)
    }

    /**
     * Single source of truth for premium gating. Gates call [EntitlementManager.isPremium];
     * Settings reads [EntitlementManager.entitlement] for the real sub status.
     * With BuildConfig.PREMIUM_ENFORCED=false (beta) isPremium() is always true
     * unless a DEBUG override is set.
     */
    val entitlementManager: EntitlementManager by lazy {
        EntitlementManager(
            gateway = billingClient,
            settings = userSettings,
            scope = applicationScope,
        )
    }

    val modelLoadStatus: ModelLoadStatus by lazy { ModelLoadStatus() }

    val healthConnectExerciseBridge: HealthConnectExerciseBridge by lazy {
        HealthConnectExerciseBridge(context)
    }

    val healthConnectBridge: HealthConnectBridge by lazy { HealthConnectBridge(context) }

    val healthConnectBpBridge: HealthConnectBpBridge by lazy { HealthConnectBpBridge(context) }

    /** Owner-only one-way mirror of glucose readings to Health Connect (v19). */
    val healthConnectGlucoseBridge: HealthConnectGlucoseBridge by lazy {
        HealthConnectGlucoseBridge(context)
    }

    /**
     * Owner-only mirror of body-weight readings to Health Connect (v20), plus the
     * read-back import path for smart-scale / foreign WeightRecords. The import
     * de-dup uses the weight DAO's existing hcRecordIds so a re-sync never
     * duplicates rows we already hold.
     */
    val healthConnectWeightBridge: HealthConnectWeightBridge by lazy {
        HealthConnectWeightBridge(
            context,
            knownHcRecordIds = {
                database.weightDao().getAll().mapNotNull { it.hcRecordId }.toSet()
            },
        )
    }

    val healthConnectNutritionBridge: HealthConnectNutritionBridge by lazy {
        HealthConnectNutritionBridge(context)
    }

    private val sessionCheckpointStore: SessionCheckpointStore by lazy {
        SessionCheckpointStore(java.io.File(context.filesDir, "exercise/session-checkpoint.json"))
    }

    val exerciseLiveStore: ExerciseSessionLiveStore by lazy {
        ExerciseSessionLiveStore(sessionCheckpointStore)
    }

    val exerciseRepository: ExerciseRepository by SilverBpDatabase.generationLazy {
        ExerciseRepository(
            dao = database.exerciseDao(),
            healthConnect = healthConnectExerciseBridge,
            healthConnectEnabled = { userSettings.flow.first().enableHealthConnect },
            localSync = localSyncWriter,
        ) {
            achievementStore.launchRefresh()
            matchTrainingSessions()
        }
    }

    // Saving an actual workout must succeed independently of the optional coach feature.
    // Reviews also reconcile from Room after process death, imports and clock changes.
    private fun matchTrainingSessions() {
        applicationScope.launch {
            runCatching { trainingRepository.matchCurrentWeek() }
        }
    }

    val exerciseController: ExerciseController by lazy {
        ExerciseController(context, exerciseLiveStore)
    }

    // ============================================================
    // Strength training (v13)
    // ============================================================

    val exerciseLibraryRepository: ExerciseLibraryRepository by SilverBpDatabase.generationLazy {
        ExerciseLibraryRepository(database.exerciseLibraryDao())
    }

    val strengthWorkoutRepository: StrengthWorkoutRepository by SilverBpDatabase.generationLazy {
        StrengthWorkoutRepository(
            database.strengthWorkoutDao(), database.exerciseLibraryDao(), onSessionPersisted = ::matchTrainingSessions,
        )
    }

    val workoutTemplateRepository: WorkoutTemplateRepository by SilverBpDatabase.generationLazy {
        WorkoutTemplateRepository(database.workoutTemplateDao(), strengthWorkoutRepository)
    }

    val strengthWorkoutLiveStore: StrengthWorkoutLiveStore by lazy {
        StrengthWorkoutLiveStore(
            checkpoint = StrengthCheckpointStore(
                file = java.io.File(context.noBackupFilesDir, "strength/checkpoint.json"),
                writer = java.util.concurrent.Executors.newSingleThreadExecutor(),
            ),
        )
    }

    /**
     * One-time seed of the exercise move library. Idempotent — no-ops once the
     * table is populated. Call from the library/workout entry ViewModel before
     * first read (there is no global one-time init hook for this module yet).
     */
    suspend fun ensureSeeded() {
        StrengthSeed.seedIfEmpty(database.exerciseLibraryDao())
    }

    private val stepCounterReader: StepCounterReader by lazy { StepCounterReader(context) }

    private val stepBaselineStore: StepBaselineStore by lazy { StepBaselineStore(context) }

    val achievementStore: AchievementStore by lazy {
        AchievementStore(
            context = context,
            daoProvider = { database.achievementDao() },
            bridge = healthConnectExerciseBridge,
            settings = userSettings,
            sensor = stepCounterReader,
            baseline = stepBaselineStore,
        )
    }

    val trainingRepository: TrainingRepository by SilverBpDatabase.generationLazy {
        TrainingRepository(database, { memberRepository.ownerId() }, { userSettings.flow.first() }, localSync = localSyncWriter)
    }

    val trainingAnalytics: TrainingAnalytics by SilverBpDatabase.generationLazy {
        TrainingAnalytics(trainingRepository, workoutStartCoordinator)
    }

    val weeklyTraining: WeeklyTrainingCoordinator by SilverBpDatabase.generationLazy {
        WeeklyTrainingCoordinator(
            database, trainingRepository, trainingAnalytics, workoutStartCoordinator,
            routines = { history ->
                ensureSeeded()
                TrainingRoutines(
                    workoutTemplateRepository.observeAll().first(),
                    exerciseLibraryRepository.observeAll().first(),
                    history.strength,
                )
            },
            coachPlanId = coachEngine::lifestylePlanId,
        )
    }

    val coachRepository: CoachRepository by SilverBpDatabase.generationLazy {
        CoachRepository(
            plans = database.coachPlanDao(),
            sleeps = database.sleepDao(),
            diets = database.dietDao(),
            doses = database.medicationDoseDao(),
            medicationSchedules = database.medicationScheduleDao(),
            medications = database.medicationDao(),
            revisions = database.medicationRevisionDao(),
            medicationHistory = medicationHistoryRepository,
            personalized = database.trainingDao().observePersonalized(),
            localSync = localSyncWriter,
        )
    }

    val medicationRepository: MedicationRepository
        get() = medicationHistoryRepository

    val medicationHistoryRepository: MedicationHistoryRepository by SilverBpDatabase.generationLazy {
        val db = database
        val members = memberRepository
        val currentMember = currentMemberStore
        MedicationHistoryRepository(
            medications = db.medicationDao(),
            doses = db.medicationDoseDao(),
            revisions = db.medicationRevisionDao(),
            schedules = db.medicationScheduleDao(),
            currentMemberId = { currentMember.current() },
            ownerMemberId = { members.ownerId() },
            localSync = localSyncWriter,
            writeTombstone = { db.localSyncMutationDao().upsertTombstone(it) },
            inTransaction = { block -> db.withGatedTransaction { block() } },
            cancelReminder = { MedicationReminderScheduler.cancelForSchedule(context, it) },
            reschedule = { MedicationReminderScheduler.rescheduleForMedication(context, it) },
        )
    }

    val bpWorkoutAssociationRepository: BpWorkoutAssociationRepository by SilverBpDatabase.generationLazy {
        val db = database
        BpWorkoutAssociationRepository(
            dao = db.bpWorkoutAssociationDao(),
            localSync = localSyncWriter,
            ownerId = memberRepository::ownerId,
            findWorkout = { id, type ->
                when (type) {
                    "cardio" -> db.exerciseDao().findById(id)?.toDomain()?.toBpSession()
                    "strength" -> db.strengthWorkoutDao().sessionById(id)
                        ?.toDomain(emptyList(), emptyMap())?.toBpSession()
                    else -> null
                }
            },
            inTransaction = { block -> db.withGatedTransaction { block() } },
        )
    }

    val workoutStartCoordinator by SilverBpDatabase.generationLazy {
        com.silverbp.android.training.WorkoutStartCoordinator(
            bpRepository, bpWorkoutAssociationRepository, trainingRepository,
        )
    }

    val coachEngine: CoachEngine by SilverBpDatabase.generationLazy {
        CoachEngine(
            bp = bpRepository,
            exercise = exerciseRepository,
            coachRepo = coachRepository,
            settings = userSettings,
        )
    }

    val coachNarrator: CoachNarrator by SilverBpDatabase.generationLazy { CoachNarrator() }

    val todayExerciseTaskGenerator: TodayExerciseTaskGenerator by SilverBpDatabase.generationLazy {
        TodayExerciseTaskGenerator(
            narrator = coachNarrator,
            safety = workoutStartCoordinator::current,
        )
    }

    val bpAnomalyWatcher: BpAnomalyWatcher by lazy {
        BpAnomalyWatcher(context, { bpRepository }, { coachEngine }, userSettings)
    }

    val pairingKeyStore: PairingKeyStore
        get() = syncModule.pairingKeyStore

    val bpReadingSyncMapper: BpReadingSyncMapper
        get() = syncModule.bpReadingSyncMapper

    val memberSyncMapper: MemberSyncMapper
        get() = syncModule.memberSyncMapper

    val trainingSyncMappers: TrainingSyncMappers
        get() = syncModule.trainingSyncMappers

    val glucoseReadingSyncMapper: GlucoseReadingSyncMapper
        get() = syncModule.glucoseReadingSyncMapper

    val weightReadingSyncMapper: WeightReadingSyncMapper
        get() = syncModule.weightReadingSyncMapper

    val exerciseSessionSyncMapper: ExerciseSessionSyncMapper
        get() = syncModule.exerciseSessionSyncMapper

    val routePointSyncMapper: RoutePointSyncMapper
        get() = syncModule.routePointSyncMapper

    val medicationSyncMapper: MedicationSyncMapper
        get() = syncModule.medicationSyncMapper

    val medicationScheduleSyncMapper: MedicationScheduleSyncMapper
        get() = syncModule.medicationScheduleSyncMapper

    val medicationRevisionSyncMapper: MedicationRevisionSyncMapper
        get() = syncModule.medicationRevisionSyncMapper

    val medicationDoseSyncMapper: MedicationDoseSyncMapper
        get() = syncModule.medicationDoseSyncMapper

    val dailyStepLogSyncMapper: DailyStepLogSyncMapper
        get() = syncModule.dailyStepLogSyncMapper

    val achievementSyncMapper: AchievementSyncMapper
        get() = syncModule.achievementSyncMapper

    val coachPlanSyncMapper: CoachPlanSyncMapper
        get() = syncModule.coachPlanSyncMapper

    val coachTaskSyncMapper: CoachTaskSyncMapper
        get() = syncModule.coachTaskSyncMapper

    val sleepLogSyncMapper: SleepLogSyncMapper
        get() = syncModule.sleepLogSyncMapper

    val dietCheckSyncMapper: DietCheckSyncMapper
        get() = syncModule.dietCheckSyncMapper

    val exerciseCatalogItemSyncMapper: ExerciseCatalogItemSyncMapper
        get() = syncModule.exerciseCatalogItemSyncMapper

    val strengthWorkoutSessionSyncMapper: StrengthWorkoutSessionSyncMapper
        get() = syncModule.strengthWorkoutSessionSyncMapper

    val setLogSyncMapper: SetLogSyncMapper
        get() = syncModule.setLogSyncMapper

    val bpWorkoutAssociationSyncMapper: BpWorkoutAssociationSyncMapper
        get() = syncModule.bpWorkoutAssociationSyncMapper

    val foodLogSyncMapper: FoodLogSyncMapper
        get() = syncModule.foodLogSyncMapper

    val syncDeviceId: String
        get() = syncModule.syncDeviceId

    val hlcClockStore: HlcClockStore
        get() = syncModule.hlcClockStore

    val syncCoordinator: SyncCoordinator
        get() = syncModule.syncCoordinator

    val localSyncWriter: RoomLocalSyncWriter
        get() = syncModule.localSyncWriter

    val chatSessionSyncMapper: ChatSessionSyncMapper
        get() = syncModule.chatSessionSyncMapper

    val chatMessageSyncMapper: ChatMessageSyncMapper
        get() = syncModule.chatMessageSyncMapper

    val settingsKvSyncMapper: SettingsKvSyncMapper
        get() = syncModule.settingsKvSyncMapper

    val googleAuthClient: GoogleAuthClient
        get() = backupModule.googleAuthClient

    val googleDriveBackupClient: GoogleDriveBackupClient
        get() = backupModule.googleDriveBackupClient

    val autoBackupScheduler: AutoBackupScheduler
        get() = backupModule.autoBackupScheduler

    val backupManager: BackupManager
        get() = backupModule.backupManager

}
