package com.sysadminpro.mobile.feature.reports

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.sysadminpro.mobile.core.util.Fmt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Native PDF renderer (android.graphics.pdf) — A4 pages, wrapped text, tables, severity chips, signature block. */
class PdfReportRenderer {
    private val pageW = 595
    private val pageH = 842
    private val margin = 40f
    private lateinit var doc: PdfDocument
    private var page: PdfDocument.Page? = null
    private lateinit var canvas: Canvas
    private var y = 0f
    private var pageNo = 0
    private lateinit var r: ReportDocument

    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); color = Color.rgb(15, 23, 42) }
    private val h1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); color = Color.rgb(8, 145, 178) }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.5f; color = Color.rgb(30, 41, 59) }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 8f; color = Color.rgb(100, 116, 139) }
    private val bold = Paint(body).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val cell = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 7.5f; color = Color.rgb(30, 41, 59) }
    private val cellHead = Paint(cell).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); color = Color.WHITE }
    private val fill = Paint()

    fun render(report: ReportDocument, out: File) {
        r = report
        doc = PdfDocument()
        newPage()
        cover()
        report.sections.forEach { section(it) }
        if (report.recommendations.isNotEmpty()) {
            heading("Recommendations")
            report.recommendations.forEachIndexed { i, rec -> paragraph("${i + 1}. $rec", body) }
        }
        if (report.includeSignature) signature()
        finishPage()
        FileOutputStream(out).use { doc.writeTo(it) }
        doc.close()
    }

    private fun newPage() {
        pageNo++
        val info = PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create()
        page = doc.startPage(info)
        canvas = page!!.canvas
        y = margin
        if (pageNo > 1) {
            canvas.drawText(r.title, margin, 24f, small)
            fill.color = Color.rgb(226, 232, 240); canvas.drawRect(margin, 28f, pageW - margin, 28.6f, fill)
            y = 44f
        }
    }

    private fun finishPage() {
        val p = page ?: return
        val footer = "${r.company.ifBlank { "SysAdmin Mobile Pro" }} · Confidential · Page $pageNo"
        canvas.drawText(footer, margin, pageH - 20f, small)
        doc.finishPage(p)
        page = null
    }

    private fun ensure(h: Float) { if (y + h > pageH - margin) { finishPage(); newPage() } }

    private fun wrap(text: String, paint: Paint, width: Float): List<String> {
        val out = mutableListOf<String>()
        text.split('\n').forEach { para ->
            var line = StringBuilder()
            para.split(' ').forEach { w ->
                val candidate = if (line.isEmpty()) w else "$line $w"
                if (paint.measureText(candidate) <= width) line = StringBuilder(candidate)
                else {
                    if (line.isNotEmpty()) out += line.toString()
                    var word = w
                    while (paint.measureText(word) > width && word.length > 1) {
                        var n = word.length
                        while (n > 1 && paint.measureText(word.substring(0, n)) > width) n--
                        out += word.substring(0, n); word = word.substring(n)
                    }
                    line = StringBuilder(word)
                }
            }
            out += line.toString()
        }
        return out
    }

    private fun paragraph(text: String, paint: Paint, indent: Float = 0f) {
        val lh = paint.textSize * 1.4f
        wrap(text, paint, pageW - 2 * margin - indent).forEach { l ->
            ensure(lh); canvas.drawText(l, margin + indent, y + paint.textSize, paint); y += lh
        }
        y += 4f
    }

    private fun heading(t: String) {
        ensure(40f); y += 8f
        canvas.drawText(t, margin, y + h1.textSize, h1); y += h1.textSize + 6f
        fill.color = Color.rgb(34, 211, 238); canvas.drawRect(margin, y, margin + 40f, y + 2f, fill); y += 10f
    }

    private fun cover() {
        fill.color = Color.rgb(11, 18, 32)
        canvas.drawRect(0f, 0f, pageW.toFloat(), 150f, fill)
        var textLeft = margin
        if (r.logoPath.isNotBlank()) {
            try {
                BitmapFactory.decodeFile(r.logoPath)?.let { bmp ->
                    val h = 60f; val w = h * bmp.width / bmp.height
                    canvas.drawBitmap(bmp, null, RectF(margin, 30f, margin + w, 30f + h), null)
                    textLeft = margin + w + 16f
                }
            } catch (_: Exception) {}
        }
        val white = Paint(title).apply { color = Color.WHITE; textSize = 22f }
        canvas.drawText(r.title, textLeft, 62f, white)
        val sub = Paint(small).apply { color = Color.rgb(148, 163, 184); textSize = 10f }
        canvas.drawText(r.kind + " report", textLeft, 82f, sub)
        canvas.drawText(r.company.ifBlank { "" }, textLeft, 100f, sub)
        y = 170f
        val meta = listOf(
            "Report date" to Fmt.dateTime(r.generatedAt), "Author" to r.author.ifBlank { "—" },
            "Scope" to r.scope, "Period" to if (r.dateFrom != null || r.dateTo != null) "${Fmt.date(r.dateFrom)} → ${Fmt.date(r.dateTo ?: r.generatedAt)}" else "All recorded data",
        )
        meta.forEach { (k, v) -> canvas.drawText(k, margin, y + 10f, bold); paragraphAt(v, margin + 90f) }
        r.severity?.let { sev ->
            y += 6f
            val items = listOf("CRITICAL" to sev.critical, "HIGH" to sev.high, "MEDIUM" to sev.medium, "LOW" to sev.low, "INFO" to sev.info)
            val w = (pageW - 2 * margin - 4 * 8f) / 5
            items.forEachIndexed { i, (label, count) ->
                val x = margin + i * (w + 8f)
                fill.color = severityColor(label)
                canvas.drawRoundRect(RectF(x, y, x + w, y + 46f), 6f, 6f, fill)
                val big = Paint(title).apply { color = Color.WHITE; textSize = 18f }
                canvas.drawText(count.toString(), x + 10f, y + 24f, big)
                canvas.drawText(label, x + 10f, y + 38f, Paint(small).apply { color = Color.WHITE })
            }
            y += 60f
        }
        heading("Executive summary")
        paragraph(r.executiveSummary, body)
    }

    private fun paragraphAt(text: String, x: Float) {
        val lines = wrap(text, body, pageW - margin - x)
        lines.forEach { l -> canvas.drawText(l, x, y + 10f, body); y += 13f }
        y += 2f
    }

    private fun section(s: ReportSection) {
        heading(s.heading)
        s.paragraphs.forEach { paragraph(it, body) }
        s.keyValues.forEach { (k, v) ->
            ensure(14f); canvas.drawText(k, margin, y + 10f, bold); paragraphAt(v, margin + 140f)
        }
        s.tables.forEach { table(it) }
    }

    private fun table(t: ReportTable) {
        if (t.rows.isEmpty()) { paragraph("${t.name}: no data recorded.", small); return }
        ensure(30f)
        canvas.drawText(t.name, margin, y + 10f, bold); y += 16f
        val total = pageW - 2 * margin
        // column widths proportional to content length (bounded)
        val weights = t.headers.indices.map { c ->
            val maxLen = (t.rows.take(50).map { it.getOrNull(c)?.length ?: 0 } + t.headers[c].length).maxOrNull() ?: 4
            maxLen.coerceIn(4, 40).toFloat()
        }
        val sum = weights.sum()
        val widths = weights.map { it / sum * total }
        fun drawRow(values: List<String>, header: Boolean, shade: Boolean) {
            val paint = if (header) cellHead else cell
            val wrapped = values.mapIndexed { i, v -> wrap(v, paint, widths[i] - 6f).take(6) }
            val h = (wrapped.maxOfOrNull { it.size } ?: 1) * 10f + 6f
            ensure(h)
            fill.color = when { header -> Color.rgb(15, 23, 42); shade -> Color.rgb(241, 245, 249); else -> Color.WHITE }
            canvas.drawRect(margin, y, margin + total, y + h, fill)
            var x = margin
            wrapped.forEachIndexed { i, lines ->
                if (!header && i == t.severityColumn) {
                    fill.color = severityColor(values[i])
                    canvas.drawRoundRect(RectF(x + 2f, y + 2f, x + widths[i] - 2f, y + 13f), 3f, 3f, fill)
                    canvas.drawText(values[i], x + 5f, y + 10.5f, Paint(cell).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD })
                } else lines.forEachIndexed { li, l -> canvas.drawText(l, x + 3f, y + 10f + li * 10f, paint) }
                x += widths[i]
            }
            y += h
        }
        drawRow(t.headers, header = true, shade = false)
        t.rows.forEachIndexed { i, row ->
            if (y + 20f > pageH - margin) { finishPage(); newPage(); drawRow(t.headers, header = true, shade = false) }
            drawRow(t.headers.indices.map { row.getOrNull(it) ?: "" }, header = false, shade = i % 2 == 1)
        }
        y += 10f
    }

    private fun signature() {
        heading("Approval & signature")
        ensure(90f)
        val line = Paint().apply { color = Color.rgb(148, 163, 184); strokeWidth = 0.8f }
        val colW = (pageW - 2 * margin - 30f) / 2
        listOf("Prepared by" to r.author, "Approved by" to "").forEachIndexed { i, (label, name) ->
            val x = margin + i * (colW + 30f)
            canvas.drawText(label, x, y + 10f, bold)
            canvas.drawLine(x, y + 50f, x + colW, y + 50f, line)
            canvas.drawText("Name: ${name.ifBlank { "" }}", x, y + 62f, small)
            canvas.drawText("Date:", x, y + 74f, small)
        }
        y += 90f
    }
}

