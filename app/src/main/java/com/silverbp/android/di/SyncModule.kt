package com.silverbp.android.di

import com.silverbp.android.sync.HlcClockStore
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.AchievementSyncMapper
import com.silverbp.android.sync.BpReadingSyncMapper
import com.silverbp.android.sync.GlucoseReadingSyncMapper
import com.silverbp.android.sync.WeightReadingSyncMapper
import com.silverbp.android.sync.BpWorkoutAssociationSyncMapper
import com.silverbp.android.sync.ChatMessageSyncMapper
import com.silverbp.android.sync.ChatSessionSyncMapper
import com.silverbp.android.sync.CoachPlanSyncMapper
import com.silverbp.android.sync.CoachTaskSyncMapper
import com.silverbp.android.sync.CombinedRoomSyncSink
import com.silverbp.android.sync.CombinedRoomSyncSource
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
import com.silverbp.android.sync.MedicationScheduleSyncMapper
import com.silverbp.android.sync.MedicationSyncMapper
import com.silverbp.android.sync.MemberSyncMapper
import com.silverbp.android.sync.RoutePointSyncMapper
import com.silverbp.android.sync.RoomLocalSyncWriter
import com.silverbp.android.sync.SyncCoordinator
import com.silverbp.android.sync.pairing.EncryptedPairingKeyStore
import com.silverbp.android.sync.pairing.PairingKeyStore

/** Application-scoped sync services, owned by [ServiceLocator]. */
internal class SyncModule(private val services: ServiceLocator) {
    private val context get() = services.context
    private val database get() = services.database
    private val memberRepository get() = services.memberRepository
    private val userSettings get() = services.userSettings

    /**
     * Persistent identity for cross-device sync. Lazily creates the device's
     * stable nodeId (random 64 bits) and long-term X25519 static keypair on
     * first use; both live in EncryptedSharedPreferences so they survive app
     * upgrades but never leave the device.
     */
    val pairingKeyStore: PairingKeyStore by lazy {
        EncryptedPairingKeyStore.create(context)
    }

    /**
     * Bridges Room's `bp_reading` table to the wire-format SyncRecord used
     * over Noise. The mapper is the only sync component that knows about
     * Room entities; everything below it is platform-neutral.
     */
    val bpReadingSyncMapper: BpReadingSyncMapper by lazy {
        BpReadingSyncMapper(
            database.bpDao(),
            database.syncDao(),
            ownerIdProvider = { memberRepository.ownerId() },
        )
    }

    val memberSyncMapper: MemberSyncMapper by lazy {
        MemberSyncMapper(database.memberDao(), database.syncDao())
    }

    val glucoseReadingSyncMapper: GlucoseReadingSyncMapper by lazy {
        GlucoseReadingSyncMapper(
            database.glucoseDao(),
            database.syncDao(),
            ownerIdProvider = { memberRepository.ownerId() },
        )
    }

    val weightReadingSyncMapper: WeightReadingSyncMapper by lazy {
        WeightReadingSyncMapper(
            database.weightDao(),
            database.syncDao(),
            ownerIdProvider = { memberRepository.ownerId() },
        )
    }

    /** Phase 2 mappers — exercise + medication. Same lifetime/scope rules as
     *  [bpReadingSyncMapper]; collectively wired into [CombinedRoomSyncSource]
     *  / [CombinedRoomSyncSink] by [BackupModule]. */
    val exerciseSessionSyncMapper: ExerciseSessionSyncMapper by lazy {
        ExerciseSessionSyncMapper(database.exerciseDao(), database.syncDao())
    }

    val routePointSyncMapper: RoutePointSyncMapper by lazy {
        RoutePointSyncMapper(database.exerciseDao())
    }

    val medicationSyncMapper: MedicationSyncMapper by lazy {
        MedicationSyncMapper(
            database.medicationDao(),
            database.syncDao(),
            ownerIdProvider = { memberRepository.ownerId() },
        )
    }

