package com.silverbp.android.sharing

import android.content.Context
import com.silverbp.android.reporting.shareFile
import java.io.File

fun Context.sharePdf(file: File) {
    shareFile(this, file, "application/pdf")
}
