package com.silverbp.android.backup

import com.silverbp.android.sync.engine.HlcClock
import com.silverbp.android.sync.engine.SyncRecord
import java.io.ByteArrayOutputStream

/** JVM fixture uses real GCM framing, authentication and key wrapping. Android's native
 * Argon2 is exercised separately in the device round trip. */
internal class RestoreTestBackup(
    records: List<SyncRecord>,
    version: Int = 2,
    includesChat: Boolean = false,
    declaredCount: Int = records.size,
    manifestChat: Boolean = includesChat,
    schema: Int = if (version == 1) 17 else 25,
    payloadOverride: ByteArray? = null,
) {
    val code = RecoveryCode.generate()
    val bytes: ByteArray
    val clock = HlcClock(7, now = { 1_000_000L }, persist = { error("Inspection advanced sync clock") })

    init {
        val manifest = BackupCodec.Manifest(version, "android", schema, "0000000000000001", manifestChat)
        val payload = payloadOverride ?: BackupCodec.encodePayload(manifest, records)
        val dek = BackupCrypto.newDek()
        val header = BackupCodec.Header(
            formatVersion = version, sourcePlatform = "android", sourceAppVer = "test",
            schemaVersion = schema, contentVersion = 1, createdAtMs = 123L, payloadSize = payload.size.toLong(),
            kdfSalt = BackupCrypto.randomSalt(), kdfParams = BackupCrypto.KdfParams(),
            aeadAlg = BackupCrypto.AEAD_ALG_AES_256_GCM, aeadNonce = BackupCrypto.randomNonce(),
            keystoreWrap = null,
            recoveryWrap = BackupCodec.RecoveryWrapRef(BackupCrypto.wrapDek(dek, requireNotNull(RecoveryCode.decode(code)))),
            recordCount = declaredCount, includesChat = includesChat,
        )
        val aad = BackupCodec.encodeHeader(header)
        val out = ByteArrayOutputStream()
        BackupContainer.write(out, aad, BackupCrypto.encryptPayload(payload, dek, header.aeadNonce, aad))
        bytes = out.toByteArray().apply { this[BackupContainer.MAGIC.size + 1] = version.toByte() }
    }

    suspend fun read(
        input: ByteArray = bytes,
        recovery: String? = code,
        expected: String? = null,
    ) = BackupInspection.read(input.inputStream(), recovery, clock, expected) { entropyHex, _, _ ->
        entropyHex.hexToByteArray()
    }
}