    val medicationScheduleSyncMapper: MedicationScheduleSyncMapper by lazy {
        MedicationScheduleSyncMapper(database.medicationScheduleDao(), database.syncDao())
    }

    val medicationDoseSyncMapper: MedicationDoseSyncMapper by lazy {
        MedicationDoseSyncMapper(database.medicationDoseDao())
    }

    val dailyStepLogSyncMapper: DailyStepLogSyncMapper by lazy {
        DailyStepLogSyncMapper(database.achievementDao())
    }

    val achievementSyncMapper: AchievementSyncMapper by lazy {
        AchievementSyncMapper(database.achievementDao())
    }

    val coachPlanSyncMapper: CoachPlanSyncMapper by lazy {
        CoachPlanSyncMapper(database.coachPlanDao())
    }

    val coachTaskSyncMapper: CoachTaskSyncMapper by lazy {
        CoachTaskSyncMapper(database.coachPlanDao())
    }

    val sleepLogSyncMapper: SleepLogSyncMapper by lazy {
        SleepLogSyncMapper(database.sleepDao())
    }

    val dietCheckSyncMapper: DietCheckSyncMapper by lazy {
        DietCheckSyncMapper(database.dietDao())
    }

    val exerciseCatalogItemSyncMapper: ExerciseCatalogItemSyncMapper by lazy {
        ExerciseCatalogItemSyncMapper(database.exerciseLibraryDao(), database.syncDao())
    }

    val strengthWorkoutSessionSyncMapper: StrengthWorkoutSessionSyncMapper by lazy {
        StrengthWorkoutSessionSyncMapper(database.strengthWorkoutDao(), database.syncDao())
    }

    val setLogSyncMapper: SetLogSyncMapper by lazy {
        SetLogSyncMapper(database.strengthWorkoutDao())
    }

    val bpWorkoutAssociationSyncMapper: BpWorkoutAssociationSyncMapper by lazy {
        BpWorkoutAssociationSyncMapper(database.bpWorkoutAssociationDao(), database.syncDao())
    }

    val foodLogSyncMapper: FoodLogSyncMapper by lazy {
        FoodLogSyncMapper(database.foodLogDao(), database.syncDao())
    }

    /**
     * Stable per-device id used when introducing ourselves to a peer in the
     * HELLO frame. Sourced from the manufacturer model + a random 8-byte
     * suffix saved alongside the static key, so we don't dox the user via
     * device serial. Persisted in [PairingKeyStore].
     */
    val syncDeviceId: String by lazy {
        // 16 hex chars of nodeId — stable across app installs of the same
        // keystore-backed device but new on factory reset / re-install.
        "android-${"%016x".format(pairingKeyStore.loadOrCreateNodeId())}"
    }

    /** Durable HLC high-water store backing [syncCoordinator]'s clock (QA P0-4). */
    val hlcClockStore: HlcClockStore by lazy { HlcClockStore(context) }

    val syncCoordinator: SyncCoordinator by lazy {
        SyncCoordinator(
            deviceId = syncDeviceId,
            keyStore = pairingKeyStore,
            // Seed the HLC clock from the persisted high-water and keep it durable
            // so a restart / wall-clock skew can't issue a backwards HLC and let a
            // stale copy win the LWW gate (QA P0-4 silent multi-device data loss).
            clockSeed = hlcClockStore.load() ?: Hlc.ZERO,
            clockPersist = hlcClockStore::save,
        )
    }

    val localSyncWriter: RoomLocalSyncWriter by lazy {
        RoomLocalSyncWriter(database.localSyncMutationDao(), syncCoordinator.clock)
    }

    val chatSessionSyncMapper: ChatSessionSyncMapper by lazy {
        ChatSessionSyncMapper(database.chatDao())
    }

    val chatMessageSyncMapper: ChatMessageSyncMapper by lazy {
        ChatMessageSyncMapper(database.chatDao())
    }

    val settingsKvSyncMapper: SettingsKvSyncMapper by lazy {
        SettingsKvSyncMapper(userSettings)
    }

}
