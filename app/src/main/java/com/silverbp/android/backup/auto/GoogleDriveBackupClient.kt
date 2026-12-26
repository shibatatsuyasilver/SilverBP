package com.silverbp.android.backup.auto

import com.silverbp.android.backup.BackupContainer
import com.silverbp.android.backup.BackupLimitException
import com.silverbp.android.backup.readBounded
import com.silverbp.android.core.network.readLimitedText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream

/**
 * Minimal Drive v3 REST client for the SilverBP backup feature.
 *
 * Uses 5 endpoints, all against the user's `appDataFolder` (hidden per-app
 * private space):
 *  - multipart upload  (POST /upload/drive/v3/files?uploadType=multipart)
 *  - list              (GET /drive/v3/files?spaces=appDataFolder…)
 *  - delete            (DELETE /drive/v3/files/{id})
 *  - download          (GET /drive/v3/files/{id}?alt=media)
 *  - whoami            (GET /drive/v3/about?fields=user) — gives us email +
 *    permissionId so we don't need the OAuth Web Client ID / id_token path.
 *
 * Hand-rolled because `google-api-services-drive` would pull Guava +
 * j2objc-annotations + the whole google-api-client tree (>2 MB APK weight)
 * for these five calls.
 *
 * Caller passes an [OkHttpClient] so we share the project's existing
 * connection pool / interceptors.
 */
class GoogleDriveBackupClient(private val http: OkHttpClient) {

    data class DriveBackupFile(
        val id: String,
        val name: String,
        /** RFC 3339 timestamp from Drive (e.g. `2026-05-27T08:00:00.000Z`). */
        val createdTime: String,
        val sizeBytes: Long,
        val appProperties: Map<String, String> = emptyMap(),
    )

    data class DriveUser(
        val email: String,
        /** Stable identifier for the Google account (not the email). */
        val permissionId: String,
    )

