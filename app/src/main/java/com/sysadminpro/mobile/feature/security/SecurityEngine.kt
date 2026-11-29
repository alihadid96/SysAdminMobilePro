package com.sysadminpro.mobile.feature.security

import android.content.Context
import android.net.Uri
import android.util.Xml
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AssessmentEntity
import com.sysadminpro.mobile.core.db.AssetEntity
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FindingEntity
import com.sysadminpro.mobile.core.db.FindingStatus
import com.sysadminpro.mobile.core.db.Severity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.security.VaultRepository
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.network.NetTools
import com.sysadminpro.mobile.feature.network.PortResult
import com.sysadminpro.mobile.feature.network.systemDns
import com.sysadminpro.mobile.feature.ssh.SshManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

class ScopeException(msg: String) : Exception(msg)

data class AuditProgress(val done: Int, val total: Int, val open: List<PortResult>)

data class ImportSummary(val source: String, val hosts: Int, val findings: Int, val skipped: Int)

data class NvdCve(val id: String, val description: String, val cvss: Double?, val severity: String, val published: String, val references: List<String>)

@Singleton
class SecurityEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val ssh: SshManager,
    private val settings: AppSettings,
    private val activity: ActivityLogger,
    private val vault: VaultRepository,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lastRun = ConcurrentHashMap<String, Long>()

    // ---------------- Scope controls ----------------

    /** Returns the authorized asset for [host] or throws. Every assessment passes through here. */
    suspend fun requireAuthorized(host: String): AssetEntity {
        val h = Fmt.cleanHost(host).lowercase()
        val assets = db.assets().all()
        val resolved = withContext(Dispatchers.IO) {
            try { InetAddress.getAllByName(h).mapNotNull { it.hostAddress } } catch (_: Exception) { emptyList() }
        }
        val asset = assets.firstOrNull { a ->
            a.hostname.equals(h, true) || a.ip.equals(h, true) || (a.ip.isNotBlank() && a.ip in resolved) ||
                (a.ip.contains('/') && resolved.any { ipInCidr(it, a.ip) })
        } ?: throw ScopeException("$host is not in the asset inventory. Add it under Security → Assets and confirm authorization first.")
        if (!asset.authorized) throw ScopeException("${asset.hostname} is in the inventory but not marked as authorized for assessment.")
        return asset
    }

    private fun ipInCidr(ip: String, cidr: String): Boolean = try {
        val (net, bits) = cidr.split('/').let { it[0] to it[1].toInt() }
        val a = InetAddress.getByName(ip).address; val n = InetAddress.getByName(net).address
        if (a.size != n.size) false else {
            var ok = true
            for (i in 0 until bits) {
                val byte = i / 8; val bit = 7 - (i % 8)
                if (((a[byte].toInt() shr bit) and 1) != ((n[byte].toInt() shr bit) and 1)) { ok = false; break }
            }
            ok
        }
    } catch (_: Exception) { false }

    private fun rateLimit(key: String) {
        val cooldown = settings.value.auditCooldownSec * 1000L
        val last = lastRun[key] ?: 0
        val wait = cooldown - (System.currentTimeMillis() - last)
        if (wait > 0) throw ScopeException("Rate limit: wait ${wait / 1000 + 1}s before re-running this assessment on the same target.")
        lastRun[key] = System.currentTimeMillis()
    }

    // ---------------- Assessments ----------------

    private suspend fun persist(type: String, target: String, folderId: Long?, asset: AssetEntity?, connectionId: Long?, results: List<CheckResult>): Long {
        val score = scoreOf(results)
        val failed = results.filter { !it.passed && it.severity != Severity.INFO }
        val summary = if (failed.isEmpty()) "All ${results.size} checks passed" else
            "${failed.size} issue(s): " + Severity.ALL.mapNotNull { s -> failed.count { it.severity == s }.takeIf { it > 0 }?.let { "$it ${s.lowercase()}" } }.joinToString()
        val id = db.assessments().insert(AssessmentEntity(folderId = folderId, assetId = asset?.id, connectionId = connectionId, type = type,
            target = target, score = score, summary = summary, detailJson = json.encodeToString(results)))
        db.findings().insertAll(failed.map {
            FindingEntity(folderId = folderId, assetId = asset?.id, assessmentId = id, source = "ASSESSMENT", target = target,
                title = "${it.category}: ${it.title}", severity = it.severity, description = it.detail, recommendation = it.recommendation)
        })
        activity.log(ActivityType.SECURITY, "$type on $target — score $score/100, $summary", folderId = folderId, connectionId = connectionId, server = target)
        return id
    }

    /** Runs credentialed checks over SSH against an authorized Linux server profile. */
    suspend fun runRemote(conn: ConnectionEntity, types: List<String>, oneTimePassword: String? = null): List<Long> {
        require(conn.type == ConnType.SSH) { "Remote checks need an SSH profile" }
        val asset = requireAuthorized(conn.host)
        rateLimit("remote:${conn.id}")
        val client = ssh.connectClient(conn, oneTimePassword)
        val ids = mutableListOf<Long>()
        try {
            withContext(Dispatchers.IO) {
                for (t in types) {
                    val (cmd, analyzer) = when (t) {
                        AssessmentTypes.SSH_CONFIG -> LinuxAnalyzers.SSHD_CMD to LinuxAnalyzers::sshd
                        AssessmentTypes.FIREWALL -> LinuxAnalyzers.FIREWALL_CMD to LinuxAnalyzers::firewall
                        AssessmentTypes.AUTH -> LinuxAnalyzers.AUTH_CMD to LinuxAnalyzers::auth
                        AssessmentTypes.PATCH -> LinuxAnalyzers.PATCH_CMD to LinuxAnalyzers::patch
                        AssessmentTypes.SERVER -> LinuxAnalyzers.SERVER_CMD to LinuxAnalyzers::server
                        else -> continue
                    }
                    val res = ssh.exec(client, cmd, 60)
                    val results = analyzer(res.stdout)
                    ids += persist(t, conn.host, conn.folderId, asset, conn.id, results)
                    if (t == AssessmentTypes.PATCH) {
                        val os = LinuxAnalyzers.sections(res.stdout)["OS"]?.lines()?.firstOrNull()?.trim()
                        if (!os.isNullOrBlank()) db.assets().update(asset.copy(os = os))
                    }
                }
            }
        } finally {
            try { client.disconnect() } catch (_: Exception) {}
        }
        return ids
    }

    suspend fun runNetwork(type: String, target: String, port: Int?, folderId: Long?): Long {
        val host = when (type) {
            AssessmentTypes.HEADERS -> try { URL(if (target.startsWith("http")) target else "https://$target").host } catch (_: Exception) { target }
            else -> target
        }
        val asset = requireAuthorized(host)
        rateLimit("$type:$target")
        val results = when (type) {
            AssessmentTypes.RDP -> NetworkChecks.rdp(Fmt.cleanHost(host), port ?: 3389)
            AssessmentTypes.TLS -> NetworkChecks.tls(Fmt.cleanHost(host), port ?: 443)
            AssessmentTypes.HEADERS -> NetworkChecks.headers(target)
            AssessmentTypes.DNS -> NetworkChecks.dns(host, dnsServer())
            else -> throw IllegalArgumentException("Unknown assessment $type")
        }
        return persist(type, target, folderId ?: asset.folderId, asset, null, results)
    }

    fun dnsServer(): String = settings.value.dnsServer.ifBlank { NetTools.systemDns(context).firstOrNull() ?: "1.1.1.1" }

    // ---------------- Port & service audit ----------------

    suspend fun portAudit(asset: AssetEntity, ports: List<Int>, onProgress: (AuditProgress) -> Unit): Long {
        val authorized = requireAuthorized(asset.ip.ifBlank { asset.hostname })
        val s = settings.value
        val list = ports.distinct().filter { it in 1..65535 }
        if (list.size > s.maxPortsPerAudit) throw ScopeException("Port list exceeds the safety limit of ${s.maxPortsPerAudit} ports per audit.")
        rateLimit("ports:${asset.id}")
        val host = Fmt.cleanHost(asset.ip.ifBlank { asset.hostname })
        val sem = Semaphore(s.auditConcurrency.coerceIn(1, 64))
        val open = java.util.Collections.synchronizedList(mutableListOf<PortResult>())
        var done = 0
        coroutineScope {
            list.map { p ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val r = NetTools.tcpConnect(host, p, 1200, grabBanner = true)
                        if (r.open) open += r
                        delay(15) // pacing
                        synchronized(this@SecurityEngine) { done++ }
                        onProgress(AuditProgress(done, list.size, synchronized(open) { open.sortedBy { it.port } }))
                    }
                }
            }.awaitAll()
        }
        val expected = asset.expectedPorts.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
        val results = mutableListOf<CheckResult>()
        val c = AssessmentTypes.PORTS
        results += CheckResult(c, "Ports scanned", true, Severity.INFO, "${list.size} TCP ports, ${open.size} open")
        open.sortedBy { it.port }.forEach { r ->
            val svc = ServiceCatalog.name(r.port, r.banner)
            val unexpected = expected.isNotEmpty() && r.port !in expected
            val risk = ServiceCatalog.risk(r.port)
            val sev = when { unexpected && risk != null -> risk; unexpected -> Severity.MEDIUM; risk != null && expected.isEmpty() -> risk; else -> Severity.INFO }
            results += CheckResult(c, "Port ${r.port}/tcp open — $svc", sev == Severity.INFO, sev,
                (if (unexpected) "Unexpected exposed port. " else "") + (if (r.banner.isNotBlank()) "Banner: ${r.banner}" else "No banner"),
                ServiceCatalog.advice(r.port) ?: if (unexpected) "Close the port or add it to the asset's expected ports after review." else "")
        }
        val services = open.sortedBy { it.port }.joinToString(", ") { "${it.port}/${ServiceCatalog.name(it.port, it.banner)}" }
        db.assets().update(authorized.copy(services = services, lastAuditAt = System.currentTimeMillis()))
        return persist(c, host, asset.folderId, authorized, asset.connectionId, results)
    }

    // ---------------- Vulnerability management ----------------

    suspend fun importScan(uri: Uri, folderId: Long?): ImportSummary = withContext(Dispatchers.IO) {
        val name = uri.lastPathSegment ?: "scan"
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("Cannot read file")
        val text = String(bytes, Charsets.UTF_8)
        val findings = when {
            text.contains("<NessusClientData_v2") -> parseNessus(text)
            text.contains("<report") && (text.contains("<results") || text.contains("<result ")) -> parseOpenVas(text)
            text.trimStart().startsWith("[") || text.trimStart().startsWith("{") -> parseJson(text)
            else -> parseCsv(text)
        }
        var skipped = 0
        val existing = db.findings().all().map { "${it.target}|${it.title}|${it.cve}" }.toSet()
        val rows = findings.filter { f ->
            val dup = "${f.target}|${f.title}|${f.cve}" in existing
            if (dup) skipped++
            !dup
        }.map { it.copy(folderId = folderId) }
        db.findings().insertAll(rows)
        val hosts = rows.map { it.target }.distinct()
        val source = when { text.contains("<NessusClientData_v2") -> "Nessus"; text.contains("<report") -> "OpenVAS/Greenbone"; else -> "CSV/JSON" }
        activity.log(ActivityType.SECURITY, "Imported ${rows.size} findings from $source scan ($name)", folderId = folderId)
        ImportSummary(source, hosts.size, rows.size, skipped)
    }

    private fun sevFromNessus(s: Int) = when (s) { 4 -> Severity.CRITICAL; 3 -> Severity.HIGH; 2 -> Severity.MEDIUM; 1 -> Severity.LOW; else -> Severity.INFO }

    private fun parseNessus(xml: String): List<FindingEntity> {
        val out = mutableListOf<FindingEntity>()
        val p = Xml.newPullParser(); p.setInput(xml.reader())
        var host = ""
        var cur: MutableMap<String, String>? = null
        var tag = ""
        val cves = mutableListOf<String>()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = p.name
                    if (p.name == "ReportHost") host = p.getAttributeValue(null, "name") ?: ""
                    if (p.name == "ReportItem") {
                        cves.clear()
                        cur = mutableMapOf("severity" to (p.getAttributeValue(null, "severity") ?: "0"),
                            "pluginName" to (p.getAttributeValue(null, "pluginName") ?: ""), "port" to (p.getAttributeValue(null, "port") ?: ""))
                    }
                }
                XmlPullParser.TEXT -> {
                    val m = cur
                    val t = p.text?.trim().orEmpty()
                    if (m != null && t.isNotEmpty()) {
                        when (tag) {
                            "cve" -> cves.add(t)
                            "cvss3_base_score", "cvss_base_score", "solution", "description", "synopsis", "plugin_name" -> {
                                if (!m.containsKey(tag)) m[tag] = t
                            }
                            else -> {}
                        }
                    }
                }
                XmlPullParser.END_TAG -> if (p.name == "ReportItem") {
                    cur?.also { m ->
                        val sev = sevFromNessus(m["severity"]?.toIntOrNull() ?: 0)
                        if (sev != Severity.INFO) {
                            val cvss = (m["cvss3_base_score"] ?: m["cvss_base_score"])?.toDoubleOrNull()
                            out += FindingEntity(source = "IMPORT:Nessus", target = host + (m["port"]?.takeIf { it != "0" }?.let { ":$it" } ?: ""),
                                title = m["pluginName"].orEmpty().ifBlank { m["plugin_name"].orEmpty() }, severity = sev, cvss = cvss,
                                cve = cves.distinct().joinToString(","), description = (m["synopsis"] ?: m["description"] ?: "").take(2000),
                                recommendation = m["solution"].orEmpty().take(2000))
                        }
                    }
                    cur = null
                }
            }
        }
        return out
    }

    private fun parseOpenVas(xml: String): List<FindingEntity> {
        val out = mutableListOf<FindingEntity>()
        val p = Xml.newPullParser(); p.setInput(xml.reader())
        val stack = ArrayDeque<String>()
        var cur: MutableMap<String, String>? = null
        val cves = mutableListOf<String>()
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    stack.addLast(p.name)
                    if (p.name == "result" && stack.count { it == "result" } == 1 && stack.contains("results")) { cur = mutableMapOf(); cves.clear() }
                    if (p.name == "ref" && cur != null && p.getAttributeValue(null, "type") == "cve") p.getAttributeValue(null, "id")?.let { cves += it }
                }
                XmlPullParser.TEXT -> {
                    val m = cur
                    val t = p.text?.trim().orEmpty()
                    if (m != null && t.isNotEmpty()) {
                        val path = stack.takeLast(2).joinToString("/")
                        when {
                            path == "result/name" -> m["name"] = t
                            path == "result/host" -> m["host"] = t
                            path == "result/port" -> m["port"] = t
                            path == "result/severity" -> m["severity"] = t
                            path == "result/description" -> m["description"] = t
                            path == "nvt/solution" -> m["solution"] = t
                            path == "nvt/cve" && t != "NOCVE" -> cves.addAll(t.split(',').map { it.trim() })
                            else -> {}
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (p.name == "result" && stack.count { it == "result" } == 1 && cur != null) {
                        val m = cur!!
                        val score = m["severity"]?.toDoubleOrNull()
                        val sev = Severity.fromCvss(score)
                        if (sev != Severity.INFO) out += FindingEntity(source = "IMPORT:OpenVAS", target = m["host"].orEmpty() + (m["port"]?.let { " $it" } ?: ""),
                            title = m["name"].orEmpty(), severity = sev, cvss = score, cve = cves.distinct().joinToString(","),
                            description = m["description"].orEmpty().take(2000), recommendation = m["solution"].orEmpty().take(2000))
                        cur = null
                    }
                    stack.removeLastOrNull()
                }
            }
        }
        return out
    }

    private fun normSeverity(s: String?, cvss: Double?): String {
        val u = s?.trim()?.uppercase().orEmpty()
        return when {
            u.startsWith("CRIT") -> Severity.CRITICAL; u.startsWith("HIGH") -> Severity.HIGH
            u.startsWith("MED") -> Severity.MEDIUM; u.startsWith("LOW") -> Severity.LOW
            else -> Severity.fromCvss(cvss)
        }
    }

    private fun parseJson(text: String): List<FindingEntity> {
        val el = json.parseToJsonElement(text)
        val arr = if (text.trimStart().startsWith("[")) el.jsonArray else (el.jsonObject["findings"] ?: el.jsonObject["vulnerabilities"])?.jsonArray ?: return emptyList()
        return arr.map { it.jsonObject }.map { o ->
            fun s(vararg k: String) = k.firstNotNullOfOrNull { (o[it] as? JsonPrimitive)?.content }.orEmpty()
            val cvss = s("cvss", "cvss_score", "score").toDoubleOrNull()
            FindingEntity(source = "IMPORT:JSON", target = s("host", "target", "asset", "ip"), title = s("title", "name", "plugin"),
                severity = normSeverity(s("severity", "risk"), cvss), cvss = cvss, cve = s("cve", "cves"),
                description = s("description", "synopsis"), recommendation = s("recommendation", "solution", "remediation"))
        }.filter { it.title.isNotBlank() }
    }

    private fun splitCsv(line: String): List<String> {
        val out = mutableListOf<String>(); val sb = StringBuilder(); var q = false; var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                q && ch == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                ch == '"' -> q = !q
                ch == ',' && !q -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(ch)
            }
            i++
        }
        out += sb.toString(); return out
    }

    private fun parseCsv(text: String): List<FindingEntity> {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.size < 2) return emptyList()
        val head = splitCsv(lines[0]).map { it.trim().lowercase() }
        fun idx(vararg k: String) = k.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } } ?: -1
        val iTitle = idx("title", "name", "plugin name", "vulnerability"); val iSev = idx("severity", "risk")
        val iCvss = idx("cvss", "cvss v3.0 base score", "cvss score", "cvss3"); val iCve = idx("cve", "cves")
        val iHost = idx("host", "ip", "target", "asset"); val iPort = idx("port")
        val iDesc = idx("description", "synopsis"); val iRec = idx("recommendation", "solution", "remediation")
        return lines.drop(1).map { splitCsv(it) }.mapNotNull { r ->
            fun g(i: Int) = if (i in r.indices) r[i].trim() else ""
            val title = g(iTitle); if (title.isBlank()) return@mapNotNull null
            val cvss = g(iCvss).toDoubleOrNull()
            val sev = normSeverity(g(iSev), cvss)
            if (sev == Severity.INFO && g(iSev).uppercase().let { it == "NONE" || it == "INFO" }) return@mapNotNull null
            FindingEntity(source = "IMPORT:CSV", target = g(iHost) + g(iPort).takeIf { it.isNotBlank() && it != "0" }?.let { ":$it" }.orEmpty(),
                title = title, severity = sev, cvss = cvss, cve = g(iCve), description = g(iDesc).take(2000), recommendation = g(iRec).take(2000))
        }
    }

    /** Looks up a CVE in the NIST NVD API 2.0. Uses an API token named "NVD" from the vault when unlocked. */
    suspend fun lookupCve(cveId: String): NvdCve = withContext(Dispatchers.IO) {
        val id = cveId.trim().uppercase()
        require(Regex("CVE-\\d{4}-\\d{4,}").matches(id)) { "Enter a CVE id like CVE-2024-3094" }
        val conn = URL("https://services.nvd.nist.gov/rest/json/cves/2.0?cveId=$id").openConnection() as HttpURLConnection
        conn.connectTimeout = 10000; conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "SysAdminMobilePro/1.0")
        try {
            val token = vault.list().firstOrNull { it.type == "API_TOKEN" && it.name.equals("NVD", true) }
            if (token != null && vault.isUnlocked()) conn.setRequestProperty("apiKey", vault.reveal(token.id).secret)
        } catch (_: Exception) {}
        val body = conn.inputStream.bufferedReader().readText()
        conn.disconnect()
        val root = json.parseToJsonElement(body).jsonObject
        val vuln = root["vulnerabilities"]?.jsonArray?.firstOrNull()?.jsonObject?.get("cve")?.jsonObject
            ?: throw IllegalStateException("$id not found in NVD")
        val desc = vuln["descriptions"]?.jsonArray?.map { it.jsonObject }?.firstOrNull { it["lang"]?.jsonPrimitive?.content == "en" }
            ?.get("description")?.jsonPrimitive?.content.orEmpty()
        val metrics = vuln["metrics"]?.jsonObject
        val m = listOf("cvssMetricV40", "cvssMetricV31", "cvssMetricV30", "cvssMetricV2").firstNotNullOfOrNull { metrics?.get(it)?.jsonArray?.firstOrNull()?.jsonObject }
        val data = m?.get("cvssData")?.jsonObject
        val score = data?.get("baseScore")?.jsonPrimitive?.content?.toDoubleOrNull()
        val refs = vuln["references"]?.jsonArray?.mapNotNull { it.jsonObject["url"]?.jsonPrimitive?.content }?.take(8).orEmpty()
        NvdCve(id, desc, score, Severity.fromCvss(score), vuln["published"]?.jsonPrimitive?.content.orEmpty(), refs)
    }

    suspend fun setStatus(f: FindingEntity, status: String, note: String) {
        db.findings().update(f.copy(status = status, statusNote = note, resolvedAt = if (status == FindingStatus.RESOLVED) System.currentTimeMillis() else null))
        activity.log(ActivityType.SECURITY, "Finding '${f.title.take(80)}' → $status", folderId = f.folderId, server = f.target)
    }
}

