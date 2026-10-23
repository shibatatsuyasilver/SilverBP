package com.silverbp.android.reporting

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException

/** Reject expired reports even while a receiving activity retains its URI grant. */
class ShareFileProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Reports are read-only")
        val cache = requireNotNull(context).cacheDir
        val segments = uri.pathSegments
        if (segments.size != 2 || segments[0] != "reports") {
            throw FileNotFoundException("Invalid report URI")
        }
        val file = try {
            ReportFiles.checkShareable(cache, File(File(cache, "reports"), segments[1]))
        } catch (_: IllegalArgumentException) {
            ReportFiles.cleanup(cache)
            throw FileNotFoundException("Report unavailable or expired")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
