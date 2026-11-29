package com.sysadminpro.mobile.feature.reports

import com.sysadminpro.mobile.core.util.Fmt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

fun severityColor(s: String): Int = when (s.uppercase()) {
    "CRITICAL" -> rgb(190, 18, 60)
    "HIGH" -> rgb(234, 88, 12)
    "MEDIUM" -> rgb(202, 138, 4)
    "LOW" -> rgb(37, 99, 235)
    else -> rgb(100, 116, 139)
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
