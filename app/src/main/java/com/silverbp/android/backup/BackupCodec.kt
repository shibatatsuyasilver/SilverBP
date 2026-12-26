package com.silverbp.android.backup

import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.transport.CborReader
import com.silverbp.android.sync.transport.CborWriter
import com.silverbp.android.sync.transport.SyncRecordCodec
import java.io.ByteArrayOutputStream

/**
 * `.sbpbk` 內容編解碼.
 *
 * 兩個關注點:
 *  1. **Header CBOR** — 容器外層 framing 之後立刻接著的 CBOR map,描述加密參數
 *     和 metadata. 內容為整數鍵以維持跨平台對等(iOS 端鍵也是整數).
 *  2. **明文載荷(在 AES-GCM 解密後)** — 採用 length-prefixed CBOR blocks:
 *     ```
 *       manifest_len_u32_be || manifest_cbor
 *       record_len_u32_be   || record_cbor   (×N)
 *     ```
 *     第一個 block 永遠是 manifest;之後每個 block 都是 SyncRecord 編碼,
 *     SyncRecord 自帶 `deletedAt` 可區分 live record vs tombstone.
 *     讀到 EOF 表示沒有更多 record. 不用 CBOR array 是因為它的 header 需要
 *     pre-known 總筆數,對 streaming export 不友善.
 *
 * 每個 record block 的 byte 即是 [SyncRecordCodec.encode] 的位元組原樣輸出 —
 * 整個專案唯一一條 record 對應路徑.
 */
object BackupCodec {
    const val MAX_RECORDS = 100_000

    /** Header CBOR 整數鍵 — 與 plan 對齊,iOS 要逐一鏡像. */
    private object HeaderKey {
        const val FORMAT_VERSION = 1
        const val SOURCE_PLATFORM = 2
        const val SOURCE_APP_VER = 3
        const val SCHEMA_VERSION = 4
        const val CONTENT_VERSION = 5
        const val CREATED_AT_MS = 6
        const val PAYLOAD_SIZE = 7
        const val KDF_SALT = 8
        const val KDF_PARAMS = 9
        const val AEAD_ALG = 10
        const val AEAD_NONCE = 11
        const val KEYSTORE_WRAP = 12
        const val RECOVERY_WRAP = 13
        const val RECORD_COUNT = 14
        const val INCLUDES_CHAT = 15
    }

    private object KdfParamKey {
        const val ALG = 1
        const val MEM_KIB = 2
        const val ITERS = 3
        const val PARALLELISM = 4
    }

    private object WrapKey {
        const val ALIAS = 1
        const val IV = 2
        const val CIPHERTEXT = 3
    }

    private object ManifestKey {
        const val MANIFEST_VERSION = 1
        const val SOURCE_PLATFORM = 2
        const val SCHEMA_VERSION = 3
        const val HLC_NODE_ID_HEX = 4
        const val INCLUDES_CHAT = 5
        const val INCLUDES_TRAINING_CHECKINS = 6
    }

