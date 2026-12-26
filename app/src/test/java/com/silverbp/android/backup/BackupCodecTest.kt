package com.silverbp.android.backup

import com.silverbp.android.sync.engine.Hlc
import com.silverbp.android.sync.engine.SyncEntityType
import com.silverbp.android.sync.engine.SyncRecord
import com.silverbp.android.sync.engine.SyncValue
import com.silverbp.android.sync.transport.CborWriter
import com.silverbp.android.sync.transport.SyncFraming
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

class BackupCodecTest {
    @Test fun `header manifest and nested crypto maps reject duplicate fields`() {
        val header = BackupCodec.encodeHeader(validImportHeader())
        val duplicateHeader = header.copyOf().apply { this[0] = (this[0] + 1).toByte() } + byteArrayOf(1, 1)
        assertFailsWithMessage("Duplicate") { BackupCodec.decodeHeader(duplicateHeader) }
        val manifest = BackupCodec.encodeManifest(sampleManifest())
        val duplicateManifest = manifest.copyOf().apply { this[0] = (this[0] + 1).toByte() } + byteArrayOf(1, 1)
        assertFailsWithMessage("Duplicate") { BackupCodec.decodeManifest(duplicateManifest) }
        for (mapKey in listOf(9L, 12L, 13L)) {
            val writer = CborWriter()
            writer.writeMapHeader(1)
            writer.writeUInt(mapKey)
            writer.writeMapHeader(2)
            repeat(2) {
                writer.writeUInt(2)
                if (mapKey == 9L) writer.writeUInt(65536) else writer.writeBytes(ByteArray(12))
            }
            assertFailsWithMessage("Duplicate") { BackupCodec.decodeHeader(writer.toByteArray()) }
        }
    }

    @Test fun `header and manifest reject trailing CBOR values`() {
        assertFailsWithMessage("Trailing") {
            BackupCodec.decodeHeader(BackupCodec.encodeHeader(validImportHeader()) + byteArrayOf(0))
        }
        assertFailsWithMessage("Trailing") {
            BackupCodec.decodeManifest(BackupCodec.encodeManifest(sampleManifest()) + byteArrayOf(0))
        }
    }

    @Test fun `record blocks are bounded before CBOR decoding`() {
        val payload = appendRawRecordBlock(
            BackupCodec.encodePayload(sampleManifest(), emptyList()),
            ByteArray(SyncFraming.MAX_FRAME_BYTES + 1),
        )
        assertFailsWithMessage("block is too large") { BackupCodec.decodePayload(payload) }
    }

    @Test fun `backup record budget counts unknown records and applies to export and headers`() {
        val unknown = unknownFutureRecordBlock()
        val payload = ByteArrayOutputStream().apply {
            write(BackupCodec.encodePayload(sampleManifest(), emptyList()))
            repeat(BackupCodec.MAX_RECORDS) { writeBlock(unknown) }
        }.toByteArray()
        assertEquals(BackupCodec.MAX_RECORDS, BackupCodec.decodePayload(payload).rawRecordBlockCount)
        assertFailsWithMessage("Too many backup records") {
            BackupCodec.decodePayload(appendRawRecordBlock(payload, unknown))
        }
        assertFailsWithMessage("Too many backup records") {
            BackupCodec.encodePayload(sampleManifest(), List(BackupCodec.MAX_RECORDS + 1) { sampleTombstone() })
        }
        assertFailsWithMessage("record count") {
            BackupCodec.validateHeaderForImport(validImportHeader().copy(recordCount = BackupCodec.MAX_RECORDS + 1), 16)
        }
    }

    @Test fun `unsupported versions and inconsistent manifest metadata are rejected before import`() {
        for (schema in listOf(0, com.silverbp.android.core.db.SilverBpDatabase.VERSION + 1)) {
            assertFailsWithMessage("schema") {
                BackupCodec.validateHeaderForImport(validImportHeader().copy(schemaVersion = schema), 16)
            }
            assertFailsWithMessage("schema") {
                BackupCodec.validateManifestForImport(sampleManifest().copy(schemaVersion = schema), validImportHeader())
            }
        }
        assertFailsWithMessage("content version") {
            BackupCodec.validateHeaderForImport(validImportHeader().copy(contentVersion = 2), 16)
        }
        assertFailsWithMessage("manifest version") {
            BackupCodec.validateManifestForImport(sampleManifest().copy(manifestVersion = 3), validImportHeader())
        }
        assertFailsWithMessage("schema") {
            BackupCodec.validateManifestForImport(sampleManifest().copy(schemaVersion = 11), validImportHeader())
        }
        assertFailsWithMessage("chat metadata") {
            BackupCodec.validateManifestForImport(sampleManifest().copy(includesChat = false), validImportHeader())
        }
        BackupCodec.validateManifestForImport(sampleManifest(), validImportHeader())
        BackupCodec.validateManifestForImport(sampleManifest().copy(manifestVersion = 2), validImportHeader())
    }

