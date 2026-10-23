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
import java.util.UUID

/** A4, one page. StaticLayout wraps both Chinese and Latin text without clipping. */
object VisitSummaryPdf {
    fun render(context: Context, summary: VisitSummary, english: Boolean, zone: ZoneId): File {
        val text = summary.text(english, zone)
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
        var size = 12f
        var content = layout(size)
        while (content.height > 746 && size > 8f) {
            size -= 0.5f
            content = layout(size)
        }
        check(content.height <= 746) { "Visit summary exceeds one page" }
        val directory = File(context.cacheDir, "reports").apply { check(isDirectory || mkdirs()) }
        val file = File(directory, "VisitSummary-${UUID.randomUUID()}.pdf")
        try {
            val pdf = PdfDocument()
            try {
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.save()
                page.canvas.translate(40f, 40f)
                content.draw(page.canvas)
                page.canvas.restore()
                pdf.finishPage(page)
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
