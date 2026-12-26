package com.silverbp.android.di

import com.silverbp.android.core.db.SilverBpDatabase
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
import com.silverbp.android.sync.MedicationRevisionSyncMapper
import com.silverbp.android.sync.MedicationScheduleSyncMapper
import com.silverbp.android.sync.MedicationSyncMapper
import com.silverbp.android.sync.MemberSyncMapper
import com.silverbp.android.sync.RoutePointSyncMapper
import com.silverbp.android.sync.RoomLocalSyncWriter
import com.silverbp.android.sync.SyncCoordinator
import com.silverbp.android.sync.TrainingSyncMappers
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
    val bpReadingSyncMapper: BpReadingSyncMapper by SilverBpDatabase.generationLazy {
        val members = memberRepository
        BpReadingSyncMapper(
            database.bpDao(),
            database.syncDao(),
            ownerIdProvider = { members.ownerId() },
        )
    }

    val memberSyncMapper: MemberSyncMapper by SilverBpDatabase.generationLazy {
        MemberSyncMapper(database.memberDao(), database.syncDao())
    }

    val trainingSyncMappers: TrainingSyncMappers by SilverBpDatabase.generationLazy {
        TrainingSyncMappers(database)
    }

    val glucoseReadingSyncMapper: GlucoseReadingSyncMapper by SilverBpDatabase.generationLazy {
        val members = memberRepository
        GlucoseReadingSyncMapper(
            database.glucoseDao(),
            database.syncDao(),
            ownerIdProvider = { members.ownerId() },
        )
    }

    val weightReadingSyncMapper: WeightReadingSyncMapper by SilverBpDatabase.generationLazy {
        val members = memberRepository
        WeightReadingSyncMapper(
            database.weightDao(),
            database.syncDao(),
            ownerIdProvider = { members.ownerId() },
        )
    }

    /** Phase 2 mappers — exercise + medication. Same lifetime/scope rules as
     *  [bpReadingSyncMapper]; collectively wired into [CombinedRoomSyncSource]
     *  / [CombinedRoomSyncSink] by [BackupModule]. */
    val exerciseSessionSyncMapper: ExerciseSessionSyncMapper by SilverBpDatabase.generationLazy {
        ExerciseSessionSyncMapper(database.exerciseDao(), database.syncDao())
    }

    val routePointSyncMapper: RoutePointSyncMapper by SilverBpDatabase.generationLazy {
        RoutePointSyncMapper(database.exerciseDao())
    }

    val medicationSyncMapper: MedicationSyncMapper by SilverBpDatabase.generationLazy {
        val members = memberRepository
        val db = database
        MedicationSyncMapper(
            db.medicationDao(),
            db.syncDao(),
            schedules = db.medicationScheduleDao(),
            ownerIdProvider = { members.ownerId() },
            erase = { tombstone ->
                db.withGatedTransaction {
                    db.medicationRevisionDao().deleteMedication(tombstone.pk)
                    db.syncDao().upsertTombstone(tombstone)
                }
            },
        )
    }

    val medicationRevisionSyncMapper: MedicationRevisionSyncMapper by SilverBpDatabase.generationLazy {
        MedicationRevisionSyncMapper(database.medicationRevisionDao(), database.medicationDao(), database.syncDao())
    }

    val medicationScheduleSyncMapper: MedicationScheduleSyncMapper by SilverBpDatabase.generationLazy {
        MedicationScheduleSyncMapper(
            database.medicationScheduleDao(),
            database.syncDao(),
            medications = database.medicationDao(),
        )
    }

    val medicationDoseSyncMapper: MedicationDoseSyncMapper by SilverBpDatabase.generationLazy {
        MedicationDoseSyncMapper(database.medicationDoseDao(), database.medicationDao(), database.syncDao())
    }

    val dailyStepLogSyncMapper: DailyStepLogSyncMapper by SilverBpDatabase.generationLazy {
        DailyStepLogSyncMapper(database.achievementDao())
    }

    val achievementSyncMapper: AchievementSyncMapper by SilverBpDatabase.generationLazy {
        AchievementSyncMapper(database.achievementDao())
    }

    val coachPlanSyncMapper: CoachPlanSyncMapper by SilverBpDatabase.generationLazy {
        CoachPlanSyncMapper(database.coachPlanDao())
    }

    val coachTaskSyncMapper: CoachTaskSyncMapper by SilverBpDatabase.generationLazy {
        CoachTaskSyncMapper(database.coachPlanDao())
    }

    val sleepLogSyncMapper: SleepLogSyncMapper by SilverBpDatabase.generationLazy {
        SleepLogSyncMapper(database.sleepDao())
    }

    val dietCheckSyncMapper: DietCheckSyncMapper by SilverBpDatabase.generationLazy {
        DietCheckSyncMapper(database.dietDao())
    }

    val exerciseCatalogItemSyncMapper: ExerciseCatalogItemSyncMapper by SilverBpDatabase.generationLazy {
        ExerciseCatalogItemSyncMapper(database.exerciseLibraryDao(), database.syncDao())
    }

    val strengthWorkoutSessionSyncMapper: StrengthWorkoutSessionSyncMapper by SilverBpDatabase.generationLazy {
        StrengthWorkoutSessionSyncMapper(database.strengthWorkoutDao(), database.syncDao())
    }

    val setLogSyncMapper: SetLogSyncMapper by SilverBpDatabase.generationLazy {
        SetLogSyncMapper(database.strengthWorkoutDao())
    }

    val bpWorkoutAssociationSyncMapper: BpWorkoutAssociationSyncMapper by SilverBpDatabase.generationLazy {
        val db = database
        BpWorkoutAssociationSyncMapper(db.bpWorkoutAssociationDao(), db.syncDao()) { block ->
            db.withGatedTransaction { block() }
        }
    }

    val foodLogSyncMapper: FoodLogSyncMapper by SilverBpDatabase.generationLazy {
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

    val localSyncWriter: RoomLocalSyncWriter by SilverBpDatabase.generationLazy {
        RoomLocalSyncWriter(database.localSyncMutationDao(), syncCoordinator.clock)
    }

    val chatSessionSyncMapper: ChatSessionSyncMapper by SilverBpDatabase.generationLazy {
        ChatSessionSyncMapper(database.chatDao())
    }

    val chatMessageSyncMapper: ChatMessageSyncMapper by SilverBpDatabase.generationLazy {
        ChatMessageSyncMapper(database.chatDao())
    }

    val settingsKvSyncMapper: SettingsKvSyncMapper by lazy {
        SettingsKvSyncMapper(userSettings)
    }

}