    @Test fun `unknown deeply nested CBOR is rejected before stack exhaustion`() {
        val writer = CborWriter()
        writer.writeMapHeader(1)
        writer.writeUInt(999)
        repeat(40) { writer.writeArrayHeader(1) }
        writer.writeUInt(0)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            BackupCodec.decodeHeader(writer.toByteArray())
        }
    }

    @Test fun `manifest integers cannot wrap into supported versions`() {
        val writer = CborWriter()
        writer.writeMapHeader(1)
        writer.writeUInt(1)
        writer.writeUInt(0x1_0000_0001L)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            BackupCodec.decodeManifest(writer.toByteArray())
        }
    }


    @Test fun framedSessionGroupSurvivesIndexedReadAlongsideOlderReadings() {
        val group = (1L..3L).map { sequence ->
            val reading = sampleBpRecord("group-$sequence")
            reading.copy(payload = reading.payload + mapOf(
                17 to SyncValue.Text("owner"), 18 to SyncValue.Text("session"),
                19 to SyncValue.Int64(sequence), 20 to SyncValue.Int64(3),
                21 to SyncValue.Int64(60), 22 to SyncValue.Int64(1_700_000_123_000L),
            ))
        }
        val all = group + sampleBpRecord("legacy")
        val bytes = BackupCodec.encodePayload(sampleManifest().copy(schemaVersion = 25), all)
        val offsets = mutableListOf<Int>()
        val summary = BackupCodec.scanPayload(bytes, bytes.size) { offset, _ -> offsets.add(offset) }
        assertEquals(4, summary.recordCounts[SyncEntityType.BP_READING])
        assertEquals(all, offsets.map { BackupCodec.recordAt(bytes, it, bytes.size) })
    }

    @Test fun oversizedClaimsFailBeforePayloadAllocationOrKeyDerivation() {
        for (header in listOf(
            validImportHeader(payloadSize = BackupCrypto.MAX_PAYLOAD_BYTES + 1),
            validImportHeader().copy(recordCount = BackupCodec.MAX_RECORDS + 1),
        )) {
            val out = ByteArrayOutputStream()
            BackupContainer.write(out, BackupCodec.encodeHeader(header), ByteArray(0))
            org.junit.Assert.assertThrows(BackupLimitException::class.java) {
                BackupContainer.readForRestore(out.toByteArray().inputStream())
            }
        }
    }

    private fun sampleHlc(): Hlc =
        Hlc.of(physicalMs = 1_700_000_000_000L, logical = 0, nodeId = 0x1ABCDEF012345678L)

    private fun sampleManifest() = BackupCodec.Manifest(
        manifestVersion = 1,
        sourcePlatform = "android",
        schemaVersion = 12,
        hlcNodeIdHex = "deadbeefcafebabe",
        includesChat = true,
    )

    private fun sampleBpRecord(pk: String = "row-1") = SyncRecord(
        type = SyncEntityType.BP_READING,
        pk = pk,
        hlc = sampleHlc(),
        deletedAt = null,
        payload = mapOf(
            1 to SyncValue.Int64(120L),
            2 to SyncValue.Int64(80L),
            4 to SyncValue.Int64(1_700_000_000_000L),
            5 to SyncValue.Text("left"),
            10 to SyncValue.Double(0.92),
        ),
    )

    private fun sampleTombstone(pk: String = "row-deleted") = SyncRecord(
        type = SyncEntityType.BP_READING,
        pk = pk,
        hlc = sampleHlc(),
        deletedAt = 1_700_000_500_000L,
        payload = emptyMap(),
    )

    @Test
    fun `manifest round-trips`() {
        val m = sampleManifest()
        val bytes = BackupCodec.encodeManifest(m)
        val decoded = BackupCodec.decodeManifest(bytes)
        assertEquals(m.manifestVersion, decoded.manifestVersion)
        assertEquals(m.sourcePlatform, decoded.sourcePlatform)
        assertEquals(m.schemaVersion, decoded.schemaVersion)
        assertEquals(m.hlcNodeIdHex, decoded.hlcNodeIdHex)
        assertEquals(m.includesChat, decoded.includesChat)
    }

    @Test
    fun `payload round-trips with manifest + records + tombstone`() {
        val manifest = sampleManifest()
        val records = listOf(
            sampleBpRecord("row-1"),
            sampleBpRecord("row-2"),
            sampleTombstone("row-deleted"),
        )

        val bytes = BackupCodec.encodePayload(manifest, records)
        val decodedPayload = BackupCodec.decodePayload(bytes)
        val decodedManifest = decodedPayload.manifest
        val decodedRecords = decodedPayload.records

        assertEquals(manifest.manifestVersion, decodedManifest.manifestVersion)
        assertEquals(records.size, decodedRecords.size)
        assertEquals(records.size, decodedPayload.rawRecordBlockCount)
        assertEquals(records.size, decodedPayload.knownRecordCount)
        assertEquals(0, decodedPayload.skippedUnknownRecordCount)
        for ((orig, dec) in records.zip(decodedRecords)) {
            assertEquals(orig.type, dec.type)
            assertEquals(orig.pk, dec.pk)
            assertEquals(orig.hlc.packed, dec.hlc.packed)
            assertEquals(orig.deletedAt, dec.deletedAt)
        }
    }

    @Test
    fun `payload tolerates zero records (manifest-only)`() {
        val bytes = BackupCodec.encodePayload(sampleManifest(), emptyList())
        val (_, decoded) = BackupCodec.decodePayload(bytes)
        assertTrue(decoded.isEmpty())
    }

    @Test
    fun `payload skips unknown future record type but preserves raw count`() {
        val known = sampleBpRecord("known-row")
        val payload = appendRawRecordBlock(
            BackupCodec.encodePayload(sampleManifest(), listOf(known)),
            unknownFutureRecordBlock(),
        )

        val decoded = BackupCodec.decodePayload(payload)

        assertEquals(2, decoded.rawRecordBlockCount)
        assertEquals(1, decoded.knownRecordCount)
        assertEquals(1, decoded.skippedUnknownRecordCount)
        assertEquals(2, decoded.knownRecordCount + decoded.skippedUnknownRecordCount)
        assertEquals("known-row", decoded.records.single().pk)
        assertEquals(mapOf(9999 to 1), decoded.unknownRecords)
        assertEquals(mapOf(SyncEntityType.BP_READING to 1), decoded.recordCounts)
    }

    @Test
    fun `header encode-decode with keystore wrap`() {
        val header = BackupCodec.Header(
            formatVersion = 1,
            sourcePlatform = "android",
            sourceAppVer = "1.0+1",
            schemaVersion = 12,
            contentVersion = 1,
            createdAtMs = 1_700_000_000_000L,
            payloadSize = 4096L,
            kdfSalt = ByteArray(16) { it.toByte() },
            kdfParams = BackupCrypto.KdfParams(memKib = 65536, iterations = 3, parallelism = 1),
            aeadAlg = "AES-256-GCM",
            aeadNonce = ByteArray(12) { (it + 1).toByte() },
            keystoreWrap = BackupCodec.KeystoreWrapRef(
                alias = "silverbp.backup.v1",
                wrap = BackupCrypto.KeyWrap(
                    iv = ByteArray(12) { (it * 2).toByte() },
                    ciphertextWithTag = ByteArray(48) { (it * 3).toByte() },
                ),
            ),
            recoveryWrap = BackupCodec.RecoveryWrapRef(
                BackupCrypto.KeyWrap(
                    iv = ByteArray(12) { (it * 4).toByte() },
                    ciphertextWithTag = ByteArray(48) { (it * 5).toByte() },
                ),
            ),
            recordCount = 42,
            includesChat = false,
        )
        val bytes = BackupCodec.encodeHeader(header)
        val decoded = BackupCodec.decodeHeader(bytes)

        assertEquals(header.formatVersion, decoded.formatVersion)
        assertEquals(header.sourcePlatform, decoded.sourcePlatform)
        assertEquals(header.sourceAppVer, decoded.sourceAppVer)
        assertEquals(header.schemaVersion, decoded.schemaVersion)
        assertEquals(header.payloadSize, decoded.payloadSize)
        assertArrayEquals(header.kdfSalt, decoded.kdfSalt)
        assertEquals(header.kdfParams.memKib, decoded.kdfParams.memKib)
        assertEquals(header.kdfParams.iterations, decoded.kdfParams.iterations)
        assertEquals(header.aeadAlg, decoded.aeadAlg)
        assertArrayEquals(header.aeadNonce, decoded.aeadNonce)
        assertNotNull(decoded.keystoreWrap)
        assertEquals(header.keystoreWrap!!.alias, decoded.keystoreWrap!!.alias)
        assertArrayEquals(header.keystoreWrap!!.wrap.iv, decoded.keystoreWrap!!.wrap.iv)
        assertArrayEquals(
            header.keystoreWrap!!.wrap.ciphertextWithTag,
            decoded.keystoreWrap!!.wrap.ciphertextWithTag,
        )
        assertArrayEquals(header.recoveryWrap.wrap.iv, decoded.recoveryWrap.wrap.iv)
        assertEquals(header.recordCount, decoded.recordCount)
        assertEquals(header.includesChat, decoded.includesChat)
    }

    @Test
    fun `header encode-decode without keystore wrap`() {
        val header = BackupCodec.Header(
            formatVersion = 1,
            sourcePlatform = "ios",
            sourceAppVer = "1.0+1",
            schemaVersion = 12,
            contentVersion = 1,
            createdAtMs = 0L,
            payloadSize = 0L,
            kdfSalt = ByteArray(16),
            kdfParams = BackupCrypto.KdfParams(),
            aeadAlg = "AES-256-GCM",
            aeadNonce = ByteArray(12),
            keystoreWrap = null,
            recoveryWrap = BackupCodec.RecoveryWrapRef(
                BackupCrypto.KeyWrap(ByteArray(12), ByteArray(48)),
            ),
            recordCount = 0,
            includesChat = true,
        )
        val bytes = BackupCodec.encodeHeader(header)
        val decoded = BackupCodec.decodeHeader(bytes)

        assertNull(decoded.keystoreWrap)
        assertEquals(header.sourcePlatform, decoded.sourcePlatform)
    }

    @Test
    fun `header validation rejects out-of-bounds KDF params before decrypt`() {
        val header = validImportHeader(
            kdfParams = BackupCrypto.KdfParams(
                memKib = BackupCrypto.KDF_MEM_KIB_MAX + 1,
                iterations = 3,
                parallelism = 1,
            ),
            payloadSize = 0L,
        )
        val decoded = BackupCodec.decodeHeader(BackupCodec.encodeHeader(header))

        assertFailsWithMessage("KDF memory") {
            BackupCodec.validateHeaderForImport(decoded, BackupCrypto.GCM_TAG_BYTES)
        }
    }

    private fun unknownFutureRecordBlock(): ByteArray {
        val w = CborWriter()
        w.writeMapHeader(4)
        w.writeUInt(1L); w.writeUInt(9_999L)
        w.writeUInt(2L); w.writeText("future-row")
        w.writeUInt(3L); w.writeText(sampleHlc().packed)
        w.writeUInt(5L); w.writeMapHeader(0)
        return w.toByteArray()
    }

    private fun appendRawRecordBlock(payload: ByteArray, block: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            write(payload)
            writeBlock(block)
        }.toByteArray()

    private fun ByteArrayOutputStream.writeBlock(block: ByteArray) {
        val len = block.size
        write((len ushr 24) and 0xFF)
        write((len ushr 16) and 0xFF)
        write((len ushr 8) and 0xFF)
        write(len and 0xFF)
        write(block)
    }

    private fun validImportHeader(
        kdfParams: BackupCrypto.KdfParams = BackupCrypto.KdfParams(),
        payloadSize: Long = 0L,
    ) = BackupCodec.Header(
        formatVersion = BackupContainer.FORMAT_VERSION,
        sourcePlatform = "android",
        sourceAppVer = "1.0+1",
        schemaVersion = 12,
        contentVersion = 1,
        createdAtMs = 1_700_000_000_000L,
        payloadSize = payloadSize,
        kdfSalt = ByteArray(BackupCrypto.KDF_SALT_BYTES),
        kdfParams = kdfParams,
        aeadAlg = BackupCrypto.AEAD_ALG_AES_256_GCM,
        aeadNonce = ByteArray(BackupCrypto.GCM_NONCE_BYTES),
        keystoreWrap = null,
        recoveryWrap = BackupCodec.RecoveryWrapRef(
            BackupCrypto.KeyWrap(
                ByteArray(BackupCrypto.GCM_NONCE_BYTES),
                ByteArray(BackupCrypto.KEY_WRAP_CIPHERTEXT_BYTES),
            ),
        ),
        recordCount = 0,
        includesChat = true,
    )

    private fun assertFailsWithMessage(messagePart: String, block: () -> Unit) {
        try {
            block()
            fail("Expected failure containing '$messagePart'")
        } catch (t: IllegalArgumentException) {
            assertTrue("Unexpected message: ${t.message}", t.message?.contains(messagePart) == true)
        }
    }
}
