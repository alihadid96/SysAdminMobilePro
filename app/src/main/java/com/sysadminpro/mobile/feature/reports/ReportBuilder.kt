package com.sysadminpro.mobile.feature.reports

import com.sysadminpro.mobile.core.db.ActivityEntity
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AssessmentEntity
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.DiagnosticEntity
import com.sysadminpro.mobile.core.db.FindingEntity
import com.sysadminpro.mobile.core.db.FindingStatus
import com.sysadminpro.mobile.core.db.ReportEntity
import com.sysadminpro.mobile.core.db.Severity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.AppFiles
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.network.Hop
import com.sysadminpro.mobile.feature.network.MtrHop
import com.sysadminpro.mobile.feature.network.PingReply
import com.sysadminpro.mobile.feature.network.PingStats
import com.sysadminpro.mobile.feature.security.CheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable data class PingResultJson(val stats: PingStats, val replies: List<PingReply>, val count: Int = 0, val interval: Double = 1.0)
@Serializable data class TraceResultJson(val hops: List<Hop>)
@Serializable data class MtrResultJson(val hops: List<MtrHop>, val rounds: Int)

data class ReportRequest(
    val kind: String,
    val formats: Set<String>,
    val title: String,
    val folderId: Long? = null,
    val connectionId: Long? = null,
    val diagnosticId: Long? = null,
    val assessmentId: Long? = null,
    val dateFrom: Long? = null,
    val dateTo: Long? = null,
    val executiveSummary: String = "",
    val includeSignature: Boolean = true,
    val company: String = "",
    val author: String = "",
)

