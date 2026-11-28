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

fun severityColor(s: String): Int = when (s.uppercase()) {
    "CRITICAL" -> Color.rgb(190, 18, 60)
    "HIGH" -> Color.rgb(234, 88, 12)
    "MEDIUM" -> Color.rgb(202, 138, 4)
    "LOW" -> Color.rgb(37, 99, 235)
    else -> Color.rgb(100, 116, 139)
}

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

/** Minimal Office Open XML (SpreadsheetML) writer — one sheet per table plus a summary sheet. */
object XlsxWriter {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .filter { it == '\t' || it == '\n' || it == '\r' || it >= ' ' }

    private fun col(i: Int): String { var n = i + 1; val sb = StringBuilder(); while (n > 0) { val m = (n - 1) % 26; sb.insert(0, ('A' + m)); n = (n - m) / 26 }; return sb.toString() }

    private fun sheetXml(headers: List<String>, rows: List<List<String>>): String {
        val sb = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><cols>""")
        headers.indices.forEach { i ->
            val w = ((rows.take(200).map { it.getOrNull(i)?.length ?: 0 } + headers[i].length).maxOrNull() ?: 10).coerceIn(8, 60) + 2
            sb.append("""<col min="${i + 1}" max="${i + 1}" width="$w" customWidth="1"/>""")
        }
        sb.append("</cols><sheetData>")
        (listOf(headers) + rows).forEachIndexed { r, row ->
            sb.append("""<row r="${r + 1}">""")
            row.forEachIndexed { c, v ->
                val ref = "${col(c)}${r + 1}"
                val style = if (r == 0) " s=\"1\"" else ""
                val num = v.toDoubleOrNull()
                if (r > 0 && num != null && v.length < 15 && !v.startsWith("0") || (r > 0 && v == "0")) sb.append("""<c r="$ref"$style><v>$v</v></c>""")
                else sb.append("""<c r="$ref" t="inlineStr"$style><is><t xml:space="preserve">${esc(v)}</t></is></c>""")
            }
            sb.append("</row>")
        }
        sb.append("""</sheetData><autoFilter ref="A1:${col((headers.size - 1).coerceAtLeast(0))}${rows.size + 1}"/></worksheet>""")
        return sb.toString()
    }

    fun write(r: ReportDocument, out: File) {
        val sheets = mutableListOf<Pair<String, String>>()
        val summary = mutableListOf(
            listOf("Report", r.title), listOf("Type", r.kind), listOf("Company", r.company), listOf("Author", r.author),
            listOf("Generated", Fmt.dateTime(r.generatedAt)), listOf("Scope", r.scope), listOf("Executive summary", r.executiveSummary),
        )
        r.severity?.let { s -> summary += listOf(listOf("Critical", "${s.critical}"), listOf("High", "${s.high}"), listOf("Medium", "${s.medium}"), listOf("Low", "${s.low}")) }
        r.sections.forEach { sec -> sec.keyValues.forEach { (k, v) -> summary += listOf("${sec.heading}: $k", v) } }
        r.recommendations.forEachIndexed { i, rec -> summary += listOf("Recommendation ${i + 1}", rec) }
        sheets += "Summary" to sheetXml(listOf("Field", "Value"), summary)
        val used = mutableSetOf("Summary")
        r.sections.flatMap { it.tables }.forEach { t ->
            var name = t.name.replace(Regex("[\\\\/?*\\[\\]:]"), " ").take(28).ifBlank { "Sheet" }
            var n = 2; val base = name
            while (name in used) { name = "${base.take(25)} ${n++}" }
            used += name
            sheets += name to sheetXml(t.headers, t.rows)
        }
        ZipOutputStream(FileOutputStream(out)).use { z ->
            fun put(path: String, content: String) { z.putNextEntry(ZipEntry(path)); z.write(content.toByteArray(Charsets.UTF_8)); z.closeEntry() }
            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""" +
                sheets.indices.joinToString("") { """<Override PartName="/xl/worksheets/sheet${it + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""" } + "</Types>")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            put("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""" +
                sheets.mapIndexed { i, s -> """<sheet name="${esc(s.first)}" sheetId="${i + 1}" r:id="rId${i + 1}"/>""" }.joinToString("") + "</sheets></workbook>")
            put("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                sheets.indices.joinToString("") { """<Relationship Id="rId${it + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${it + 1}.xml"/>""" } +
                """<Relationship Id="rId${sheets.size + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""")
            put("xl/styles.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FF0F172A"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/></cellXfs></styleSheet>""")
            sheets.forEachIndexed { i, s -> put("xl/worksheets/sheet${i + 1}.xml", s.second) }
        }
    }
}

object CsvWriter {
    private fun q(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    fun write(r: ReportDocument, out: File) {
        val sb = StringBuilder()
        sb.append(q("Report")).append(',').append(q(r.title)).append("\r\n")
        sb.append("Generated,").append(q(Fmt.dateTime(r.generatedAt))).append("\r\n")
        sb.append("Scope,").append(q(r.scope)).append("\r\n\r\n")
        r.sections.forEach { s ->
            s.keyValues.forEach { (k, v) -> sb.append(q("${s.heading}: $k")).append(',').append(q(v)).append("\r\n") }
            s.tables.forEach { t ->
                sb.append("\r\n").append(q("# ${s.heading} — ${t.name}")).append("\r\n")
                sb.append(t.headers.joinToString(",") { q(it) }).append("\r\n")
                t.rows.forEach { row -> sb.append(row.joinToString(",") { q(it) }).append("\r\n") }
            }
        }
        out.writeText("﻿" + sb.toString())
    }
}

object JsonReportWriter {
    private val json = Json { prettyPrint = true; encodeDefaults = true }
    fun write(r: ReportDocument, out: File) = out.writeText(json.encodeToString(r))
}

object HtmlWriter {
    private fun e(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun hex(c: Int) = String.format("#%06X", 0xFFFFFF and c)
    fun write(r: ReportDocument, out: File) {
        val sb = StringBuilder()
        sb.append("""<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${e(r.title)}</title><style>
body{font-family:-apple-system,Segoe UI,Roboto,sans-serif;margin:0;color:#1e293b;background:#f8fafc}
header{background:#0b1220;color:#fff;padding:32px 40px}header h1{margin:0 0 6px;font-size:26px}header p{margin:2px 0;color:#94a3b8}
main{max-width:1100px;margin:0 auto;padding:24px 40px}h2{color:#0891b2;border-bottom:2px solid #22d3ee;padding-bottom:4px;margin-top:32px}
table{border-collapse:collapse;width:100%;margin:10px 0 20px;font-size:13px;background:#fff}th{background:#0f172a;color:#fff;text-align:left;padding:6px 8px}
td{padding:6px 8px;border-bottom:1px solid #e2e8f0;vertical-align:top}tr:nth-child(even) td{background:#f1f5f9}
.sev{display:inline-block;padding:2px 8px;border-radius:4px;color:#fff;font-weight:600;font-size:11px}
.cards{display:flex;gap:10px;margin:16px 0}.card{flex:1;border-radius:8px;color:#fff;padding:12px}.card b{font-size:24px;display:block}
.kv td:first-child{font-weight:600;width:220px}.sign{display:flex;gap:40px;margin-top:30px}.sign div{flex:1;border-top:1px solid #94a3b8;padding-top:6px;margin-top:50px}
</style></head><body><header>""")
        if (r.logoPath.isNotBlank()) {
            try { sb.append("<img src=\"data:image/png;base64,").append(android.util.Base64.encodeToString(File(r.logoPath).readBytes(), android.util.Base64.NO_WRAP)).append("\" style=\"height:56px;float:right\">") } catch (_: Exception) {}
        }
        sb.append("<h1>${e(r.title)}</h1><p>${e(r.kind)} report · ${e(r.company)}</p><p>Generated ${Fmt.dateTime(r.generatedAt)} by ${e(r.author.ifBlank { "—" })} · Scope: ${e(r.scope)}</p></header><main>")
        r.severity?.let { s ->
            sb.append("<div class=cards>")
            listOf("CRITICAL" to s.critical, "HIGH" to s.high, "MEDIUM" to s.medium, "LOW" to s.low, "INFO" to s.info).forEach { (l, c) ->
                sb.append("<div class=card style=\"background:${hex(severityColor(l))}\"><b>$c</b>$l</div>")
            }
            sb.append("</div>")
        }
        sb.append("<h2>Executive summary</h2><p>${e(r.executiveSummary).replace("\n", "<br>")}</p>")
        r.sections.forEach { s ->
            sb.append("<h2>${e(s.heading)}</h2>")
            s.paragraphs.forEach { sb.append("<p>${e(it)}</p>") }
            if (s.keyValues.isNotEmpty()) { sb.append("<table class=kv>"); s.keyValues.forEach { (k, v) -> sb.append("<tr><td>${e(k)}</td><td>${e(v)}</td></tr>") }; sb.append("</table>") }
            s.tables.forEach { t ->
                sb.append("<h3>${e(t.name)}</h3>")
                if (t.rows.isEmpty()) { sb.append("<p><i>No data recorded.</i></p>"); return@forEach }
                sb.append("<table><tr>"); t.headers.forEach { sb.append("<th>${e(it)}</th>") }; sb.append("</tr>")
                t.rows.forEach { row ->
                    sb.append("<tr>")
                    row.forEachIndexed { i, v ->
                        if (i == t.severityColumn) sb.append("<td><span class=sev style=\"background:${hex(severityColor(v))}\">${e(v)}</span></td>")
                        else sb.append("<td>${e(v)}</td>")
                    }
                    sb.append("</tr>")
                }
                sb.append("</table>")
            }
        }
        if (r.recommendations.isNotEmpty()) { sb.append("<h2>Recommendations</h2><ol>"); r.recommendations.forEach { sb.append("<li>${e(it)}</li>") }; sb.append("</ol>") }
        if (r.includeSignature) sb.append("<h2>Approval &amp; signature</h2><div class=sign><div>Prepared by: ${e(r.author)}<br>Date:</div><div>Approved by:<br>Date:</div></div>")
        sb.append("</main></body></html>")
        out.writeText(sb.toString())
    }
}
