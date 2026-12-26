package com.silverbp.android.backup

import android.util.Log
import com.silverbp.android.R
import com.silverbp.android.care.CareGrantRepository
import com.silverbp.android.chat.ChatRepository
import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.sync.CombinedRoomSyncSink
import com.silverbp.android.sync.CombinedRoomSyncSource
import com.silverbp.android.sync.SettingsKvSyncMapper
import com.silverbp.android.sync.SettingsRestorePlan
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Encrypted export and two-step restore. Only [restore] may write inspected data. */
class BackupManager(
    private val database: SilverBpDatabase,
    private val sourceFactory: () -> CombinedRoomSyncSource,
    private val sinkFactory: () -> CombinedRoomSyncSink,
    private val settingsKvMapper: SettingsKvSyncMapper,
    private val hlcClock: HlcClock,
    private val localNodeIdHex: String,
    private val appVersionName: String,
    private val appVersionCode: Int,
    private val chatRepository: ChatRepository,
    private val ensureOwnerId: suspend () -> String,
    private val invalidateOwnerCache: () -> Unit,
    private val careGrants: CareGrantRepository,
    private val previews: RestorePreviewRepository,
    private val revokeTrainingCloudConsent: suspend () -> Unit,
    private val cancelForSchedule: (String) -> Unit = {},
    private val scheduleActive: suspend () -> Unit = {},
) {

    private val operation = Mutex()

    sealed class Phase {
        object Idle : Phase()
        data class Collecting(val recordCount: Int) : Phase()
        data class Encoding(val progress: Float) : Phase()
        object Encrypting : Phase()
        object Writing : Phase()
        /** Counts actual writes separately from skips, remaps and failures. */
        data class Success(
            val byteCount: Long,
            val recordCount: Int,
            val skippedCount: Int = 0,
        ) : Phase()
        data class Failure(val error: Throwable) : Phase()
    }

    data class ExportOptions(
        /** 預設打勾;使用者可在匯出畫面取消. */
        val includeChat: Boolean = true,
        /**
         * 是否同時寫入 Keystore 包裝 — 預設 true,提供同裝置免輸恢復碼還原.
         * 進階使用者可關掉以縮小檔頭(極小差別).
         */
        val includeKeystoreWrap: Boolean = true,
        val includeTrainingCheckins: Boolean = true,
    )

    /** A recipient export never traverses snapshotAll, chat, settings, or the owner backup payload. */
    suspend fun exportCare(out: OutputStream, grantId: String) {
        val export = careGrants.export(grantId)
        out.write(Json.encodeToString(export).toByteArray(Charsets.UTF_8))
    }

    enum class ImportMode {
        /** 預設: 透過 LWW 與本地資料合併. 適合多裝置場景. */
        Merge,
        /** 進階: 匯入前先清空所有 sync 表. 適合「還原備份到全新狀態」. */
        Replace,
    }

    private val _exportPhase = MutableStateFlow<Phase>(Phase.Idle)
    val exportPhase: StateFlow<Phase> = _exportPhase.asStateFlow()

    private val _importPhase = MutableStateFlow<Phase>(Phase.Idle)
    val importPhase: StateFlow<Phase> = _importPhase.asStateFlow()

    // ============================================================
    // EXPORT
    // ============================================================

    /**
     * 匯出加密 `.sbpbk` 到 [out]. **不會關閉 stream** — caller 負責.
     *
     * @throws IllegalArgumentException [passphrase] 不是合法的 Crockford Base32 恢復碼.
     */
    suspend fun export(
        out: OutputStream,
        passphrase: String,
        options: ExportOptions = ExportOptions(),
    ): Phase.Success = operation.withLock {
        _importPhase.value = Phase.Idle
        try {
            _exportPhase.value = Phase.Collecting(0)

            // 1. 抽 snapshot.
            val source = sourceFactory()
            val records = ArrayList<SyncRecord>()
            // Read the parent, immutable snapshots and linked doses from the
            // same database state, even if the prescription changes during export.
            database.withGatedTransaction {
                records += source.snapshotAll(includeChat = options.includeChat)
                records += WorkoutTemplateBackup.snapshot(database.workoutTemplateDao())
            }
            // 過濾掉 chat record(若使用者取消勾選 — 雙重保險,雖然 snapshotAll 已遵守 flag).
            if (!options.includeChat) {
                records.removeAll {
                    it.type == SyncEntityType.CHAT_SESSION || it.type == SyncEntityType.CHAT_MESSAGE
                }
            }
            if (!options.includeTrainingCheckins) {
                records.removeAll { it.type == SyncEntityType.TRAINING_CHECKIN }
            }
            // DataStore 設定走獨立 mapper.
            records += settingsKvMapper.snapshotRecords(hlcClock)

            _exportPhase.value = Phase.Collecting(records.size)

            // 2. 編碼明文載荷.
            _exportPhase.value = Phase.Encoding(0.5f)
            val manifest = BackupCodec.Manifest(
                // v2 = v18 家人成員格式(含 MEMBER record + memberId 欄位)。
                manifestVersion = 2,
                sourcePlatform = "android",
                hlcNodeIdHex = localNodeIdHex,
                includesChat = options.includeChat,
                includesTrainingCheckins = options.includeTrainingCheckins,
            )
            val plaintext = BackupCodec.encodePayload(manifest, records)
            _exportPhase.value = Phase.Encoding(1f)

            // 3. 推導 KEK / 產生 DEK / 雙重包裝.
            _exportPhase.value = Phase.Encrypting
            val entropy = RecoveryCode.decode(passphrase)
                ?: throw IllegalArgumentException(ServiceLocator.context.getString(R.string.backup_err_recovery_format))
            val kdfSalt = BackupCrypto.randomSalt()
            val kdfParams = BackupCrypto.KdfParams()
            val passphraseStr = entropy.toHexString()
            val kek = BackupCrypto.deriveKekArgon2id(passphraseStr, kdfSalt, kdfParams)
            val dek = BackupCrypto.newDek()
            val recoveryWrap = BackupCrypto.wrapDek(dek, kek)
            val keystoreWrap = if (options.includeKeystoreWrap) {
                runCatching { BackupCrypto.wrapDekWithKeystore(dek) }
                    .onFailure { Log.w(TAG, "Keystore wrap unavailable") }
                    .getOrNull()
            } else null

            // 4. 編碼 header(此時還不知 record_count 之後可調的 case,
            //    但 record_count 已知;header bytes 是 AEAD AAD,確定後不能變).
            val aeadNonce = BackupCrypto.randomNonce()
            val header = BackupCodec.Header(
                formatVersion = BackupContainer.FORMAT_VERSION,
                sourcePlatform = "android",
                sourceAppVer = "$appVersionName+$appVersionCode",
                contentVersion = 1,
                createdAtMs = System.currentTimeMillis(),
                payloadSize = plaintext.size.toLong(),
                kdfSalt = kdfSalt,
                kdfParams = kdfParams,
                aeadAlg = "AES-256-GCM",
                aeadNonce = aeadNonce,
                keystoreWrap = keystoreWrap?.let {
                    BackupCodec.KeystoreWrapRef(BackupCrypto.KEYSTORE_ALIAS, it)
                },
                recoveryWrap = BackupCodec.RecoveryWrapRef(recoveryWrap),
                recordCount = records.size,
                includesChat = options.includeChat,
            )
            val headerBytes = BackupCodec.encodeHeader(header)

            // 5. 加密 payload(把 header bytes 當 AAD,任何竄改都會讓 AEAD tag 認證失敗).
            val ciphertext = BackupCrypto.encryptPayload(plaintext, dek, aeadNonce, aad = headerBytes)

            // 6. 寫 container.
            _exportPhase.value = Phase.Writing
            BackupContainer.write(out, headerBytes, ciphertext)

            val totalBytes = BackupContainer.MAGIC.size + 2L + 2L + headerBytes.size + ciphertext.size
            Phase.Success(byteCount = totalBytes, recordCount = records.size).also { _exportPhase.value = it }
        } catch (t: Throwable) {
            Log.e(TAG, "export failed")
            _exportPhase.value = Phase.Failure(IOException("Export failed"))
            throw t
        }
    }

    /** Inspect both modes with a single decryption. No source snapshot, sink, owner creation or clock tick. */
    suspend fun preview(input: InputStream, passphrase: String?): RestorePreviews = operation.withLock {
        importing {
            BackupInspection.read(input, passphrase, hlcClock).use { backup ->
                _importPhase.value = Phase.Collecting(backup.header.recordCount)
                previews.preview(backup).also { _importPhase.value = Phase.Idle }
            }
        }
    }

    /** The caller must reopen the original source for confirmation. Nothing relies on a path or file ID. */
    suspend fun restore(
        input: InputStream,
        passphrase: String?,
        preview: RestorePreview,
    ): RestoreResult = operation.withLock {
        importing {
            require(preview.canRestore) { "Unsafe replacement" }
            val committed = BackupInspection.read(input, passphrase, hlcClock, preview.sourceFingerprint).use {
                applyRoom(it, preview)
            }
            // Release the authenticated buffer before the post-commit steps. Neither
            // WorkManager nor DataStore participates in the Room transaction.
            withContext(NonCancellable) {
                committed.stopped.forEach { id ->
                    runCatching { cancelForSchedule(id) }
                        .onFailure { Log.w(TAG, "Reminder cancellation failed") }
                }
                runCatching { scheduleActive() }
                    .onFailure { Log.w(TAG, "Reminder scheduling failed") }
                val result = committed.room.finishSettings(committed.settings, settingsKvMapper::applyRestore)
                val written = RestoreDecision.entries.filter { it.writesData }.sumOf { result.total(it) }
                _importPhase.value = Phase.Success(
                    byteCount = committed.header.payloadSize + BackupCrypto.GCM_TAG_BYTES,
                    recordCount = written,
                    skippedCount = committed.header.recordCount - written,
                )
                result
            }
        }
    }

    private suspend fun applyRoom(backup: BackupInspection, preview: RestorePreview): Committed =
        chatRepository.withBackupImageCleanup {
            try {
                database.withGatedTransaction {
                    val local = previews.snapshot(backup)
                    preview.verify(backup.fingerprint, local.fingerprint)
                    val plan = RestorePlanBuilder(backup, local, preview.mode)
                    val schedules = database.medicationScheduleDao()
                    val enabledBefore = schedules.allEnabled().mapTo(mutableSetOf()) { it.id }

                    _importPhase.value = Phase.Writing
                    val revoked = careGrants.revokeAll()
                    if (preview.mode == ImportMode.Replace) {
                        clearSyncTables()
                        invalidateOwnerCache()
                    }
                    if (plan.legacy) ensureOwnerId()
                    val result = plan.apply(sinkFactory(), revoked) { group ->
                        database.workoutTemplateDao().replace(group.template, group.items)
                    }
                    preview.verifyRoomResult(result)
                    check(database.memberDao().getOwner() != null) { "Missing owner after restore" }
                    val stopped = enabledBefore - schedules.allEnabled().map { it.id }
                    // Fail closed before restored records become visible. Even an older
                    // backup with no preferences can change the owner's training history.
                    revokeTrainingCloudConsent()
                    // Advancing once past the maximum is sufficient even for a 100k-row restore.
                    backup.highWater?.let { hlcClock.observe(it) }
                    Committed(result, stopped, local.settings, backup.header)
                }
            } catch (failure: Throwable) {
                // A synthetic legacy owner may have been cached before a rollback.
                if (_importPhase.value == Phase.Writing) invalidateOwnerCache()
                throw failure
            }
        }

    suspend fun retrySettings(result: RestoreResult): RestoreResult = operation.withLock {
        val retry = result.retry ?: return@withLock result
        result.finishSettings(retry.plan, settingsKvMapper::applyRestore)
    }

    private class Committed(
        val room: RestoreResult,
        val stopped: Set<String>,
        val settings: SettingsRestorePlan,
        val header: BackupCodec.Header,
    )

    private suspend fun <T> importing(block: suspend () -> T): T {
        _exportPhase.value = Phase.Idle
        _importPhase.value = Phase.Collecting(0)
        try {
            return block()
        } catch (cancelled: CancellationException) {
            _importPhase.value = Phase.Idle
            throw cancelled
        } catch (failure: Throwable) {
            // Keep provider errors and record contents out of logs and long-lived UI state.
            _importPhase.value = Phase.Failure(IOException("Restore failed"))
            throw failure
        }
    }

    /**
     * Replace 模式: 清空 sync 表 + tombstones.
     * 不碰 sync_device / sync_outbox(LAN 配對狀態) 與 user_settings DataStore.
     *
     * 呼叫端([restore])已經在 Room withTransaction 內,這裡不再自己開
     * transaction — 這樣失敗/取消時清空與套用會一起回滾.
     */
    private fun clearSyncTables() {
        val db = database.openHelper.writableDatabase
        // CASCADE 會帶走子表(route_point, medication_schedule, coach_task,
        // set_log, chat_message, reading_tag),所以順序不嚴格但這樣寫比較清楚.
        db.execSQL("DELETE FROM reading_tag")
        db.execSQL("DELETE FROM tag")
        db.execSQL("DELETE FROM training_task_session")
        db.execSQL("DELETE FROM training_task_detail")
        db.execSQL("DELETE FROM training_week")
        db.execSQL("DELETE FROM training_feedback")
        db.execSQL("DELETE FROM training_checkin")
        db.execSQL("DELETE FROM training_profile")
        db.execSQL("DELETE FROM route_point")
        db.execSQL("DELETE FROM exercise_session")
        db.execSQL("DELETE FROM medication_schedule")
        db.execSQL("DELETE FROM medication_dose")
        db.execSQL("DELETE FROM medication_revision")
        db.execSQL("DELETE FROM medication")
        db.execSQL("DELETE FROM daily_step_log")
        db.execSQL("DELETE FROM achievement")
        db.execSQL("DELETE FROM coach_task")
        db.execSQL("DELETE FROM coach_plan")
        db.execSQL("DELETE FROM sleep_log")
        db.execSQL("DELETE FROM diet_check")
        db.execSQL("DELETE FROM food_log")
        db.execSQL("DELETE FROM set_log")
        db.execSQL("DELETE FROM strength_workout_session")
        db.execSQL("DELETE FROM strength_workout_template_item")
        db.execSQL("DELETE FROM strength_workout_template")
        db.execSQL("DELETE FROM exercise_catalog_item")
        db.execSQL("DELETE FROM bp_workout_association")
        db.execSQL("DELETE FROM chat_message")
        db.execSQL("DELETE FROM chat_session")
        db.execSQL("DELETE FROM bp_reading")
        // glucose_reading (v19) — cleared like any other sync table; restored from
        // the backup's GLUCOSE_READING records (a pre-v19 backup simply has none).
        db.execSQL("DELETE FROM glucose_reading")
        db.execSQL("DELETE FROM weight_log")
        db.execSQL("DELETE FROM user_profile")
        // member (v18) — cleared like any other sync table; the owner is then
        // restored from the backup's MEMBER records, or synthesised by
        // [ensureOwnerId] when importing a pre-v18 (member-less) backup.
        db.execSQL("DELETE FROM member")
        db.execSQL("DELETE FROM tombstone")
    }

    companion object {
        // v23 removed schedules and their parent in the same transaction,
        // using the same HLC. Restore the parent first so the schedule mapper
        // can distinguish a discontinuation from an ordinary schedule edit.
        internal fun recordsInRestoreOrder(records: List<SyncRecord>): Sequence<SyncRecord> {
            if (records.none { it.type == SyncEntityType.MEDICATION && it.isTombstone }) {
                return records.asSequence()
            }
            fun scheduleDelete(record: SyncRecord) =
                record.type == SyncEntityType.MEDICATION_SCHEDULE && record.isTombstone
            return records.asSequence().filterNot(::scheduleDelete) + records.asSequence().filter(::scheduleDelete)
        }

        /** Validate the entire batch before revocation, Replace deletion, settings or row writes. */
        internal suspend fun <T> withValidatedRestoreRecords(
            records: List<SyncRecord>,
            clock: HlcClock,
            restore: suspend () -> T,
        ): T {
            records.forEach { clock.validateRemote(it.hlc) }
            return restore()
        }

        private const val TAG = "BackupManager"
    }
}
