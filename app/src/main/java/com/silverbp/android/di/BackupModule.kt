package com.silverbp.android.di

import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.BuildConfig
import com.silverbp.android.backup.BackupManager
import com.silverbp.android.backup.RestorePreviewRepository
import com.silverbp.android.backup.auto.AutoBackupScheduler
import com.silverbp.android.backup.auto.GoogleAuthClient
import com.silverbp.android.backup.auto.GoogleDriveBackupClient
import com.silverbp.android.coach.MedicationReminderScheduler
import okhttp3.OkHttpClient
import com.silverbp.android.sync.CombinedRoomSyncSink
import com.silverbp.android.sync.CombinedRoomSyncSource

/** Application-scoped backup services, owned by [ServiceLocator]. */
internal class BackupModule(private val services: ServiceLocator) {
    private val context get() = services.context

    /**
     * Shared OkHttp client for the Drive REST upload/list/delete/download
     * calls. Has its own dispatcher pool — we don't share with any other
     * subsystem because Drive uploads can stall on slow networks and we
     * don't want them blocking unrelated HTTP work.
     */
    private val driveHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    val googleAuthClient: GoogleAuthClient by lazy { GoogleAuthClient(context) }
    val googleDriveBackupClient: GoogleDriveBackupClient by lazy {
        GoogleDriveBackupClient(driveHttpClient)
    }
    val autoBackupScheduler: AutoBackupScheduler by lazy { AutoBackupScheduler(context) }