@Singleton
class ReportBuilder @Inject constructor(
    private val db: AppDatabase,
    private val files: AppFiles,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun inRange(t: Long, r: ReportRequest) = (r.dateFrom == null || t >= r.dateFrom) && (r.dateTo == null || t <= r.dateTo + 86_399_999)

    private fun sevSummary(f: List<FindingEntity>) = SeveritySummary(
        f.count { it.severity == Severity.CRITICAL }, f.count { it.severity == Severity.HIGH }, f.count { it.severity == Severity.MEDIUM },
        f.count { it.severity == Severity.LOW }, f.count { it.severity == Severity.INFO })

    // ---------- table helpers ----------
    private fun inventoryTable(conns: List<ConnectionEntity>, folders: Map<Long, String>) = ReportTable("Server inventory",
        listOf("Name", "Type", "Host", "Port", "User", "OS", "Environment", "Folder", "Status", "Last connected"),
        conns.map { listOf(it.name, it.type, it.host, it.port.toString(), it.username, it.os, it.environment, folders[it.folderId] ?: "",
            it.lastStatus, Fmt.dateTime(it.lastConnectedAt)) })

    private fun availabilityTable(conns: List<ConnectionEntity>) = ReportTable("Server availability",
        listOf("Name", "Host", "Status", "Latency (ms)", "Checked"),
        conns.map { listOf(it.name, "${it.host}:${it.port}", it.lastStatus, it.lastLatencyMs?.toString() ?: "", Fmt.dateTime(it.lastCheckedAt)) })

    private fun historyTable(a: List<ActivityEntity>) = ReportTable("Connection history",
        listOf("Time", "Event", "Server", "Status", "Details"),
        a.filter { it.type in setOf(ActivityType.SSH_CONNECT, ActivityType.SSH_DISCONNECT, ActivityType.RDP_CONNECT, ActivityType.RDP_DISCONNECT, ActivityType.CONNECTION_FAILURE) }
            .take(500).map { listOf(Fmt.dateTime(it.timestamp), it.type, it.server, it.status, it.message) })

    private fun findingsTable(f: List<FindingEntity>) = ReportTable("Vulnerability findings",
        listOf("Severity", "Title", "Target", "CVSS", "CVE", "Status", "Recommendation"),
        f.sortedWith(compareBy({ Severity.rank(it.severity) }, { it.title })).map {
            listOf(it.severity, it.title, it.target, it.cvss?.toString() ?: "", it.cve, it.status, it.recommendation.take(300)) }, severityColumn = 0)

    private fun assessmentsTable(a: List<AssessmentEntity>) = ReportTable("Security assessments",
        listOf("Date", "Assessment", "Target", "Score", "Summary"),
        a.map { listOf(Fmt.dateTime(it.createdAt), it.type, it.target, "${it.score}/100", it.summary) })

    private fun checksTable(a: AssessmentEntity): ReportTable {
        val checks = try { json.decodeFromString<List<CheckResult>>(a.detailJson) } catch (_: Exception) { emptyList() }
        return ReportTable("${a.type} — ${a.target}", listOf("Result", "Check", "Detail", "Recommendation"),
            checks.map { listOf(if (it.passed) "PASS" else it.severity, it.title, it.detail, it.recommendation) }, severityColumn = 0)
    }

    private fun portSections(d: List<DiagnosticEntity>): List<ReportSection> = d.map { diag ->
        val rows: List<List<String>> = try {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(diag.resultJson)
            if (o is kotlinx.serialization.json.JsonObject) (o["results"] as kotlinx.serialization.json.JsonArray).map { e ->
                val m = e as kotlinx.serialization.json.JsonObject
                fun f(k: String) = (m[k] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
                listOf(f("protocol"), f("port"), f("service"), f("state"), f("timeMs").takeIf { it != "-1" }?.let { "$it ms" } ?: "—", f("detail"))
            } else (o as kotlinx.serialization.json.JsonArray).map { e ->
                val a = e as kotlinx.serialization.json.JsonArray
                listOf("TCP", (a[0] as kotlinx.serialization.json.JsonPrimitive).content.removePrefix("TCP "), "", (a[1] as kotlinx.serialization.json.JsonPrimitive).content, "", "")
            }
        } catch (_: Exception) { emptyList() }
        ReportSection("Port test: ${diag.target} (${Fmt.dateTime(diag.createdAt)})", paragraphs = listOf(diag.summary,
            "UDP note: Open|Filtered means no reply was received; the port may be open with a silent service or filtered by a firewall."),
            tables = listOf(ReportTable("Ports", listOf("Protocol", "Port", "Service", "State", "Time", "Detail"), rows)))
    }

    private fun pingSections(d: List<DiagnosticEntity>): List<ReportSection> = d.filter { it.tool == "PING" }.mapNotNull { diag ->
        val p = try { json.decodeFromString<PingResultJson>(diag.resultJson) } catch (_: Exception) { return@mapNotNull null }
        ReportSection("Ping — ${diag.target} (${Fmt.dateTime(diag.createdAt)})", keyValues = listOf(
            "Packets" to "${p.stats.sent} sent, ${p.stats.received} received", "Packet loss" to Fmt.pct(p.stats.lossPct),
            "Min / Avg / Max" to "${Fmt.ms(p.stats.minMs)} / ${Fmt.ms(p.stats.avgMs)} / ${Fmt.ms(p.stats.maxMs)}",
            "Jitter (std dev)" to Fmt.ms(p.stats.stdDevMs)),
            tables = listOf(ReportTable("Replies", listOf("Seq", "Time (ms)", "TTL"), p.replies.take(300).map { listOf("${it.seq}", it.timeMs?.toString() ?: "timeout", it.ttl?.toString() ?: "") })))
    }

    private fun traceSections(d: List<DiagnosticEntity>): List<ReportSection> = d.filter { it.tool == "TRACEROUTE" }.mapNotNull { diag ->
        val t = try { json.decodeFromString<TraceResultJson>(diag.resultJson) } catch (_: Exception) { return@mapNotNull null }
        ReportSection("Traceroute — ${diag.target} (${Fmt.dateTime(diag.createdAt)})", paragraphs = listOf(diag.summary),
            tables = listOf(ReportTable("Hops", listOf("Hop", "IP", "Hostname", "Avg RTT (ms)", "Samples"),
                t.hops.map { listOf("${it.ttl}", it.ip ?: "*", it.hostname ?: "", it.avg?.let { a -> "%.1f".format(a) } ?: "timeout", it.rttMs.joinToString(" / ") { r -> "%.1f".format(r) }) })))
    }

    private fun mtrSections(d: List<DiagnosticEntity>): List<ReportSection> = d.filter { it.tool == "MTR" }.mapNotNull { diag ->
        val m = try { json.decodeFromString<MtrResultJson>(diag.resultJson) } catch (_: Exception) { return@mapNotNull null }
        ReportSection("MTR — ${diag.target} (${Fmt.dateTime(diag.createdAt)}, ${m.rounds} rounds)",
            tables = listOf(ReportTable("Hop statistics", listOf("Hop", "Host", "Loss %", "Sent", "Last", "Avg", "Best", "Worst"),
                m.hops.map { listOf("${it.ttl}", it.hostname ?: it.ip ?: "???", "%.1f".format(it.loss), "${it.sent}",
                    it.last?.let { v -> "%.1f".format(v) } ?: "", it.avg?.let { v -> "%.1f".format(v) } ?: "",
                    it.best?.let { v -> "%.1f".format(v) } ?: "", it.worst?.let { v -> "%.1f".format(v) } ?: "") })))
    }

    private fun recommendationsFrom(f: List<FindingEntity>) = f.filter { it.status != FindingStatus.RESOLVED && it.recommendation.isNotBlank() }
        .sortedBy { Severity.rank(it.severity) }.map { "[${it.severity}] ${it.title}: ${it.recommendation}" }.distinct().take(40)

    private fun autoSummary(conns: List<ConnectionEntity>, f: List<FindingEntity>, a: List<AssessmentEntity>, d: List<DiagnosticEntity>): String {
        val open = f.filter { it.status != FindingStatus.RESOLVED }
        val online = conns.count { it.lastStatus == "ONLINE" }
        val avgScore = a.map { it.score }.takeIf { it.isNotEmpty() }?.average()
        return buildString {
            if (conns.isNotEmpty()) append("This report covers ${conns.size} server profile(s) (${conns.count { it.type == ConnType.SSH }} SSH, ${conns.count { it.type == ConnType.RDP }} RDP); $online were reachable at the last status check. ")
            if (d.isNotEmpty()) append("${d.size} network diagnostic run(s) are included. ")
            if (a.isNotEmpty()) append("${a.size} security assessment(s) produced an average score of ${"%.0f".format(avgScore)}/100. ")
            if (f.isNotEmpty()) append("There are ${open.size} open finding(s): ${open.count { it.severity == Severity.CRITICAL }} critical, ${open.count { it.severity == Severity.HIGH }} high, ${open.count { it.severity == Severity.MEDIUM }} medium and ${open.count { it.severity == Severity.LOW }} low; ${f.count { it.status == FindingStatus.RESOLVED }} have been resolved. ")
            if (isEmpty()) append("No data was recorded for the selected scope and period.")
        }.trim()
    }

    private suspend fun folderIds(root: Long): List<Long> {
        val all = db.folders().all()
        val out = mutableListOf(root)
        var frontier = listOf(root)
        while (frontier.isNotEmpty()) { frontier = all.filter { it.parentId in frontier }.map { it.id }; out += frontier }
        return out
    }

    suspend fun build(r: ReportRequest): ReportDocument = withContext(Dispatchers.IO) {
        val s = settings.value
        val folders = db.folders().all().associate { it.id to it.name }
        var conns = db.connections().all()
        var diags = db.diagnostics().all()
        var assessments = db.assessments().all()
        var findings = db.findings().all()
        var acts: List<ActivityEntity> = emptyList()
        var scope = "All infrastructure"
        val sections = mutableListOf<ReportSection>()

        when (r.kind) {
            ReportKind.FOLDER, ReportKind.COMBINED -> {
                if (r.kind == ReportKind.FOLDER && r.folderId != null) {
                    val ids = folderIds(r.folderId)
                    conns = conns.filter { it.folderId in ids }
                    diags = diags.filter { it.folderId in ids }
                    assessments = assessments.filter { it.folderId in ids }
                    findings = findings.filter { it.folderId in ids }
                    acts = ids.flatMap { db.activity().byFolder(it) }
                    scope = "Folder: ${folders[r.folderId] ?: "?"}" + if (ids.size > 1) " (+${ids.size - 1} subfolders)" else ""
                } else {
                    acts = folders.keys.flatMap { db.activity().byFolder(it) }
                }
                diags = diags.filter { inRange(it.createdAt, r) }; assessments = assessments.filter { inRange(it.createdAt, r) }
                acts = acts.filter { inRange(it.timestamp, r) }.sortedByDescending { it.timestamp }
                sections += ReportSection("Overview", keyValues = listOfNotNull(
                    ("Folder name" to (folders[r.folderId] ?: "")).takeIf { r.folderId != null },
                    "Total SSH profiles" to conns.count { it.type == ConnType.SSH }.toString(),
                    "Total RDP profiles" to conns.count { it.type == ConnType.RDP }.toString(),
                    "Reachable (last check)" to "${conns.count { it.lastStatus == "ONLINE" }} / ${conns.size}",
                    "Network diagnostics" to diags.size.toString(), "Security assessments" to assessments.size.toString(),
                    "Open findings" to findings.count { it.status != FindingStatus.RESOLVED }.toString()))
                sections += ReportSection("Server inventory", tables = listOf(inventoryTable(conns, folders)))
                sections += ReportSection("Connection history & availability", tables = listOf(historyTable(acts), availabilityTable(conns)))
                sections += pingSections(diags) + traceSections(diags) + mtrSections(diags)
                sections += ReportSection("Security assessment results", tables = listOf(assessmentsTable(assessments)) + assessments.take(10).map { checksTable(it) })
                sections += ReportSection("Vulnerability findings", tables = listOf(findingsTable(findings)))
            }
            ReportKind.SSH, ReportKind.RDP -> {
                val c = conns.firstOrNull { it.id == r.connectionId } ?: throw IllegalArgumentException("Connection not found")
                conns = listOf(c)
                scope = "${c.type} connection: ${c.name} (${c.host}:${c.port})"
                diags = db.diagnostics().byConnection(c.id).filter { inRange(it.createdAt, r) } +
                    diags.filter { it.connectionId == null && Fmt.cleanHost(it.target).equals(Fmt.cleanHost(c.host), true) && inRange(it.createdAt, r) }
                assessments = assessments.filter { (it.connectionId == c.id || it.target.equals(c.host, true)) && inRange(it.createdAt, r) }
                findings = findings.filter { it.target.startsWith(c.host, true) }
                acts = db.activity().byConnection(c.id).filter { inRange(it.timestamp, r) }
                val logs = db.terminalLogs().byConnection(c.id)
                sections += ReportSection("Connection profile", keyValues = listOf(
                    "Name" to c.name, "Type" to c.type, "Host" to c.host, "Port" to c.port.toString(), "Username" to c.username,
                    "Authentication" to c.authType.lowercase().replace('_', ' ') + if (c.credentialId != null) " (vault credential)" else "",
                    "Folder" to (folders[c.folderId] ?: ""), "Operating system" to c.os, "Environment" to c.environment,
                    "Tags" to c.tags, "Created" to Fmt.dateTime(c.createdAt), "Last connected" to Fmt.dateTime(c.lastConnectedAt),
                    "Last status" to "${c.lastStatus} (${Fmt.dateTime(c.lastCheckedAt)})") +
                    if (c.type == ConnType.RDP) listOf("Security mode" to c.rdpSecurity, "Resolution" to if (c.rdpWidth > 0) "${c.rdpWidth}×${c.rdpHeight}" else "Fit to device") else emptyList())
                sections += ReportSection("Session history", tables = listOf(historyTable(acts)) +
                    if (logs.isNotEmpty()) listOf(ReportTable("Saved terminal logs", listOf("Started", "Ended", "Size"), logs.map { listOf(Fmt.dateTime(it.startedAt), Fmt.dateTime(it.endedAt), Fmt.bytes(it.sizeBytes)) })) else emptyList())
                sections += pingSections(diags) + traceSections(diags) + mtrSections(diags)
                if (assessments.isNotEmpty()) sections += ReportSection("Security assessments", tables = listOf(assessmentsTable(assessments)) + assessments.take(10).map { checksTable(it) })
                if (findings.isNotEmpty()) sections += ReportSection("Findings", tables = listOf(findingsTable(findings)))
            }
            ReportKind.PORTS -> {
                val d = r.diagnosticId?.let { id -> diags.firstOrNull { it.id == id } }
                val list = if (d != null) listOf(d) else diags.filter { it.tool == "PORT" && (r.folderId == null || it.folderId == r.folderId) && inRange(it.createdAt, r) }
                diags = list; conns = emptyList(); assessments = emptyList(); findings = emptyList()
                scope = if (d != null) "Port test of ${d.target}" else "${list.size} port test(s)"
                sections += portSections(list)
            }
            ReportKind.PING, ReportKind.TRACEROUTE, ReportKind.MTR -> {
                val d = (r.diagnosticId?.let { id -> diags.firstOrNull { it.id == id } })
                val list = if (d != null) listOf(d) else diags.filter { it.tool == when (r.kind) { ReportKind.PING -> "PING"; ReportKind.TRACEROUTE -> "TRACEROUTE"; else -> "MTR" } &&
                    (r.folderId == null || it.folderId == r.folderId) && inRange(it.createdAt, r) }
                diags = list; conns = emptyList(); assessments = emptyList(); findings = emptyList()
                scope = if (d != null) "${r.kind} to ${d.target}" else "${list.size} ${r.kind} run(s)"
                sections += pingSections(list) + traceSections(list) + mtrSections(list)
            }
            ReportKind.SECURITY -> {
                val list = r.assessmentId?.let { id -> assessments.filter { it.id == id } }
                    ?: assessments.filter { (r.folderId == null || it.folderId == r.folderId) && inRange(it.createdAt, r) }
                assessments = list
                findings = findings.filter { f -> list.any { it.id == f.assessmentId } }
                conns = emptyList(); diags = emptyList()
                scope = if (list.size == 1) "${list[0].type} — ${list[0].target}" else "${list.size} assessments"
                sections += ReportSection("Assessment overview", tables = listOf(assessmentsTable(list)))
                list.forEach { a -> sections += ReportSection("${a.type}: ${a.target}", paragraphs = listOf("Score ${a.score}/100 — ${a.summary} (${Fmt.dateTime(a.createdAt)})"), tables = listOf(checksTable(a))) }
            }
            ReportKind.VULNS -> {
                findings = findings.filter { (r.folderId == null || it.folderId == r.folderId) && inRange(it.createdAt, r) }
                conns = emptyList(); diags = emptyList(); assessments = emptyList()
                scope = (r.folderId?.let { "Folder: ${folders[it]}" } ?: "All findings")
                val open = findings.filter { it.status != FindingStatus.RESOLVED }
                sections += ReportSection("Remediation status", keyValues = FindingStatus.ALL.map { st -> st.replace('_', ' ') to findings.count { it.status == st }.toString() } +
                    listOf("Mean CVSS (open)" to (open.mapNotNull { it.cvss }.takeIf { it.isNotEmpty() }?.average()?.let { "%.1f".format(it) } ?: "—")))
                sections += ReportSection("Technical findings", tables = listOf(findingsTable(findings)))
                findings.filter { it.status != FindingStatus.RESOLVED && Severity.rank(it.severity) <= 1 }.take(30).forEach { f ->
                    sections += ReportSection("[${f.severity}] ${f.title}", keyValues = listOfNotNull(
                        "Target" to f.target, ("CVSS" to (f.cvss?.toString() ?: "")).takeIf { f.cvss != null }, ("CVE" to f.cve).takeIf { f.cve.isNotBlank() },
                        "Status" to f.status, "Description" to f.description.take(1500), "Recommendation" to f.recommendation.take(1500)))
                }
            }
            ReportKind.INVENTORY -> {
                if (r.folderId != null) { val ids = folderIds(r.folderId); conns = conns.filter { it.folderId in ids } }
                val assets = db.assets().all()
                diags = emptyList(); assessments = emptyList(); findings = emptyList()
                scope = r.folderId?.let { "Folder: ${folders[it]}" } ?: "All servers"
                sections += ReportSection("Server inventory", tables = listOf(inventoryTable(conns, folders), availabilityTable(conns)))
                sections += ReportSection("Security asset inventory", tables = listOf(ReportTable("Assets",
                    listOf("Hostname", "IP", "OS", "Exposed services", "Owner", "Environment", "Authorized", "Last audit"),
                    assets.map { listOf(it.hostname, it.ip, it.os, it.services, it.owner, it.environment, if (it.authorized) "Yes (${it.authorizationRef})" else "No", Fmt.dateTime(it.lastAuditAt)) })))
            }
        }

        val openFindings = findings.filter { it.status != FindingStatus.RESOLVED }
        ReportDocument(
            title = r.title.ifBlank { "${r.kind} report" }, kind = r.kind,
            company = r.company.ifBlank { s.companyName }, author = r.author.ifBlank { s.reportAuthor },
            generatedAt = System.currentTimeMillis(), dateFrom = r.dateFrom, dateTo = r.dateTo, scope = scope,
            executiveSummary = r.executiveSummary.ifBlank { autoSummary(conns, findings, assessments, diags) },
            severity = if (findings.isNotEmpty() || r.kind in listOf(ReportKind.SECURITY, ReportKind.VULNS, ReportKind.FOLDER, ReportKind.COMBINED)) sevSummary(openFindings) else null,
            sections = sections, recommendations = recommendationsFrom(findings), includeSignature = r.includeSignature,
            logoPath = s.logoPath,
        )
    }

    /** Builds the report and writes each requested format into the folder's reports directory. */
    suspend fun generate(r: ReportRequest): List<File> = withContext(Dispatchers.IO) {
        val doc = build(r)
        val dir = files.reportsDir(r.folderId)
        val base = AppFiles.safeName(doc.title) + "_" + AppFiles.stamp()
        r.formats.map { f ->
            val out = File(dir, "$base.${ReportFormat.ext(f)}")
            when (f) {
                ReportFormat.PDF -> PdfReportRenderer().render(doc, out)
                ReportFormat.XLSX -> XlsxWriter.write(doc, out)
                ReportFormat.CSV -> CsvWriter.write(doc, out)
                ReportFormat.JSON -> JsonReportWriter.write(doc, out)
                ReportFormat.HTML -> HtmlWriter.write(doc, out)
            }
            db.reports().insert(ReportEntity(folderId = r.folderId, title = doc.title, kind = r.kind, format = f, filePath = out.absolutePath, sizeBytes = out.length()))
            activity.log(ActivityType.REPORT_EXPORT, "Generated $f report '${doc.title}'", folderId = r.folderId, connectionId = r.connectionId)
            out
        }
    }
}