object ServiceCatalog {
    private val names = mapOf(
        20 to "ftp-data", 21 to "ftp", 22 to "ssh", 23 to "telnet", 25 to "smtp", 53 to "dns", 69 to "tftp", 80 to "http",
        88 to "kerberos", 110 to "pop3", 111 to "rpcbind", 123 to "ntp", 135 to "msrpc", 137 to "netbios-ns", 139 to "netbios-ssn",
        143 to "imap", 161 to "snmp", 389 to "ldap", 443 to "https", 445 to "smb", 465 to "smtps", 514 to "syslog", 587 to "submission",
        631 to "ipp", 636 to "ldaps", 873 to "rsync", 993 to "imaps", 995 to "pop3s", 1080 to "socks", 1433 to "mssql", 1521 to "oracle",
        1723 to "pptp", 2049 to "nfs", 2375 to "docker", 2376 to "docker-tls", 3000 to "http-alt", 3306 to "mysql", 3389 to "rdp",
        4822 to "guacd", 5000 to "http-alt", 5432 to "postgresql", 5601 to "kibana", 5900 to "vnc", 5985 to "winrm", 5986 to "winrm-https",
        6379 to "redis", 6443 to "kubernetes-api", 8000 to "http-alt", 8080 to "http-proxy", 8443 to "https-alt", 8888 to "http-alt",
        9090 to "prometheus", 9200 to "elasticsearch", 9418 to "git", 10250 to "kubelet", 11211 to "memcached", 27017 to "mongodb",
    )
    private val risks = mapOf(
        23 to Severity.HIGH, 21 to Severity.MEDIUM, 69 to Severity.HIGH, 111 to Severity.MEDIUM, 135 to Severity.MEDIUM, 139 to Severity.MEDIUM,
        445 to Severity.HIGH, 161 to Severity.MEDIUM, 1433 to Severity.HIGH, 1521 to Severity.HIGH, 2375 to Severity.CRITICAL, 3306 to Severity.HIGH,
        3389 to Severity.MEDIUM, 5432 to Severity.HIGH, 5900 to Severity.HIGH, 5985 to Severity.MEDIUM, 6379 to Severity.CRITICAL,
        9200 to Severity.HIGH, 10250 to Severity.HIGH, 11211 to Severity.HIGH, 27017 to Severity.CRITICAL, 4822 to Severity.HIGH,
    )
    val TOP_PORTS = listOf(21, 22, 23, 25, 53, 69, 80, 88, 110, 111, 123, 135, 137, 139, 143, 161, 389, 443, 445, 465, 514, 587, 631, 636,
        873, 993, 995, 1080, 1433, 1521, 1723, 2049, 2375, 2376, 3000, 3306, 3389, 4822, 5000, 5432, 5601, 5900, 5985, 5986, 6379, 6443,
        8000, 8080, 8443, 8888, 9090, 9200, 9418, 10250, 11211, 27017)

