package com.sysadminpro.mobile.feature.reports

import kotlinx.serialization.Serializable

@Serializable
data class ReportTable(val name: String, val headers: List<String>, val rows: List<List<String>>, val severityColumn: Int = -1)

@Serializable
data class ReportSection(
    val heading: String,
    val paragraphs: List<String> = emptyList(),
    val tables: List<ReportTable> = emptyList(),
    val keyValues: List<Pair<String, String>> = emptyList(),
)

@Serializable
data class SeveritySummary(val critical: Int = 0, val high: Int = 0, val medium: Int = 0, val low: Int = 0, val info: Int = 0) {
    val total get() = critical + high + medium + low + info
}

@Serializable
data class ReportDocument(
    val title: String,
    val kind: String,
    val company: String,
    val author: String,
    val generatedAt: Long,
    val dateFrom: Long?,
    val dateTo: Long?,
    val scope: String,
    val executiveSummary: String,
    val severity: SeveritySummary?,
    val sections: List<ReportSection>,
    val recommendations: List<String>,
    val includeSignature: Boolean,
    val logoPath: String = "",
)

object ReportFormat {
    const val PDF = "PDF"; const val XLSX = "XLSX"; const val CSV = "CSV"; const val JSON = "JSON"; const val HTML = "HTML"
    val ALL = listOf(PDF, XLSX, CSV, JSON, HTML)
    fun ext(f: String) = f.lowercase()
}

object ReportKind {
    const val SSH = "SSH connection"; const val RDP = "RDP connection"; const val FOLDER = "Folder infrastructure"
    const val PING = "Ping test"; const val TRACEROUTE = "Traceroute"; const val MTR = "MTR"
    const val SECURITY = "Security assessment"; const val VULNS = "Vulnerability findings"
    const val INVENTORY = "Server inventory"; const val COMBINED = "Combined infrastructure"
    const val PORTS = "Port test"
}