    val backupManager: BackupManager by SilverBpDatabase.generationLazy {
        with(services) {
            // Factories run later, possibly after migration. Capture their DB
            // dependencies now so a retained manager cannot mix generations.
            val database = services.database
            val bpReadingSyncMapper = services.bpReadingSyncMapper
            val exerciseSessionSyncMapper = services.exerciseSessionSyncMapper
            val routePointSyncMapper = services.routePointSyncMapper
            val medicationSyncMapper = services.medicationSyncMapper
            val medicationRevisionSyncMapper = services.medicationRevisionSyncMapper
            val medicationScheduleSyncMapper = services.medicationScheduleSyncMapper
            val medicationDoseSyncMapper = services.medicationDoseSyncMapper
            val dailyStepLogSyncMapper = services.dailyStepLogSyncMapper
            val achievementSyncMapper = services.achievementSyncMapper
            val coachPlanSyncMapper = services.coachPlanSyncMapper
            val coachTaskSyncMapper = services.coachTaskSyncMapper
            val sleepLogSyncMapper = services.sleepLogSyncMapper
            val dietCheckSyncMapper = services.dietCheckSyncMapper
            val exerciseCatalogItemSyncMapper = services.exerciseCatalogItemSyncMapper
            val strengthWorkoutSessionSyncMapper = services.strengthWorkoutSessionSyncMapper
            val setLogSyncMapper = services.setLogSyncMapper
            val chatSessionSyncMapper = services.chatSessionSyncMapper
            val chatMessageSyncMapper = services.chatMessageSyncMapper
            val bpWorkoutAssociationSyncMapper = services.bpWorkoutAssociationSyncMapper
            val foodLogSyncMapper = services.foodLogSyncMapper
            val memberSyncMapper = services.memberSyncMapper
            val glucoseReadingSyncMapper = services.glucoseReadingSyncMapper
            val weightReadingSyncMapper = services.weightReadingSyncMapper
            val memberRepository = services.memberRepository
            val settingsMapper = services.settingsKvSyncMapper
            val trainingMapper = services.trainingSyncMappers
            BackupManager(
                database = database,
                sourceFactory = {
                    CombinedRoomSyncSource(
                        bpDao = database.bpDao(),
                        exerciseDao = database.exerciseDao(),
                        medicationDao = database.medicationDao(),
                        medicationRevisionDao = database.medicationRevisionDao(),
                        medicationScheduleDao = database.medicationScheduleDao(),
                        medicationDoseDao = database.medicationDoseDao(),
                        achievementDao = database.achievementDao(),
                        coachPlanDao = database.coachPlanDao(),
                        sleepDao = database.sleepDao(),
                        dietDao = database.dietDao(),
                        bpMapper = bpReadingSyncMapper,
                        exerciseSessionMapper = exerciseSessionSyncMapper,
                        routePointMapper = routePointSyncMapper,
                        medicationMapper = medicationSyncMapper,
                        medicationRevisionMapper = medicationRevisionSyncMapper,
                        medicationScheduleMapper = medicationScheduleSyncMapper,
                        medicationDoseMapper = medicationDoseSyncMapper,
                        dailyStepLogMapper = dailyStepLogSyncMapper,
                        achievementMapper = achievementSyncMapper,
                        coachPlanMapper = coachPlanSyncMapper,
                        coachTaskMapper = coachTaskSyncMapper,
                        sleepLogMapper = sleepLogSyncMapper,
                        dietCheckMapper = dietCheckSyncMapper,
                        clock = syncCoordinator.clock,
                        exerciseLibraryDao = database.exerciseLibraryDao(),
                        strengthWorkoutDao = database.strengthWorkoutDao(),
                        exerciseCatalogItemMapper = exerciseCatalogItemSyncMapper,
                        strengthWorkoutSessionMapper = strengthWorkoutSessionSyncMapper,
                        setLogMapper = setLogSyncMapper,
                        chatDao = database.chatDao(),
                        chatSessionMapper = chatSessionSyncMapper,
                        chatMessageMapper = chatMessageSyncMapper,
                        syncDao = database.syncDao(),
                        bpWorkoutAssociationDao = database.bpWorkoutAssociationDao(),
                        bpWorkoutAssociationMapper = bpWorkoutAssociationSyncMapper,
                        foodLogDao = database.foodLogDao(),
                        foodLogMapper = foodLogSyncMapper,
                        memberDao = database.memberDao(),
                        memberMapper = memberSyncMapper,
                        glucoseDao = database.glucoseDao(),
                        glucoseMapper = glucoseReadingSyncMapper,
                        weightDao = database.weightDao(),
                        weightMapper = weightReadingSyncMapper,
                        localSyncDao = database.localSyncMutationDao(),
                        trainingMapper = trainingMapper,
                    )
                },
                sinkFactory = {
                    CombinedRoomSyncSink(
                        bpMapper = bpReadingSyncMapper,
                        exerciseSessionMapper = exerciseSessionSyncMapper,
                        routePointMapper = routePointSyncMapper,
                        medicationMapper = medicationSyncMapper,
                        medicationRevisionMapper = medicationRevisionSyncMapper,
                        medicationScheduleMapper = medicationScheduleSyncMapper,
                        medicationDoseMapper = medicationDoseSyncMapper,
                        dailyStepLogMapper = dailyStepLogSyncMapper,
                        achievementMapper = achievementSyncMapper,
                        coachPlanMapper = coachPlanSyncMapper,
                        coachTaskMapper = coachTaskSyncMapper,
                        sleepLogMapper = sleepLogSyncMapper,
                        dietCheckMapper = dietCheckSyncMapper,
                        exerciseCatalogItemMapper = exerciseCatalogItemSyncMapper,
                        strengthWorkoutSessionMapper = strengthWorkoutSessionSyncMapper,
                        setLogMapper = setLogSyncMapper,
                        chatSessionMapper = chatSessionSyncMapper,
                        chatMessageMapper = chatMessageSyncMapper,
                        settingsKvMapper = settingsMapper,
                        trainingMapper = trainingMapper,
                        bpWorkoutAssociationMapper = bpWorkoutAssociationSyncMapper,
                        foodLogMapper = foodLogSyncMapper,
                        memberMapper = memberSyncMapper,
                        glucoseMapper = glucoseReadingSyncMapper,
                        weightMapper = weightReadingSyncMapper,
                        // B6 LWW gate: import compares record.hlc vs the local row's
                        // hlcUpdatedAt + tombstone hlc before applying.
                        syncDao = database.syncDao(),
                    )
                },
                settingsKvMapper = settingsMapper,
                hlcClock = syncCoordinator.clock,
                localNodeIdHex = "%016x".format(pairingKeyStore.loadOrCreateNodeId()),
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                chatRepository = chatRepository,
                // 向後相容:匯入 pre-v18 (無 member 表) 備份時合成 owner,
                // 讓無 memberId 的讀數歸 owner。
                ensureOwnerId = { memberRepository.ownerId() },
                // Replace 模式清空 member 表後,丟掉 MemberRepository 記憶體中的
                // owner id 快取,否則冷啟動暖好的舊 id 會繼續被回傳(findings 1 & 4)。
                invalidateOwnerCache = { memberRepository.invalidateOwnerCache() },
                previews = RestorePreviewRepository(database, settingsMapper, careGrantRepository),
                careGrants = careGrantRepository,
                revokeTrainingCloudConsent = { userSettings.setTrainingCloudConsent(false) },
                cancelForSchedule = { MedicationReminderScheduler.cancelForSchedule(context, it) },
                scheduleActive = { MedicationReminderScheduler.scheduleAll(context) },
            )
        }
    }
}