    fun name(port: Int, banner: String): String {
        val b = banner.lowercase()
        return when {
            b.startsWith("ssh-") -> "ssh (${banner.take(40)})"
            b.startsWith("http/") -> "http"
            b.contains("smtp") || b.startsWith("220 ") && port in listOf(25, 587) -> "smtp"
            b.startsWith("220") -> "ftp"
            b.contains("mysql") -> "mysql"
            else -> names[port] ?: "unknown"
        }
    }

    fun risk(port: Int): String? = risks[port]

    fun advice(port: Int): String? = when (port) {
        23 -> "Disable telnet; use SSH."
        21 -> "Replace FTP with SFTP/FTPS."
        445, 139, 135 -> "Never expose SMB/RPC beyond trusted segments; block at the perimeter."
        3389 -> "Restrict RDP to VPN or RD Gateway and enforce NLA."
        2375 -> "Unauthenticated Docker API allows host takeover — close immediately or require TLS (2376)."
        6379, 27017, 9200, 11211 -> "Bind to localhost/private network and require authentication."
        3306, 5432, 1433, 1521 -> "Restrict database ports to application servers only."
        5900 -> "Tunnel VNC over SSH/VPN."
        4822 -> "guacd should only accept connections from trusted clients (firewall it; enable TLS)."
        10250 -> "Require kubelet authentication/authorization."
        else -> null
    }

    fun parsePorts(spec: String): List<Int> {
        if (spec.isBlank() || spec.trim().equals("top", true)) return TOP_PORTS
        return spec.split(',').flatMap { part ->
            val t = part.trim()
            if (t.contains('-')) {
                val (a, b) = t.split('-').map { it.trim().toInt() }
                (a..b).toList()
            } else listOfNotNull(t.toIntOrNull())
        }.filter { it in 1..65535 }.distinct()
    }
}
