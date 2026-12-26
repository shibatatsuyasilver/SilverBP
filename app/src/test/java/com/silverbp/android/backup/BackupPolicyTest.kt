package com.silverbp.android.backup

import com.silverbp.android.core.db.SilverBpDatabase
import com.silverbp.android.sync.LwwTables
import com.silverbp.android.sync.engine.SyncEntityType
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class BackupPolicyTest {
    private fun exportedDatabase() = JSONObject(
        File("schemas/com.silverbp.android.core.db.SilverBpDatabase/${SilverBpDatabase.VERSION}.json").readText(),
    ).getJSONObject("database")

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
    fun `system backup denies future app data including device protected storage`() {
        for (name in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/xml/$name"))
            val sections = if (name == "backup_rules.xml") listOf("full-backup-content")
                else listOf("cloud-backup", "device-transfer")
            for (section in sections) {
                val nodes = (document.getElementsByTagName(section).item(0) as Element).getElementsByTagName("exclude")
                val domains = (0 until nodes.length).map { nodes.item(it) as Element }
                    .filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }.toSet()
                assertTrue("$name $section", domains.containsAll(setOf("root", "file", "database", "sharedpref", "external",
                    "device_root", "device_file", "device_database", "device_sharedpref")))
            }
        }
    }

    @Test
    fun `template tables are fingerprinted by restore but have no incremental LAN stamps`() {
        val entities = exportedDatabase().getJSONArray("entities")
        for (type in listOf(SyncEntityType.STRENGTH_WORKOUT_TEMPLATE, SyncEntityType.STRENGTH_WORKOUT_TEMPLATE_ITEM)) {
            val table = (0 until entities.length()).map { entities.getJSONObject(it) }
                .single { it.getString("tableName") == type.tableName }
            val key = table.getJSONObject("primaryKey").getJSONArray("columnNames").getString(0)
            assertEquals(key, LwwTables.restoreKey(type))
            assertNull(LwwTables.pkColumnFor(type))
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
        assertEquals(exportedDatabase().getInt("version"), SilverBpDatabase.VERSION)
        assertEquals(SilverBpDatabase.VERSION, BackupCodec.decodeHeader(BackupCodec.encodeHeader(header)).schemaVersion)
        assertEquals(SilverBpDatabase.VERSION, BackupCodec.decodeManifest(BackupCodec.encodeManifest(manifest)).schemaVersion)
    }
}
