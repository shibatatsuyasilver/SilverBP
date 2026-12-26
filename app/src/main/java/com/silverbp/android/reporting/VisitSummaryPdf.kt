package com.silverbp.android.reporting

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.time.ZoneId

object VisitSummaryPdf {
    fun render(context: Context, summary: VisitSummary, english: Boolean, zone: ZoneId): File {
        val text = summary.text(english, zone, context::getString)
        val file = ReportFiles.create(context.cacheDir, "pdf")
        try {
            val pdf = PdfDocument()
            try {
                pdf.appendReportText(text)
                file.outputStream().use(pdf::writeTo)
            } finally {
                pdf.close()
            }
            return file
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }
}

/** Keep short summaries on one A4 page. Never clip a long prescription history. */
internal fun PdfDocument.appendReportText(text: String) {
    val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(25, 35, 45)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    fun layout(size: Float): StaticLayout {
        paint.textSize = size
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, 515)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(true)
            .setLineSpacing(3f, 1f)
            .build()
    }
    val pageHeight = 746
    var content = layout(12f)
    if (content.height > pageHeight && content.height < 2 * pageHeight) {
        val compact = layout(10f)
        content = if (compact.height <= pageHeight) compact else layout(12f)
    }
    var first = 0
    while (first < content.lineCount) {
        val top = content.getLineTop(first)
        var end = first + 1
        while (end < content.lineCount && content.getLineBottom(end) <= top + pageHeight) end++
        val page = startPage(PdfDocument.PageInfo.Builder(595, 842, pages.size + 1).create())
        try {
            page.canvas.drawColor(Color.WHITE)
            page.canvas.save()
            page.canvas.translate(40f, 40f - top)
            page.canvas.clipRect(0, top, content.width, content.getLineBottom(end - 1))
            content.draw(page.canvas)
            page.canvas.restore()
        } finally {
            finishPage(page)
        }
        first = end
    }
}
