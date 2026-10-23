package com.silverbp.android.reporting

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import com.silverbp.android.R
import java.io.File

/** FileProvider exposes only cache/reports; chooser receives a temporary read grant. */
fun shareFile(context: Context, file: File, mimeType: String) {
    if (runCatching { ReportFiles.checkShareable(context.cacheDir, file) }.isFailure) {
        Toast.makeText(context, R.string.report_share_expired, Toast.LENGTH_LONG).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("SilverBP report", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.share)))
}
