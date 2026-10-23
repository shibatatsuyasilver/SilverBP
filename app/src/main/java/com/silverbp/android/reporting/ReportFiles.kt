package com.silverbp.android.reporting

import java.io.File
import java.util.UUID

/** Short-lived, immutable share targets: a previous URI must never expose a new report. */
object ReportFiles {
    const val MAX_AGE_MS = 60L * 60L * 1000L

    fun create(cacheDir: File, extension: String): File {
        require(extension in setOf("pdf", "json"))
        cleanup(cacheDir)
        val directory = File(cacheDir, "reports")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create report directory" }
        return File(directory, "SilverBP-${UUID.randomUUID()}.$extension").also {
            check(it.createNewFile()) { "Cannot create report" }
        }
    }

    fun checkShareable(cacheDir: File, file: File, nowMs: Long = System.currentTimeMillis()): File {
        val directory = File(cacheDir, "reports").canonicalFile
        val canonical = file.canonicalFile
        require(canonical.parentFile == directory && canonical.isFile) { "Invalid report path" }
        require(!isExpired(canonical.lastModified(), nowMs)) { "Report expired; generate it again" }
        return canonical
    }

    fun cleanup(cacheDir: File, nowMs: Long = System.currentTimeMillis()) {
        File(cacheDir, "reports").listFiles()?.forEach {
            if (isExpired(it.lastModified(), nowMs)) it.delete()
        }
    }

    internal fun isExpired(modifiedMs: Long, nowMs: Long): Boolean =
        modifiedMs <= 0 || modifiedMs > nowMs || nowMs - modifiedMs >= MAX_AGE_MS
}
