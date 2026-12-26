package com.silverbp.android.backup.auto

import com.silverbp.android.core.network.MAX_CLOUD_RESPONSE_BYTES
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GoogleDriveBackupClientTest {
    @Test fun `preview and confirmation each open a fresh Drive response`() = runBlocking {
        var reads = 0
        val client = driveClient { request ->
            assertEquals("media", request.url.queryParameter("alt"))
            jsonResponse(request, (++reads).toString())
        }
        val preview = client.withBackupStream("valid-id", "token") { it.read() }
        val confirmation = client.withBackupStream("valid-id", "token") { it.read() }
        assertEquals('1'.code, preview)
        assertEquals('2'.code, confirmation)
        assertEquals(2, reads)
    }

    @Test fun `Drive metadata endpoints bound unknown length responses and close them on failure`() = runBlocking {
        var closedCount = 0
        val client = driveClient { request ->
            val source = object : Source {
                private var remaining = MAX_CLOUD_RESPONSE_BYTES + 1
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (remaining == 0L) return -1
                    val count = minOf(byteCount, remaining).toInt()
                    sink.write(ByteArray(count) { ' '.code.toByte() })
                    remaining -= count
                    return count.toLong()
                }
                override fun timeout() = Timeout.NONE
                override fun close() { closedCount++ }
            }.buffer()
            val body = object : ResponseBody() {
                override fun contentType() = "application/json".toMediaType()
                override fun contentLength() = -1L
                override fun source() = source
            }
            jsonResponse(request, "{}").newBuilder().body(body).build()
        }
        val requests: List<suspend () -> Unit> = listOf(
            { client.upload(byteArrayOf(1), "test", "token"); Unit },
            { client.listBackups("token"); Unit },
            { client.whoAmI("token"); Unit },
        )
        for (request in requests) {
            try {
                request()
                fail("Expected oversized response rejection")
            } catch (error: java.io.IOException) {
                assertEquals("Response exceeds size limit", error.message)
            }
        }
        assertEquals(requests.size, closedCount)
    }

    @Test fun `Drive identifiers cannot inject path segments or queries`() = runBlocking {
        val client = driveClient { fail("invalid identifiers must not reach HTTP"); error("unreachable") }
        for (id in listOf("../other", "id?alt=other", "id#fragment", "https://example.invalid", "")) {
            try {
                client.downloadFile(id, "token")
                fail("expected invalid identifier")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun `Drive error bodies are excluded from exceptions`() = runBlocking {
        val client = driveClient { request ->
            jsonResponse(request, "sensitive patient details and bearer token").newBuilder().code(403).build()
        }
        try {
            client.downloadFile("valid-id", "token")
            fail("expected HTTP error")
        } catch (error: java.io.IOException) {
            assertEquals("Drive download HTTP 403", error.message)
        }
    }


    @Test
    fun `upload marks backup files with prefix and appProperties`() = runBlocking {
        val capturedBodies = ArrayList<String>()
        val client = driveClient { request ->
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            capturedBodies += buffer.readUtf8()
            jsonResponse(request, """{"id":"drive-id"}""")
        }

        val id = client.upload(byteArrayOf(1, 2, 3), "2026-06-19-1200", "token")

        assertEquals("drive-id", id)
        val body = capturedBodies.single()
        assertTrue(body.contains("\"name\":\"SilverBP-Backup-2026-06-19-1200.sbpbk\""))
        assertTrue(body.contains("\"mimeType\":\"application/octet-stream\""))
        assertTrue(body.contains("\"appProperties\""))
        assertTrue(body.contains("\"silverbpBackup\":\"v1\""))
    }

    @Test
    fun `listBackups returns name-matched backups including untagged cross-platform files`() = runBlocking {
        var query = ""
        var fields = ""
        val client = driveClient { request ->
            query = request.url.queryParameter("q").orEmpty()
            fields = request.url.queryParameter("fields").orEmpty()
            jsonResponse(
                request,
                """
                {
                  "files": [
                    {
                      "id": "android",
                      "name": "SilverBP-Backup-2026-06-19-1200.sbpbk",
                      "createdTime": "2026-06-19T12:00:00.000Z",
                      "size": "42",
                      "appProperties": { "silverbpBackup": "v1" }
                    },
                    {
                      "id": "bad-name",
                      "name": "Other-2026-06-19.sbpbk",
                      "createdTime": "2026-06-19T12:01:00.000Z",
                      "size": "42",
                      "appProperties": { "silverbpBackup": "v1" }
                    },
                    {
                      "id": "ios",
                      "name": "SilverBP-Backup-2026-06-19-1201.sbpbk",
                      "createdTime": "2026-06-19T12:02:00.000Z",
                      "size": "42"
                    }
                  ]
                }
                """.trimIndent(),
            )
        }

        val files = client.listBackups("token")

        // Query filters by name prefix only — no longer requires our appProperties
        // tag, so an iOS-created (untagged) backup is visible in the restore picker.
        assertTrue(query.contains("name contains 'SilverBP-Backup-'"))
        assertFalse(query.contains("appProperties has"))
        // We still fetch appProperties so the strict delete check can read the tag.
        assertTrue(fields.contains("appProperties"))
        // Both the tagged Android backup and the untagged iOS backup are listed;
        // the wrong-name file is excluded.
        assertEquals(setOf("android", "ios"), files.map { it.id }.toSet())
    }

    @Test
    fun `isDeletableBackup is strict - only our tagged files may be deleted`() {
        val client = driveClient { fail("no HTTP expected"); error("unreachable") }
        val tagged = GoogleDriveBackupClient.DriveBackupFile(
            id = "android",
            name = "SilverBP-Backup-2026-06-19-1200.sbpbk",
            createdTime = "",
            sizeBytes = 42L,
            appProperties = mapOf("silverbpBackup" to "v1"),
        )
        val untaggedIos = GoogleDriveBackupClient.DriveBackupFile(
            id = "ios",
            name = "SilverBP-Backup-2026-06-19-1201.sbpbk",
            createdTime = "",
            sizeBytes = 42L,
        )
        assertTrue(client.isDeletableBackup(tagged))
        // An iOS backup is restorable (listed) but never deletable/prunable by us.
        assertFalse(client.isDeletableBackup(untaggedIos))
    }

    @Test
    fun `deleteBackup refuses unmarked files before issuing HTTP delete`() = runBlocking {
        var deleteCalled = false
        val client = driveClient { request ->
            deleteCalled = true
            jsonResponse(request, """{}""", code = 204)
        }
        val unmarked = GoogleDriveBackupClient.DriveBackupFile(
            id = "unmarked",
            name = "SilverBP-Backup-2026-06-19-1200.sbpbk",
            createdTime = "",
            sizeBytes = 42L,
        )

        try {
            client.deleteBackup(unmarked, "token")
            fail("Expected deleteBackup to reject an unmarked file")
        } catch (t: IllegalArgumentException) {
            assertTrue(t.message.orEmpty().contains("not marked as a SilverBP backup"))
        }
        assertFalse(deleteCalled)
    }

    private fun driveClient(handler: (Request) -> Response): GoogleDriveBackupClient {
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        return GoogleDriveBackupClient(http)
    }

    private fun jsonResponse(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
}
