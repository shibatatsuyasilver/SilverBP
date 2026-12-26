package com.silverbp.android.backup

import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/** No database dependencies. One authenticated buffer, one small index, one decoded row at a time. */
internal class BackupInspection private constructor(
    val header: BackupCodec.Header,
    val fingerprint: String,
    private val buffer: ByteArray,
) : Closeable {
    private val length = header.payloadSize.toInt()
    private val offsets = IntArray(header.recordCount)
    private val groups = ByteArray(header.recordCount)
    private var size = 0
    private lateinit var summary: BackupCodec.PayloadSummary
    val recordCounts get() = summary.recordCounts
    val unknownRecords get() = summary.unknownRecords
    var photoReferences = 0
        private set
    var highWater: Hlc? = null
        private set

    private suspend fun index(clock: HlcClock) {
        val context = currentCoroutineContext()
        summary = BackupCodec.scanPayload(buffer, length) { offset, record ->
            context.ensureActive()
            require(size < offsets.size) { "Backup record count mismatch" }
            clock.validateRemote(record.hlc)
            if (record.hlc > (highWater ?: Hlc.ZERO)) highWater = record.hlc
            if (!header.includesChat) {
                require(record.type != SyncEntityType.CHAT_SESSION && record.type != SyncEntityType.CHAT_MESSAGE) {
                    "Unexpected chat record"
                }
            }
            val photoTag = when (record.type) {
                SyncEntityType.BP_READING -> 9
                SyncEntityType.GLUCOSE_READING -> 8
                SyncEntityType.WEIGHT_LOG -> 7
                SyncEntityType.FOOD_LOG -> 5
                else -> null
            }
            if (!record.isTombstone && photoTag != null &&
                !(record.payload[photoTag] as? SyncValue.Text)?.value.isNullOrBlank()
            ) photoReferences++
            offsets[size] = offset
            groups[size++] = when {
                record.type == SyncEntityType.SETTINGS_KV -> SETTINGS
                record.type == SyncEntityType.MEMBER -> MEMBER
                record.type == SyncEntityType.MEDICATION -> MEDICATION
                record.type == SyncEntityType.MEDICATION_REVISION -> REVISION
                record.type == SyncEntityType.STRENGTH_WORKOUT_TEMPLATE ||
                    record.type == SyncEntityType.STRENGTH_WORKOUT_TEMPLATE_ITEM -> TEMPLATE
                record.type == SyncEntityType.MEDICATION_SCHEDULE && record.isTombstone -> SCHEDULE_DELETE
                record.type == SyncEntityType.TRAINING_WEEK -> {
                    // Retire a shared earlier revision before resolving any competing
                    // official plan, regardless of the order the source used.
                    val status = (record.payload[6] as? SyncValue.Text)?.value
                    if (record.isTombstone || status == "superseded") TRAINING else ACTIVE_WEEK
                }
                record.type == SyncEntityType.TRAINING_TASK_DETAIL -> TRAINING_TASK
                record.type == SyncEntityType.TRAINING_TASK_SESSION -> TRAINING_MATCH
                record.type in trainingTypes -> TRAINING
                else -> ROOM
            }
        }
        BackupCodec.validateManifestForImport(summary.manifest, header)
        require(summary.rawRecordBlockCount == header.recordCount) { "Backup record count mismatch" }
    }

    private fun records(group: Byte): Sequence<SyncRecord> = sequence {
        for (i in 0 until size) {
            if (groups[i] == group) yield(BackupCodec.recordAt(buffer, offsets[i], length))
        }
    }

    fun settings() = records(SETTINGS)
    fun members() = records(MEMBER)
    fun trainingMatches() = records(TRAINING_MATCH)
    fun templates() = WorkoutTemplateBackup.decode(records(TEMPLATE))

    // Resolve prescriptions before their doses even if a peer interleaved
    // records. Apply v23 schedule tombstones after the paired parent delete.
    fun roomRecords() = members() + records(MEDICATION) + records(REVISION) + records(ROOM) + records(SCHEDULE_DELETE) +
        records(TRAINING) + records(ACTIVE_WEEK) + records(TRAINING_TASK) + trainingMatches()

    override fun close() = buffer.fill(0)

    companion object {
        private const val MEMBER: Byte = 0
        private const val ROOM: Byte = 1
        private const val SCHEDULE_DELETE: Byte = 2
        private const val SETTINGS: Byte = 3
        private const val MEDICATION: Byte = 4
        private const val REVISION: Byte = 5
        private const val TEMPLATE: Byte = 6
        private const val TRAINING: Byte = 7
        private const val ACTIVE_WEEK: Byte = 8
        private const val TRAINING_TASK: Byte = 9
        private const val TRAINING_MATCH: Byte = 10

        suspend fun read(
            input: InputStream,
            passphrase: String?,
            clock: HlcClock,
            expectedFingerprint: String? = null,
            deriveKey: (String, ByteArray, BackupCrypto.KdfParams) -> ByteArray = BackupCrypto::deriveKekArgon2id,
        ): BackupInspection {
            val digest = MessageDigest.getInstance("SHA-256")
            val (header, parsed) = BackupContainer.readForRestore(DigestInputStream(input, digest))
            val fingerprint = digest.digest().toHexString()
            if (expectedFingerprint != null && fingerprint != expectedFingerprint) throw StaleRestorePreviewException()
            currentCoroutineContext().ensureActive()

            // An explicitly supplied recovery code must authenticate even on the originating device.
            val dek = if (passphrase.isNullOrBlank()) {
                header.keystoreWrap?.let { BackupCrypto.unwrapDekWithKeystore(it.wrap) }
            } else {
                val entropy = RecoveryCode.decode(passphrase) ?: throw InvalidRecoveryCodeException()
                val kek = deriveKey(entropy.toHexString(), header.kdfSalt, header.kdfParams)
                try {
                    BackupCrypto.unwrapDek(header.recoveryWrap.wrap, kek)
                } finally {
                    kek.fill(0)
                    entropy.fill(0)
                }
            } ?: throw InvalidRecoveryCodeException()

            val buffer = parsed.payloadCiphertext
            try {
                val length = BackupCrypto.decryptPayloadInPlace(buffer, dek, header.aeadNonce, parsed.headerCbor)
                require(length.toLong() == header.payloadSize)
                return BackupInspection(header, fingerprint, buffer).also { it.index(clock) }
            } catch (failure: Throwable) {
                buffer.fill(0)
                throw failure
            } finally {
                dek.fill(0)
            }
        }
    }
}
