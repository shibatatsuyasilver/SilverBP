package com.silverbp.android.backup

import com.silverbp.android.core.db.SilverBpDatabase
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class BackupPolicyTest {
    @Test
    fun `restore rejects database copies and all their sidecars`() {
        for (suffix in listOf("", ".bak", ".mig", ".tmp")) {
            for (sidecar in listOf("", "-wal", "-shm", "-journal")) {
                val file = File("/data/databases/silverbp.db$suffix$sidecar")
                assertTrue(file.name, SilverBpBackupAgent.isHealthSensitive(file))
            }
        }
        assertTrue(SilverBpBackupAgent.isHealthSensitive(File("user_settings.preferences_pb")))
        assertTrue(SilverBpBackupAgent.isHealthSensitive(File("silverbp.dbkey.xml")))
        assertFalse(SilverBpBackupAgent.isHealthSensitive(File("appearance.xml")))
        assertFalse(SilverBpBackupAgent.isHealthSensitive(File("silverbp.dbnotes.txt")))
    }

    @Test
    fun `all system backup paths exclude entire health database directory`() {
        for ((file, sections) in mapOf(
            "backup_rules.xml" to listOf("full-backup-content"),
            "data_extraction_rules.xml" to listOf("cloud-backup", "device-transfer"),
        )) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/xml/$file"))
            for (section in sections) {
                val excludes = (doc.getElementsByTagName(section).item(0) as Element).getElementsByTagName("exclude")
                assertTrue("$file: $section", (0 until excludes.length).any {
                    val node = excludes.item(it) as Element
                    node.getAttribute("domain") == "database" && node.getAttribute("path") == "."
                })
            }
        }
    }

    @Test
    fun `export header manifest and exported Room schema agree`() {
        val header = BackupCodec.Header(
            formatVersion = BackupContainer.FORMAT_VERSION, sourcePlatform = "android", sourceAppVer = "test",
            contentVersion = 1, createdAtMs = 1, payloadSize = 0, kdfSalt = ByteArray(16),
            kdfParams = BackupCrypto.KdfParams(), aeadAlg = "AES-256-GCM", aeadNonce = ByteArray(12),
            keystoreWrap = null,
            recoveryWrap = BackupCodec.RecoveryWrapRef(BackupCrypto.KeyWrap(ByteArray(12), ByteArray(48))),
            recordCount = 0, includesChat = false,
        )
        val manifest = BackupCodec.Manifest(
            manifestVersion = 2, sourcePlatform = "android", hlcNodeIdHex = "test", includesChat = false,
        )
        val schema = JSONObject(File("schemas/com.silverbp.android.core.db.SilverBpDatabase/${SilverBpDatabase.VERSION}.json").readText())
        assertEquals(schema.getJSONObject("database").getInt("version"), SilverBpDatabase.VERSION)
        assertEquals(SilverBpDatabase.VERSION, BackupCodec.decodeHeader(BackupCodec.encodeHeader(header)).schemaVersion)
        assertEquals(SilverBpDatabase.VERSION, BackupCodec.decodeManifest(BackupCodec.encodeManifest(manifest)).schemaVersion)
    }
}