    /** Header CBOR 內容 — encrypted payload 的 metadata + key wrap. */
    data class Header(
        val formatVersion: Int,
        val sourcePlatform: String,
        val sourceAppVer: String,
        val schemaVersion: Int = SilverBpDatabase.VERSION,
        val contentVersion: Int,
        val createdAtMs: Long,
        val payloadSize: Long,
        val kdfSalt: ByteArray,
        val kdfParams: BackupCrypto.KdfParams,
        val aeadAlg: String,
        val aeadNonce: ByteArray,
        val keystoreWrap: KeystoreWrapRef?,
        val recoveryWrap: RecoveryWrapRef,
        val recordCount: Int,
        val includesChat: Boolean,
    ) {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    /** Header 內 keystore wrap 的描述(實際 ciphertext 也在這). */
    data class KeystoreWrapRef(
        val alias: String,
        val wrap: BackupCrypto.KeyWrap,
    )

    /** Header 內 recovery wrap 的描述. */
    data class RecoveryWrapRef(val wrap: BackupCrypto.KeyWrap)

    /** Payload 第一個 block 的內容. */
    data class Manifest(
        val manifestVersion: Int,
        val sourcePlatform: String,
        val schemaVersion: Int = SilverBpDatabase.VERSION,
        val hlcNodeIdHex: String,
        val includesChat: Boolean,
        // Optional v2 key. Older backups predate training or omit this choice.
        val includesTrainingCheckins: Boolean? = null,
    )

    data class DecodedPayload(
        val manifest: Manifest,
        val records: List<SyncRecord>,
        val rawRecordBlockCount: Int,
        val skippedUnknownRecordCount: Int,
        val recordCounts: Map<SyncEntityType, Int>,
        val unknownRecords: Map<Int, Int>,
    ) {
        val knownRecordCount: Int get() = records.size
    }

    internal class PayloadSummary(
        val manifest: Manifest,
        val rawRecordBlockCount: Int,
        val recordCounts: Map<SyncEntityType, Int>,
        val unknownRecords: Map<Int, Int>,
    )

    // ---------------- header ----------------

    fun encodeHeader(h: Header): ByteArray {
        val w = CborWriter()
        // 算 map size: 必填 14 個 + 可選 keystoreWrap.
        val mapSize = if (h.keystoreWrap != null) 15 else 14
        w.writeMapHeader(mapSize)

        w.writeUInt(HeaderKey.FORMAT_VERSION.toLong()); w.writeUInt(h.formatVersion.toLong())
        w.writeUInt(HeaderKey.SOURCE_PLATFORM.toLong()); w.writeText(h.sourcePlatform)
        w.writeUInt(HeaderKey.SOURCE_APP_VER.toLong()); w.writeText(h.sourceAppVer)
        w.writeUInt(HeaderKey.SCHEMA_VERSION.toLong()); w.writeUInt(h.schemaVersion.toLong())
        w.writeUInt(HeaderKey.CONTENT_VERSION.toLong()); w.writeUInt(h.contentVersion.toLong())
        w.writeUInt(HeaderKey.CREATED_AT_MS.toLong()); w.writeUInt(h.createdAtMs)
        w.writeUInt(HeaderKey.PAYLOAD_SIZE.toLong()); w.writeUInt(h.payloadSize)
        w.writeUInt(HeaderKey.KDF_SALT.toLong()); w.writeBytes(h.kdfSalt)

        // kdf_params 子 map.
        w.writeUInt(HeaderKey.KDF_PARAMS.toLong())
        w.writeMapHeader(4)
        w.writeUInt(KdfParamKey.ALG.toLong()); w.writeText(h.kdfParams.alg)
        w.writeUInt(KdfParamKey.MEM_KIB.toLong()); w.writeUInt(h.kdfParams.memKib.toLong())
        w.writeUInt(KdfParamKey.ITERS.toLong()); w.writeUInt(h.kdfParams.iterations.toLong())
        w.writeUInt(KdfParamKey.PARALLELISM.toLong()); w.writeUInt(h.kdfParams.parallelism.toLong())

        w.writeUInt(HeaderKey.AEAD_ALG.toLong()); w.writeText(h.aeadAlg)
        w.writeUInt(HeaderKey.AEAD_NONCE.toLong()); w.writeBytes(h.aeadNonce)

        // keystore_wrap (可選).
        if (h.keystoreWrap != null) {
            w.writeUInt(HeaderKey.KEYSTORE_WRAP.toLong())
            w.writeMapHeader(3)
            w.writeUInt(WrapKey.ALIAS.toLong()); w.writeText(h.keystoreWrap.alias)
            w.writeUInt(WrapKey.IV.toLong()); w.writeBytes(h.keystoreWrap.wrap.iv)
            w.writeUInt(WrapKey.CIPHERTEXT.toLong()); w.writeBytes(h.keystoreWrap.wrap.ciphertextWithTag)
        }

        // recovery_wrap (必填).
        w.writeUInt(HeaderKey.RECOVERY_WRAP.toLong())
        w.writeMapHeader(2)
        w.writeUInt(WrapKey.IV.toLong()); w.writeBytes(h.recoveryWrap.wrap.iv)
        w.writeUInt(WrapKey.CIPHERTEXT.toLong()); w.writeBytes(h.recoveryWrap.wrap.ciphertextWithTag)

        w.writeUInt(HeaderKey.RECORD_COUNT.toLong()); w.writeUInt(h.recordCount.toLong())
        w.writeUInt(HeaderKey.INCLUDES_CHAT.toLong()); w.writeBool(h.includesChat)

        return w.toByteArray()
    }

    fun decodeHeader(bytes: ByteArray): Header {
        require(bytes.size <= BackupContainer.MAX_HEADER_LEN) { "Backup header is too large" }
        val r = CborReader(bytes)
        val entries = r.readMapHeader()

        var formatVersion = 0
        var sourcePlatform = ""
        var sourceAppVer = ""
        var schemaVersion = 0
        var contentVersion = 0
        var createdAtMs = 0L
        var payloadSize = 0L
        var kdfSalt = ByteArray(0)
        var kdfAlg = BackupCrypto.KDF_ALG_ARGON2ID
        var kdfMem = 0; var kdfIters = 0; var kdfPar = 0
        var aeadAlg = ""
        var aeadNonce = ByteArray(0)
        var keystoreWrap: KeystoreWrapRef? = null
        var recoveryWrap: RecoveryWrapRef? = null
        var recordCount = 0
        var includesChat = true

        val seen = HashSet<Int>()
        repeat(entries) {
            when (r.readUniqueKey(seen, "header_key")) {
                HeaderKey.FORMAT_VERSION -> formatVersion = r.readUIntInt("format_version")
                HeaderKey.SOURCE_PLATFORM -> sourcePlatform = r.readText()
                HeaderKey.SOURCE_APP_VER -> sourceAppVer = r.readText()
                HeaderKey.SCHEMA_VERSION -> schemaVersion = r.readUIntInt("schema_version")
                HeaderKey.CONTENT_VERSION -> contentVersion = r.readUIntInt("content_version")
                HeaderKey.CREATED_AT_MS -> createdAtMs = r.readUInt()
                HeaderKey.PAYLOAD_SIZE -> payloadSize = r.readUInt()
                HeaderKey.KDF_SALT -> kdfSalt = r.readBytes()
                HeaderKey.KDF_PARAMS -> {
                    val subEntries = r.readMapHeader()
                    val subSeen = HashSet<Int>()
                    repeat(subEntries) {
                        when (r.readUniqueKey(subSeen, "kdf_param_key")) {
                            KdfParamKey.ALG -> kdfAlg = r.readText()
                            KdfParamKey.MEM_KIB -> kdfMem = r.readUIntInt("kdf.mem_kib")
                            KdfParamKey.ITERS -> kdfIters = r.readUIntInt("kdf.iterations")
                            KdfParamKey.PARALLELISM -> kdfPar = r.readUIntInt("kdf.parallelism")
                            else -> skipValue(r)
                        }
                    }
                }
                HeaderKey.AEAD_ALG -> aeadAlg = r.readText()
                HeaderKey.AEAD_NONCE -> aeadNonce = r.readBytes()
                HeaderKey.KEYSTORE_WRAP -> {
                    if (r.isNextNull()) {
                        r.consumeNull()
                    } else {
                        val sub = r.readMapHeader()
                        var alias = ""
                        var iv = ByteArray(0)
                        var ct = ByteArray(0)
                        val subSeen = HashSet<Int>()
                        repeat(sub) {
                            when (r.readUniqueKey(subSeen, "keystore_wrap_key")) {
                                WrapKey.ALIAS -> alias = r.readText()
                                WrapKey.IV -> iv = r.readBytes()
                                WrapKey.CIPHERTEXT -> ct = r.readBytes()
                                else -> skipValue(r)
                            }
                        }
                        keystoreWrap = KeystoreWrapRef(alias, BackupCrypto.KeyWrap(iv, ct))
                    }
                }
                HeaderKey.RECOVERY_WRAP -> {
                    val sub = r.readMapHeader()
                    var iv = ByteArray(0)
                    var ct = ByteArray(0)
                    val subSeen = HashSet<Int>()
                    repeat(sub) {
                        when (r.readUniqueKey(subSeen, "recovery_wrap_key")) {
                            WrapKey.IV -> iv = r.readBytes()
                            WrapKey.CIPHERTEXT -> ct = r.readBytes()
                            else -> skipValue(r)
                        }
                    }
                    recoveryWrap = RecoveryWrapRef(BackupCrypto.KeyWrap(iv, ct))
                }
                HeaderKey.RECORD_COUNT -> recordCount = r.readUIntInt("record_count")
                HeaderKey.INCLUDES_CHAT -> includesChat = r.readBool()
                else -> skipValue(r) // forward-compat: skip unknown keys
            }
        }

        require(r.remaining == 0) { "Trailing backup header data" }
        return Header(
            formatVersion = formatVersion,
            sourcePlatform = sourcePlatform,
            sourceAppVer = sourceAppVer,
            schemaVersion = schemaVersion,
            contentVersion = contentVersion,
            createdAtMs = createdAtMs,
            payloadSize = payloadSize,
            kdfSalt = kdfSalt,
            kdfParams = BackupCrypto.KdfParams(
                memKib = kdfMem,
                iterations = kdfIters,
                parallelism = kdfPar,
                alg = kdfAlg,
            ),
            aeadAlg = aeadAlg,
            aeadNonce = aeadNonce,
            keystoreWrap = keystoreWrap,
            recoveryWrap = requireNotNull(recoveryWrap) { "recovery_wrap missing" },
            recordCount = recordCount,
            includesChat = includesChat,
        )
    }

    fun validateHeaderForImport(
        header: Header,
        payloadCiphertextSize: Int,
        containerVersion: Int? = null,
    ) {
        require(header.formatVersion in BackupContainer.MIN_SUPPORTED_VERSION..BackupContainer.FORMAT_VERSION) {
            "Unsupported backup header format version: ${header.formatVersion}"
        }
        if (containerVersion != null) {
            require(header.formatVersion == containerVersion) {
                "Backup header version ${header.formatVersion} does not match container version $containerVersion"
            }
        }
        require(header.contentVersion == 1) { "Unsupported backup content version: ${header.contentVersion}" }
        require(header.schemaVersion in 1..SilverBpDatabase.VERSION) { "Unsupported backup schema version" }
        require(header.recordCount in 0..MAX_RECORDS) { "Backup record count out of range: ${header.recordCount}" }
        require(header.aeadAlg == BackupCrypto.AEAD_ALG_AES_256_GCM) {
            "Unsupported backup AEAD algorithm: ${header.aeadAlg}"
        }
        require(header.aeadNonce.size == BackupCrypto.GCM_NONCE_BYTES) {
            "Backup AEAD nonce must be ${BackupCrypto.GCM_NONCE_BYTES} bytes"
        }
        BackupCrypto.validatePayloadCiphertextSize(header.payloadSize, payloadCiphertextSize)
        BackupCrypto.validateKdfInputs(header.kdfSalt, header.kdfParams)
        BackupCrypto.validateKeyWrap(header.recoveryWrap.wrap, "Recovery wrap")
        header.keystoreWrap?.let { BackupCrypto.validateKeyWrap(it.wrap, "Keystore wrap") }
    }

    fun validateManifestForImport(manifest: Manifest, header: Header) {
        require(manifest.manifestVersion in 1..2) { "Unsupported backup manifest version" }
        require(manifest.schemaVersion in 1..SilverBpDatabase.VERSION &&
            manifest.schemaVersion == header.schemaVersion) { "Inconsistent backup schema version" }
        require(manifest.includesChat == header.includesChat) { "Inconsistent backup chat metadata" }
    }

    // ---------------- payload (length-prefixed CBOR blocks) ----------------

    /** 編碼 manifest map. */
    fun encodeManifest(m: Manifest): ByteArray {
        val w = CborWriter()
        w.writeMapHeader(if (m.includesTrainingCheckins == null) 5 else 6)
        w.writeUInt(ManifestKey.MANIFEST_VERSION.toLong()); w.writeUInt(m.manifestVersion.toLong())
        w.writeUInt(ManifestKey.SOURCE_PLATFORM.toLong()); w.writeText(m.sourcePlatform)
        w.writeUInt(ManifestKey.SCHEMA_VERSION.toLong()); w.writeUInt(m.schemaVersion.toLong())
        w.writeUInt(ManifestKey.HLC_NODE_ID_HEX.toLong()); w.writeText(m.hlcNodeIdHex)
        w.writeUInt(ManifestKey.INCLUDES_CHAT.toLong()); w.writeBool(m.includesChat)
        m.includesTrainingCheckins?.let {
            w.writeUInt(ManifestKey.INCLUDES_TRAINING_CHECKINS.toLong())
            w.writeBool(it)
        }
        return w.toByteArray()
    }

    fun decodeManifest(bytes: ByteArray): Manifest {
        val r = CborReader(bytes)
        val entries = r.readMapHeader()
        var version = 0
        var platform = ""
        var schema = 0
        var nodeId = ""
        var includesChat = true
        var includesTrainingCheckins: Boolean? = null
        val seen = HashSet<Int>()
        repeat(entries) {
            when (r.readUniqueKey(seen, "manifest_key")) {
                ManifestKey.MANIFEST_VERSION -> version = r.readUIntInt("manifest_version")
                ManifestKey.SOURCE_PLATFORM -> platform = r.readText()
                ManifestKey.SCHEMA_VERSION -> schema = r.readUIntInt("schema_version")
                ManifestKey.HLC_NODE_ID_HEX -> nodeId = r.readText()
                ManifestKey.INCLUDES_CHAT -> includesChat = r.readBool()
                ManifestKey.INCLUDES_TRAINING_CHECKINS -> includesTrainingCheckins = r.readBool()
                else -> skipValue(r)
            }
        }
        require(r.remaining == 0) { "Trailing backup manifest data" }
        return Manifest(version, platform, schema, nodeId, includesChat, includesTrainingCheckins)
    }

    /**
     * 編碼整個明文載荷 — manifest + records 的 length-prefixed 串接.
     * Records 可以是 live 或 tombstone(透過 SyncRecord.deletedAt 區分).
     */
    fun encodePayload(manifest: Manifest, records: List<SyncRecord>): ByteArray {
        require(records.size <= MAX_RECORDS) { "Too many backup records" }
        val out = ByteArrayOutputStream()
        writeBlock(out, encodeManifest(manifest))
        for (rec in records) {
            writeBlock(out, SyncRecordCodec.encode(rec))
        }
        return out.toByteArray()
    }

    /** 解碼明文載荷,回傳 manifest + 解出的 record 列表(包含 tombstones). */
    fun decodePayload(bytes: ByteArray): DecodedPayload {
        val records = ArrayList<SyncRecord>()
        val summary = scanPayload(bytes, bytes.size) { _, record -> records += record }
        return DecodedPayload(
            summary.manifest, records, summary.rawRecordBlockCount,
            summary.unknownRecords.values.sum(), summary.recordCounts, summary.unknownRecords,
        )
    }

    /** Validate every block, but let restore retain offsets instead of 100k payload maps. */
    internal fun scanPayload(
        bytes: ByteArray,
        length: Int,
        onRecord: (offset: Int, record: SyncRecord) -> Unit,
    ): PayloadSummary {
        require(length in 0..bytes.size && length <= BackupCrypto.MAX_PAYLOAD_BYTES) { "Backup exceeds the size limit" }
        val (manifestBytes, afterManifest) = readBlock(bytes, 0, length)
            ?: error("Backup payload missing manifest block")
        val manifest = decodeManifest(manifestBytes)
        val counts = mutableMapOf<SyncEntityType, Int>()
        val unknown = mutableMapOf<Int, Int>()
        var pos = afterManifest
        var blocks = 0
        while (pos < length) {
            require(++blocks <= MAX_RECORDS) { "Too many backup records" }
            val (block, after) = readBlock(bytes, pos, length)
                ?: error("Truncated record block at offset $pos")
            val record = SyncRecordCodec.decodeOrNull(block) { tag ->
                unknown[tag] = (unknown[tag] ?: 0) + 1
            }
            if (record != null) {
                require(manifest.includesTrainingCheckins != false || record.type != SyncEntityType.TRAINING_CHECKIN) {
                    "Unexpected training check-in"
                }
                counts[record.type] = (counts[record.type] ?: 0) + 1
                onRecord(pos, record)
            }
            pos = after
        }
        return PayloadSummary(manifest, blocks, counts, unknown)
    }

    internal fun recordAt(bytes: ByteArray, offset: Int, length: Int): SyncRecord =
        SyncRecordCodec.decode(requireNotNull(readBlock(bytes, offset, length)).first)

    // ---------------- block framing helpers ----------------

    private fun writeBlock(out: ByteArrayOutputStream, block: ByteArray) {
        val len = block.size
        require(len <= com.silverbp.android.sync.transport.SyncFraming.MAX_FRAME_BYTES) { "Backup record is too large" }
        require(out.size().toLong() + 4 + len <= BackupCrypto.MAX_PAYLOAD_BYTES) { "Backup exceeds the size limit" }
        out.write((len ushr 24) and 0xFF)
        out.write((len ushr 16) and 0xFF)
        out.write((len ushr 8) and 0xFF)
        out.write(len and 0xFF)
        out.write(block)
    }

    /** 從 [pos] 讀取一個 length-prefixed block;回傳 (blockBytes, nextPos). */
    private fun readBlock(bytes: ByteArray, pos: Int, length: Int): Pair<ByteArray, Int>? {
        if (pos + 4 > length) return null
        val len =
            ((bytes[pos].toInt() and 0xFF) shl 24) or
                ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
        if (len < 0 || len > length - pos - 4) return null
        require(len <= com.silverbp.android.sync.transport.SyncFraming.MAX_FRAME_BYTES) { "Backup block is too large" }
        val block = bytes.copyOfRange(pos + 4, pos + 4 + len)
        return block to (pos + 4 + len)
    }

    private fun CborReader.readUIntInt(field: String): Int {
        val value = readUInt()
        require(value <= Int.MAX_VALUE) { "$field too large: $value" }
        return value.toInt()
    }

    private fun CborReader.readUniqueKey(seen: MutableSet<Int>, field: String): Int =
        readUIntInt(field).also { require(seen.add(it)) { "Duplicate backup field: $field" } }

    // ---------------- CBOR skip (for forward-compat unknown keys) ----------------

    /**
     * 跳過一個 CBOR value(用於 forward-compat 略過未來新增的 header 欄位).
     * 重複實作但和 SyncRecordCodec 的版本對齊.
     */
    private fun skipValue(r: CborReader, depth: Int = 0) {
        require(depth <= 32) { "Backup CBOR nesting is too deep" }
        if (r.isNextNull()) { r.consumeNull(); return }
        when (val mt = r.peekMajorType()) {
            com.silverbp.android.sync.transport.Cbor.MT_UINT,
            com.silverbp.android.sync.transport.Cbor.MT_NINT -> r.readInt()
            com.silverbp.android.sync.transport.Cbor.MT_TEXT -> r.readText()
            com.silverbp.android.sync.transport.Cbor.MT_BYTES -> r.readBytes()
            com.silverbp.android.sync.transport.Cbor.MT_ARRAY -> {
                val n = r.readArrayHeader()
                repeat(n) { skipValue(r, depth + 1) }
            }
            com.silverbp.android.sync.transport.Cbor.MT_MAP -> {
                val n = r.readMapHeader()
                repeat(n) { skipValue(r, depth + 1); skipValue(r, depth + 1) }
            }
            com.silverbp.android.sync.transport.Cbor.MT_SIMPLE -> {
                val info = r.peekFirstByte() and 0x1F
                if (info == com.silverbp.android.sync.transport.Cbor.SIMPLE_FLOAT64) r.readDouble()
                else r.readBool()
            }
            else -> error("CBOR: cannot skip major type $mt")
        }
    }
}
