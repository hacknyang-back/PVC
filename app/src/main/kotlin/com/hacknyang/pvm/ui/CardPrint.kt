package com.hacknyang.pvm.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.hacknyang.pvm.R
import java.io.FileOutputStream
import java.text.DateFormat
import java.util.Date

/**
 * One page with the recovery card, drawn straight onto the print framework's page (ADR-024). The app
 * itself writes no file: the page goes only to the system's print dialog, which the owner sends to a
 * printer. The document name says nothing about the digits.
 */
class CardPrintAdapter(
    private val context: Context,
    private val code: String,
    private val onClosed: () -> Unit,
) : PrintDocumentAdapter() {
    private var attributes: PrintAttributes? = null

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal.isCanceled) {
            callback.onLayoutCancelled()
            return
        }
        attributes = newAttributes
        val info = PrintDocumentInfo.Builder("geumgonyang-card.pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(1)
            .build()
        callback.onLayoutFinished(info, newAttributes != oldAttributes)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal,
        callback: WriteResultCallback,
    ) {
        val pdf = PrintedPdfDocument(context, attributes ?: PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
        try {
            val page = pdf.startPage(0)
            draw(page.canvas, page.info.pageWidth.toFloat(), page.info.contentRect.top.toFloat(), page.info.contentRect.left.toFloat())
            pdf.finishPage(page)
            if (cancellationSignal.isCanceled) {
                callback.onWriteCancelled()
                return
            }
            FileOutputStream(destination.fileDescriptor).use { pdf.writeTo(it) }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: Exception) {
            // Class name only, as everywhere else: nothing of the card reaches a message.
            callback.onWriteFailed(e.javaClass.simpleName)
        } finally {
            pdf.close()
        }
    }

    override fun onFinish() = onClosed()

    /** Sizes are in points (1/72 inch). The page is drawn in black only. */
    private fun draw(canvas: android.graphics.Canvas, pageWidth: Float, top: Float, left: Float) {
        val margin = maxOf(left, 48f)
        val width = pageWidth - margin * 2
        var y = maxOf(top, 48f)

        val heading = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        canvas.drawText(context.getString(R.string.card_print_heading), margin, y + 22f, heading)
        y += 40f

        val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 11f
        }
        val made = context.getString(R.string.card_print_made, DateFormat.getDateInstance(DateFormat.LONG).format(Date()))
        canvas.drawText(made, margin, y + 11f, small)
        y += 30f

        // Eleven groups in two columns, numbered as on the screen, large and monospaced.
        val number = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 12f
        }
        val digits = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 26f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        val groups = code.split("-")
        val columnWidth = width / 2
        val rowHeight = 44f
        groups.forEachIndexed { index, group ->
            val column = index % 2
            val row = index / 2
            val x = margin + column * columnWidth
            val rowTop = y + row * rowHeight
            canvas.drawRoundRect(x, rowTop, x + columnWidth - 12f, rowTop + rowHeight - 8f, 6f, 6f, box)
            canvas.drawText("${index + 1}", x + 10f, rowTop + 22f, number)
            canvas.drawText(group, x + 44f, rowTop + 27f, digits)
        }
        y += ((groups.size + 1) / 2) * rowHeight + 20f

        val written = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 16f
            typeface = Typeface.MONOSPACE
        }
        canvas.drawText(code, margin, y + 16f, written)
        y += 36f

        val note = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 12f
        }
        StaticLayout.Builder.obtain(context.getString(R.string.card_print_note), 0, context.getString(R.string.card_print_note).length, note, width.toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(4f, 1f)
            .build()
            .let {
                canvas.save()
                canvas.translate(margin, y)
                it.draw(canvas)
                canvas.restore()
            }
    }
}
