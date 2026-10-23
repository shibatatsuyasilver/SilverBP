package com.silverbp.android.reporting

import java.nio.file.Files
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ReportFilesTest {
    @Test fun `each report has an immutable unique destination`() = withCache { cache ->
        val first = ReportFiles.create(cache, "pdf").apply { writeText("first member") }
        val second = ReportFiles.create(cache, "pdf").apply { writeText("second member") }
        assertNotEquals(first, second)
        assertEquals("first member", first.readText())
        assertEquals(first.canonicalFile, ReportFiles.checkShareable(cache, first))
    }

    @Test fun `rejects traversal siblings and symlinks outside reports`() = withCache { cache ->
        val outside = File(cache, "private.pdf").apply { writeText("private") }
        val report = ReportFiles.create(cache, "pdf")
        for (file in listOf(outside, File(report.parentFile, "../private.pdf"))) {
            assertThrows(IllegalArgumentException::class.java) { ReportFiles.checkShareable(cache, file) }
        }
        val link = File(report.parentFile, "link.pdf")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertThrows(IllegalArgumentException::class.java) { ReportFiles.checkShareable(cache, link) }
    }

    @Test fun `expiry denies old grants and cleanup leaves current files intact`() = withCache { cache ->
        val now = System.currentTimeMillis()
        val expired = ReportFiles.create(cache, "pdf")
        val recent = ReportFiles.create(cache, "json")
        assertTrue(expired.setLastModified(now - ReportFiles.MAX_AGE_MS))
        assertTrue(recent.setLastModified(now))
        assertThrows(IllegalArgumentException::class.java) { ReportFiles.checkShareable(cache, expired, now) }
        ReportFiles.cleanup(cache, now)
        assertFalse(expired.exists())
        assertTrue(recent.exists())
    }

    @Test fun `clock rollback cannot extend a grant`() {
        assertTrue(ReportFiles.isExpired(200, 100))
    }

    private fun withCache(block: (File) -> Unit) {
        val cache = Files.createTempDirectory("report-security").toFile()
        try { block(cache) } finally { cache.deleteRecursively() }
    }
}