    /**
     * Upload [bytes] as `application/octet-stream` to appDataFolder with the
     * given file name. Returns the new file's Drive id.
     */
    suspend fun upload(
        bytes: ByteArray,
        fileName: String,
        accessToken: String,
    ): String = withContext(Dispatchers.IO) {
        val metaJson = JSONObject().apply {
            put("name", normalizeBackupFileName(fileName))
            put("mimeType", BACKUP_MEDIA_TYPE)
            put("parents", JSONArray().put("appDataFolder"))
            put(
                "appProperties",
                JSONObject().put(BACKUP_APP_PROPERTY_KEY, BACKUP_APP_PROPERTY_VALUE),
            )
        }.toString()
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metaJson.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .addPart(bytes.toRequestBody(BACKUP_MEDIA_TYPE.toMediaType()))
            .build()
        val request = Request.Builder()
            .url("$UPLOAD_BASE/files?uploadType=multipart&fields=id")
            .header("Authorization", "Bearer $accessToken")
            .post(body)
            .build()
        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Drive upload HTTP ${resp.code}")
            }
            val payload = resp.body?.readLimitedText().orEmpty()
            JSONObject(payload).getString("id")
        }
    }

    /**
     * List existing backup files in appDataFolder, newest first. Page size
     * capped at 100 — for the auto-backup feature with a 5-file retention
     * cap, one page is always enough.
     */
    suspend fun listBackups(accessToken: String): List<DriveBackupFile> = withContext(Dispatchers.IO) {
        // List by name prefix only (within the hidden appDataFolder). We do NOT
        // require our `appProperties` tag here, so cross-platform backups — e.g.
        // the iOS app, which uploads the same `SilverBP-Backup-*.sbpbk` files but
        // historically without the tag — still appear in the restore picker.
        // Deletion stays strict (see [isSilverBpBackup] / [isDeletableBackup]).
        val query = "trashed = false " +
            "and name contains '$BACKUP_NAME_PREFIX'"
        val url = "$API_BASE/files".toHttpUrl().newBuilder()
            .addQueryParameter("spaces", "appDataFolder")
            .addQueryParameter("q", query)
            .addQueryParameter("orderBy", "createdTime desc")
            .addQueryParameter("pageSize", "100")
            .addQueryParameter("fields", "files(id,name,createdTime,size,appProperties)")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Drive list HTTP ${resp.code}")
            }
            val payload = resp.body?.readLimitedText().orEmpty()
            val files = JSONObject(payload).optJSONArray("files") ?: JSONArray()
            (0 until files.length()).mapNotNull { i ->
                val f = files.getJSONObject(i)
                val appProperties = f.optStringMap("appProperties")
                val file = DriveBackupFile(
                    id = f.getString("id"),
                    name = f.getString("name"),
                    createdTime = f.optString("createdTime", ""),
                    // Drive returns `size` as a stringified Long.
                    sizeBytes = f.optString("size", "0").toLongOrNull() ?: 0L,
                    appProperties = appProperties,
                )
                file.takeIf { isRestorableBackup(it.name) }
            }
        }
    }

    suspend fun deleteBackup(file: DriveBackupFile, accessToken: String) {
        require(isSilverBpBackup(file.name, file.appProperties)) {
            "Refusing to delete a Drive file that is not marked as a SilverBP backup"
        }
        deleteFile(file.id, accessToken)
    }

    private suspend fun deleteFile(fileId: String, accessToken: String) = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(fileUrl(fileId))
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()
        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Drive delete HTTP ${resp.code}")
            }
        }
    }

    suspend fun downloadFile(fileId: String, accessToken: String): ByteArray =
        withBackupStream(fileId, accessToken) { it.readBounded(BackupContainer.MAX_CONTAINER_BYTES) }

    /** Open a fresh response each time. BackupContainer bounds the stream even without Content-Length. */
    internal suspend fun <T> withBackupStream(
        fileId: String,
        accessToken: String,
        read: suspend (InputStream) -> T,
    ): T = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(fileUrl(fileId).newBuilder().addQueryParameter("alt", "media").build())
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Drive download HTTP ${resp.code}")
            }
            val body = resp.body ?: throw IOException("Drive download empty body")
            if (body.contentLength() > BackupContainer.MAX_CONTAINER_BYTES) {
                throw BackupLimitException()
            }
            read(body.byteStream())
        }
    }

    /**
     * Fetch the authenticated user's email + stable permissionId. Used right
     * after [requestDriveToken] succeeds so we can show the linked email in
     * BackupScreen without going through CredentialManager.
     */
    suspend fun whoAmI(accessToken: String): DriveUser = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$API_BASE/about?fields=user")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("Drive about HTTP ${resp.code}")
            }
            val payload = resp.body?.readLimitedText().orEmpty()
            val user = JSONObject(payload).getJSONObject("user")
            DriveUser(
                email = user.optString("emailAddress", ""),
                permissionId = user.optString("permissionId", ""),
            )
        }
    }

    private fun fileUrl(fileId: String): okhttp3.HttpUrl {
        require(fileId.matches(Regex("[A-Za-z0-9_-]{1,256}"))) { "Invalid Drive file identifier" }
        return "$API_BASE/files".toHttpUrl().newBuilder().addPathSegment(fileId).build()
    }

    private fun normalizeBackupFileName(fileName: String): String {
        val trimmed = fileName.trim()
        val prefixed = if (trimmed.startsWith(BACKUP_NAME_PREFIX)) trimmed else "$BACKUP_NAME_PREFIX$trimmed"
        return if (prefixed.endsWith(BACKUP_EXTENSION)) prefixed else "$prefixed$BACKUP_EXTENSION"
    }

    /**
     * Loose identification for *listing / restoring*: any `.sbpbk` file whose
     * name carries our prefix, regardless of the `appProperties` tag. This is
     * what lets an iOS-created backup (same name, no tag) appear in the restore
     * picker. The name + extension pair is specific enough inside the per-app
     * `appDataFolder` that a false positive is effectively impossible.
     */
    private fun isRestorableBackup(name: String): Boolean =
        name.startsWith(BACKUP_NAME_PREFIX) && name.endsWith(BACKUP_EXTENSION)

    /**
     * Strict identification for *deletion / retention pruning*: only files this
     * app family positively created (carrying the `appProperties` tag) may be
     * deleted. Guarantees we never prune or wipe a peer platform's backup (e.g.
     * the user's iPhone backup) from the shared `appDataFolder`.
     */
    fun isDeletableBackup(file: DriveBackupFile): Boolean =
        isSilverBpBackup(file.name, file.appProperties)

    private fun isSilverBpBackup(name: String, appProperties: Map<String, String>): Boolean =
        name.startsWith(BACKUP_NAME_PREFIX) &&
            name.endsWith(BACKUP_EXTENSION) &&
            appProperties[BACKUP_APP_PROPERTY_KEY] == BACKUP_APP_PROPERTY_VALUE

    private fun JSONObject.optStringMap(name: String): Map<String, String> {
        val obj = optJSONObject(name) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = obj.optString(key, "")
        }
        return out
    }

    companion object {
        const val BACKUP_NAME_PREFIX = "SilverBP-Backup-"
        const val BACKUP_EXTENSION = ".sbpbk"

        private const val API_BASE = "https://www.googleapis.com/drive/v3"
        private const val UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"
        private const val BACKUP_MEDIA_TYPE = "application/octet-stream"
        private const val BACKUP_APP_PROPERTY_KEY = "silverbpBackup"
        private const val BACKUP_APP_PROPERTY_VALUE = "v1"
    }
}
