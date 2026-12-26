package com.silverbp.android.backup

import android.content.Context
import android.database.Cursor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.chat.ChatRepository
import com.silverbp.android.core.db.BpReadingEntity
import com.silverbp.android.core.db.MemberEntity
import com.silverbp.android.core.db.MedicationEntity
import com.silverbp.android.core.db.MedicationScheduleEntity
import com.silverbp.android.core.db.ReadingTagCrossRef
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.core.db.SyncDeviceEntity
import com.silverbp.android.core.db.TagEntity
import com.silverbp.android.core.db.TombstoneEntity
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.settings.KvValue
import com.silverbp.android.settings.PortableSettingsPolicy
import com.silverbp.android.sync.*
import com.silverbp.android.sync.care.CareDataType
import com.silverbp.android.sync.care.CareRecipientKind
import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.pairing.PairingKeyStore
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException

private val code = RecoveryCode.generate()

/** Real Room/crypto path, isolated from the installed app's settings, pairing and reminders. */
internal class RestoreFixture : Closeable {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, SilverBpDatabase::class.java).build()
    val clock = HlcClock(1)
    val members = MemberRepository(db.memberDao())
    val grants = CareGrantRepository(db, "local", clock, NoPairing) { 100L }
    private val chat = ChatRepository(db.chatDao(), context.cacheDir)
    val cancelled = mutableListOf<String>()
    val settings = mutableMapOf<String, KvValue>("app_theme_mode" to KvValue.T("dark"))
    var failSettings = false
    var trainingCloudConsent = true
    var edits = 0
    private val mapper = SettingsKvSyncMapper({ settings.toMap() }) { changes, expected ->
        edits++
        if (failSettings) throw IOException("Test write failed")
        check(expected == PortableSettingsPolicy.fingerprint(settings.filterKeys { it in changes }))
        for ((key, value) in changes) {
            if (value == null) settings.remove(key) else settings[key] = value
        }
    }

    private val bp = BpReadingSyncMapper(db.bpDao(), db.syncDao(), members::ownerId)
    private val exercise = ExerciseSessionSyncMapper(db.exerciseDao(), db.syncDao())
    private val routes = RoutePointSyncMapper(db.exerciseDao())
    private val medication = MedicationSyncMapper(
        db.medicationDao(), db.syncDao(), db.medicationScheduleDao(), members::ownerId,
        erase = { tombstone ->
            db.medicationRevisionDao().deleteMedication(tombstone.pk)
            db.syncDao().upsertTombstone(tombstone)
        },
    )
    private val revisions = MedicationRevisionSyncMapper(db.medicationRevisionDao(), db.medicationDao(), db.syncDao())
    private val schedules = MedicationScheduleSyncMapper(db.medicationScheduleDao(), db.syncDao(), db.medicationDao())
    private val doses = MedicationDoseSyncMapper(db.medicationDoseDao(), db.medicationDao(), db.syncDao())
    private val steps = DailyStepLogSyncMapper(db.achievementDao())
    private val medals = AchievementSyncMapper(db.achievementDao())
    private val plans = CoachPlanSyncMapper(db.coachPlanDao())
    private val tasks = CoachTaskSyncMapper(db.coachPlanDao())
    private val sleep = SleepLogSyncMapper(db.sleepDao())
    private val diet = DietCheckSyncMapper(db.dietDao())
    private val member = MemberSyncMapper(db.memberDao(), db.syncDao())
    private val strength = StrengthWorkoutSessionSyncMapper(db.strengthWorkoutDao(), db.syncDao())
    private val sets = SetLogSyncMapper(db.strengthWorkoutDao())
    private val training = TrainingSyncMappers(db)
    val manager = BackupManager(
        database = db,
        sourceFactory = {
            CombinedRoomSyncSource(
                db.bpDao(), db.exerciseDao(), db.medicationDao(), db.medicationScheduleDao(),
                db.medicationDoseDao(), db.achievementDao(), db.coachPlanDao(), db.sleepDao(), db.dietDao(),
                bp, exercise, routes, medication, schedules, doses, steps, medals, plans, tasks, sleep, diet,
                clock, syncDao = db.syncDao(), memberDao = db.memberDao(), memberMapper = member,
                strengthWorkoutDao = db.strengthWorkoutDao(), strengthWorkoutSessionMapper = strength, setLogMapper = sets,
                medicationRevisionDao = db.medicationRevisionDao(), medicationRevisionMapper = revisions,
                trainingMapper = training,
            )
        },
        sinkFactory = {
            CombinedRoomSyncSink(
                bp, exercise, routes, medication, schedules, doses, steps, medals, plans, tasks, sleep, diet,
                syncDao = db.syncDao(), memberMapper = member, settingsKvMapper = mapper,
                strengthWorkoutSessionMapper = strength, setLogMapper = sets,
                medicationRevisionMapper = revisions,
                trainingMapper = training,
            )
        },
        settingsKvMapper = mapper,
        hlcClock = clock,
        localNodeIdHex = "0000000000000001",
        appVersionName = "test",
        appVersionCode = 1,
        chatRepository = chat,
        ensureOwnerId = members::ownerId,
        invalidateOwnerCache = members::invalidateOwnerCache,
        careGrants = grants,
        previews = RestorePreviewRepository(db, mapper, grants),
        revokeTrainingCloudConsent = { trainingCloudConsent = false },
        cancelForSchedule = { cancelled += it },
    )

    override fun close() = db.close()

    suspend fun preview(bytes: ByteArray) = manager.preview(bytes.inputStream(), code)
    suspend fun restore(bytes: ByteArray, preview: RestorePreview) = manager.restore(bytes.inputStream(), code, preview)

    private suspend fun addMember(id: String, owner: Boolean) {
        db.memberDao().upsert(MemberEntity(
            id = id, displayName = id, isOwner = owner, birthYear = null,
            hasDiabetes = false, hasCKD = false, hasASCVD = false, guideline = "taiwan2022",
            colorIndex = 0, sortOrder = 0, createdAt = 1, updatedAt = 1, hlcUpdatedAt = stamp(20),
        ))
    }

    private fun reading(id: String, member: String, version: Long) = BpReadingEntity(
        id, 120, 80, null, 1000, "left", "sitting", "morning", true, null,
        1.0, "manual", "", false, null, member, 1, 1, hlcUpdatedAt = stamp(version),
    )

    /** The last row can be placed on page two of the version scan. */
    suspend fun seedLocal(extraRows: Int = 0): String {
        addMember("self", true)
        addMember("caregiver", false)
        db.withGatedTransaction {
            repeat(extraRows) { db.bpDao().insert(reading("extra-$it", "self", 10)) }
            db.bpDao().insert(reading("removed", "self", 10))
            db.bpDao().insert(reading("updated", "self", 10))
            db.bpDao().insert(reading("newer", "self", 30))
        }
        db.medicationDao().upsert(MedicationEntity("med", "example", "1", memberId = "self"))
        db.medicationScheduleDao().upsert(MedicationScheduleEntity("alarm", "med", 127, 8, 0, true))
        db.tagDao().upsert(TagEntity("tag", "Example"))
        db.tagDao().link(ReadingTagCrossRef("removed", "tag"))
        db.tagDao().link(ReadingTagCrossRef("updated", "tag"))
        db.syncDao().upsertDevice(SyncDeviceEntity("peer", "Peer", ByteArray(32), 0, Hlc.ZERO.packed))
        db.syncDao().upsertTombstone(TombstoneEntity("bp_reading", "deleted-here", stamp(30), 30))
        chat.appendUser(chat.newSession("Local"), "Message", null)
        return grants.create(
            "self", CareRecipientKind.Member, "caregiver", null, setOf(CareDataType.BloodPressure),
            0, 200, 300,
        )
    }

    /** Produce a cross-device, two-member backup with inserts, edits and a deletion marker. */
    suspend fun exportFamily(): ByteArray {
        addMember("source", true)
        addMember("relative", false)
        for (sequence in 1..2) {
            db.bpDao().insert(reading("group-$sequence", "source", 20).copy(
                timestamp = 1000L + (sequence - 1) * 90_000L,
                measurementSessionId = "session", measurementSequence = sequence,
                sessionTargetCount = 2, sessionIntervalSeconds = 90, sessionEndedAt = 92_000L,
            ))
        }
        db.bpDao().insert(reading("relative-bp", "relative", 20))
        db.bpDao().insert(reading("updated", "source", 20))
        db.bpDao().insert(reading("newer", "source", 20))
        db.bpDao().insert(reading("deleted-here", "source", 20))
        db.syncDao().upsertTombstone(TombstoneEntity("bp_reading", "removed", stamp(20), 20))
        settings["app_theme_mode"] = KvValue.T("light")
        return exportData()
    }

    suspend fun exportData(includeCheckins: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        manager.export(out, code, BackupManager.ExportOptions(
            includeChat = false, includeKeystoreWrap = false, includeTrainingCheckins = includeCheckins,
        ))
        return out.toByteArray()
    }

    /** Authenticated schema 17 fixture with no MEMBER record or BP member-id field. */
    fun legacyBackup(): ByteArray {
        val bpRecord = bp.encode(reading("legacy", "", 20), Hlc(stamp(20)))
        val payload = BackupCodec.encodePayload(
            BackupCodec.Manifest(1, "android", 17, "0000000000000001", false),
            listOf(bpRecord.copy(payload = bpRecord.payload - 17)),
        )
        val salt = BackupCrypto.randomSalt()
        val params = BackupCrypto.KdfParams()
        val key = BackupCrypto.deriveKekArgon2id(requireNotNull(RecoveryCode.decode(code)).toHexString(), salt, params)
        val dek = BackupCrypto.newDek()
        val nonce = BackupCrypto.randomNonce()
        val header = BackupCodec.encodeHeader(BackupCodec.Header(
            formatVersion = BackupContainer.FORMAT_VERSION, sourcePlatform = "android", sourceAppVer = "test",
            schemaVersion = 17, contentVersion = 1, createdAtMs = 100, payloadSize = payload.size.toLong(),
            kdfSalt = salt, kdfParams = params, aeadAlg = BackupCrypto.AEAD_ALG_AES_256_GCM,
            aeadNonce = nonce, keystoreWrap = null, recoveryWrap = BackupCodec.RecoveryWrapRef(BackupCrypto.wrapDek(dek, key)),
            recordCount = 1, includesChat = false,
        ))
        return ByteArrayOutputStream().also {
            BackupContainer.write(it, header, BackupCrypto.encryptPayload(payload, dek, nonce, header))
        }.toByteArray()
    }

    /** Capture every persistent Room column, including blobs, independently of the preview query. */
    fun state(): List<Any> {
        val sql = db.openHelper.readableDatabase
        val tables = sql.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
        val rows = tables.associateWith { table ->
            sql.query("SELECT * FROM `$table` ORDER BY rowid").use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(List(cursor.columnCount) { i ->
                        when (cursor.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i).toHexString()
                            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                            else -> cursor.getString(i)
                        }
                    })
                }
            }
        }
        return listOf(rows, settings.toMap(), edits, cancelled.toList(), clock.lastSeen, trainingCloudConsent)
    }

    private object NoPairing : PairingKeyStore {
        override fun loadOrCreateStaticKey(): Pair<ByteArray, ByteArray> = error("Unexpected pairing")
        override fun loadOrCreateNodeId() = error("Unexpected pairing")
        override fun storeRootKey(key: ByteArray, deviceId: String) = error("Unexpected pairing")
        override fun rootKey(deviceId: String) = error("Unexpected pairing")
        override fun forget(deviceId: String) = error("Unexpected pairing")
    }
}

internal fun stamp(time: Long) = Hlc.of(time, 0, 1).packed
internal suspend fun familyBackup() = RestoreFixture().use { it.exportFamily() }
