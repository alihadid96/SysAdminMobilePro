package com.sysadminpro.mobile.feature.network

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.DiagnosticEntity
import com.sysadminpro.mobile.core.prefs.AppSettings
import com.sysadminpro.mobile.core.util.ActivityLogger
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.reports.MtrResultJson
import com.sysadminpro.mobile.feature.reports.PingResultJson
import com.sysadminpro.mobile.feature.reports.TraceResultJson
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject

private val json = Json { encodeDefaults = true }

abstract class DiagViewModel(protected val db: AppDatabase, protected val activity: ActivityLogger) : ViewModel() {
    val running = MutableStateFlow(false)
    val savedId = MutableStateFlow<Long?>(null)
    val error = MutableStateFlow<String?>(null)
    protected var job: Job? = null
    var folderId: Long? = null
    var connectionId: Long? = null

    fun bind(folder: Long, conn: Long) { folderId = folder.takeIf { it > 0 }; connectionId = conn.takeIf { it > 0 } }

    protected suspend fun save(tool: String, target: String, summary: String, resultJson: String, success: Boolean, activityType: String) {
        val id = db.diagnostics().insert(DiagnosticEntity(folderId = folderId, connectionId = connectionId, tool = tool, target = target,
            summary = summary, resultJson = resultJson, success = success))
        savedId.value = id
        activity.log(activityType, "$tool $target — $summary", status = if (success) "SUCCESS" else "FAILURE", folderId = folderId, connectionId = connectionId, server = target)
    }

    fun stop() { job?.cancel() }

    protected fun validTarget(t: String): Boolean {
        val h = Fmt.cleanHost(t)
        val ok = h.isNotBlank() && h.length <= 253 && h.matches(Regex("[A-Za-z0-9.:_%-]+"))
        if (!ok) error.value = "Enter a valid hostname or IP address"
        return ok
    }
}

@HiltViewModel
class PingViewModel @Inject constructor(db: AppDatabase, activity: ActivityLogger, val settings: AppSettings) : DiagViewModel(db, activity) {
    val lines = MutableStateFlow<List<String>>(emptyList())
    val replies = MutableStateFlow<List<PingReply>>(emptyList())
    val stats = MutableStateFlow(PingStats())

    fun start(target: String, count: Int, interval: Double, ipv6: Boolean) {
        if (!validTarget(target) || running.value) return
        error.value = null; savedId.value = null
        lines.value = emptyList(); replies.value = emptyList(); stats.value = PingStats()
        val t = Fmt.cleanHost(target)
        var sent = 0
        job = viewModelScope.launch {
            running.value = true
            val v6 = ipv6 || NetTools.isIpv6Literal(t)
            val started = System.currentTimeMillis()
            try {
                NetTools.ping(t, count, interval, 2, v6).collect { e ->
                    when (e) {
                        is PingEvent.Line -> {
                            lines.value = (lines.value + e.text).takeLast(500)
                            if (e.text.contains("icmp_seq")) sent++
                        }
                        is PingEvent.Reply -> { replies.value = replies.value + e.reply; stats.value = PingStats.from(replies.value, maxOf(sent, replies.value.size)) }
                        is PingEvent.Done -> {}
                    }
                    // account for timeouts using elapsed time when no line is printed
                    val expected = ((System.currentTimeMillis() - started) / (interval * 1000)).toInt().coerceAtMost(count)
                    if (expected > sent) sent = expected
                }
            } catch (_: Exception) {}
            finally {
                val finalSent = maxOf(replies.value.size, minOf(count, maxOf(sent, ((System.currentTimeMillis() - started) / (interval * 1000)).toInt())))
                val st = PingStats.from(replies.value, finalSent)
                stats.value = st
                running.value = false
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    save("PING", t, "${st.received}/${st.sent} replies, ${Fmt.pct(st.lossPct)} loss, avg ${Fmt.ms(st.avgMs)}",
                        json.encodeToString(PingResultJson(st, replies.value, count, interval)), st.received > 0, ActivityType.PING)
                }
            }
        }
    }
}

@HiltViewModel
class TracerouteViewModel @Inject constructor(db: AppDatabase, activity: ActivityLogger) : DiagViewModel(db, activity) {
    val hops = MutableStateFlow<List<Hop>>(emptyList())
    fun start(target: String, maxHops: Int, ipv6: Boolean, resolve: Boolean) {
        if (!validTarget(target) || running.value) return
        error.value = null; savedId.value = null; hops.value = emptyList()
        val t = Fmt.cleanHost(target)
        job = viewModelScope.launch {
            running.value = true
            try { NetTools.traceroute(t, maxHops, ipv6 || NetTools.isIpv6Literal(t), resolve).collect { hops.value = hops.value + it } } catch (_: Exception) {}
            finally {
                running.value = false
                val reached = hops.value.any { it.reached }
                val timeouts = hops.value.count { it.timedOut }
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    save("TRACEROUTE", t, "${hops.value.size} hops, ${if (reached) "destination reached" else "destination not reached"}, $timeouts timeout(s)",
                        json.encodeToString(TraceResultJson(hops.value)), reached, ActivityType.TRACEROUTE)
                }
            }
        }
    }
}

@HiltViewModel
class MtrViewModel @Inject constructor(db: AppDatabase, activity: ActivityLogger) : DiagViewModel(db, activity) {
    val table = MutableStateFlow<List<MtrHop>>(emptyList())
    val rounds = MutableStateFlow(0)
    fun start(target: String, maxRounds: Int, ipv6: Boolean) {
        if (!validTarget(target) || running.value) return
        error.value = null; savedId.value = null; table.value = emptyList(); rounds.value = 0
        val t = Fmt.cleanHost(target)
        job = viewModelScope.launch {
            running.value = true
            var discovering = true
            try {
                NetTools.mtr(t, 30, ipv6 || NetTools.isIpv6Literal(t), 1000, maxRounds).collect {
                    table.value = it
                    if (it.any { h -> h.sent > 0 }) { discovering = false; rounds.value = it.maxOf { h -> h.sent } }
                }
            } catch (_: Exception) {}
            finally {
                running.value = false
                if (!discovering) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    val last = table.value.lastOrNull()
                    save("MTR", t, "${table.value.size} hops, ${rounds.value} rounds, final hop loss ${Fmt.pct(last?.loss ?: 100.0)}, avg ${Fmt.ms(last?.avg)}",
                        json.encodeToString(MtrResultJson(table.value, rounds.value)), (last?.received ?: 0) > 0, ActivityType.MTR)
                }
            }
        }
    }
}

@HiltViewModel
class DnsViewModel @Inject constructor(db: AppDatabase, activity: ActivityLogger, private val settings: AppSettings,
    @ApplicationContext private val ctx: Context) : DiagViewModel(db, activity) {
    val results = MutableStateFlow<List<DnsResponse>>(emptyList())
    fun defaultServer() = settings.value.dnsServer.ifBlank { NetTools.systemDns(ctx).firstOrNull() ?: "1.1.1.1" }
    fun lookup(name: String, types: List<String>, server: String) {
        if (name.isBlank()) { error.value = "Enter a domain name or IP"; return }
        error.value = null
        job = viewModelScope.launch {
            running.value = true
            val srv = server.ifBlank { defaultServer() }
            val out = types.map { DnsClient.query(name.trim(), it, srv) }
            results.value = out
            running.value = false
            val n = out.sumOf { it.answers.size }
            save("DNS", name.trim(), "${types.joinToString("/")} via $srv: $n record(s)", json.encodeToString(out), out.any { it.rcode == "NOERROR" }, ActivityType.DNS)
        }
    }
}

@HiltViewModel
class MiscToolViewModel @Inject constructor(db: AppDatabase, activity: ActivityLogger, @ApplicationContext private val ctx: Context) : DiagViewModel(db, activity) {
    val output = MutableStateFlow<List<Pair<String, String>>>(emptyList())

    private fun run(tool: String, target: String, block: suspend () -> Pair<List<Pair<String, String>>, Boolean>) {
        error.value = null
        job = viewModelScope.launch {
            running.value = true
            try {
                val (rows, ok) = block()
                output.value = rows
                if (tool.isNotEmpty()) save(tool, target, rows.take(3).joinToString(", ") { "${it.first}: ${it.second}" }.take(200),
                    json.encodeToString(rows.map { listOf(it.first, it.second) }), ok, ActivityType.NETWORK_TOOL)
            } catch (e: Exception) { error.value = e.message ?: e.javaClass.simpleName }
            running.value = false
        }
    }

    fun port(host: String, ports: String) {
        if (!validTarget(host)) return
        val list = ports.split(',', ' ').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..65535 }.take(20)
        if (list.isEmpty()) { error.value = "Enter up to 20 ports, comma separated"; return }
        run("PORT", Fmt.cleanHost(host)) {
            val r = list.map { NetTools.tcpConnect(Fmt.cleanHost(host), it, 4000, grabBanner = true) }
            r.map { "TCP ${it.port}" to if (it.open) "OPEN (${it.timeMs} ms)${if (it.banner.isNotBlank()) " — ${it.banner}" else ""}" else "CLOSED/FILTERED — ${it.error ?: ""}" } to r.any { it.open }
        }
    }

    fun http(url: String) {
        if (url.isBlank()) { error.value = "Enter a URL"; return }
        run("HTTP", url) {
            val r = NetTools.http(url.trim())
            if (r.error != null) listOf("Error" to r.error, "Time" to "${r.timeMs} ms") to false
            else (listOf("URL" to r.url, "Status" to "${r.status} ${r.message}", "Time" to "${r.timeMs} ms") +
                listOfNotNull(r.redirect?.let { "Redirect" to it }, r.cipher?.let { "TLS cipher" to it }) +
                r.headers.map { it.key to it.value }) to (r.status in 200..399)
        }
    }

    fun ssl(hostPort: String) {
        val host = hostPort.substringBefore(':').trim().removePrefix("https://").substringBefore('/')
        val port = hostPort.substringAfter(':', "443").substringBefore('/').toIntOrNull() ?: 443
        if (!validTarget(host)) return
        run("SSL", "$host:$port") {
            val r = NetTools.sslCheck(host, port)
            val rows = mutableListOf<Pair<String, String>>()
            if (r.error != null && r.chain.isEmpty()) return@run listOf("Error" to r.error) to false
            rows += "Trusted" to (if (r.trusted) "Yes" else "NO — ${r.trustError}")
            rows += "Hostname match" to (if (r.hostnameMatch) "Yes" else "NO")
            rows += "Protocol" to (r.protocol ?: "?"); rows += "Cipher" to (r.cipher ?: "?")
            rows += "Days until expiry" to (r.daysLeft?.toString() ?: "?")
            r.protocolSupport.forEach { (k, v) -> rows += k to v }
            r.chain.forEachIndexed { i, c ->
                rows += "[$i] Subject" to c.subject; rows += "[$i] Issuer" to c.issuer
                rows += "[$i] Valid" to "${Fmt.date(c.notBefore)} → ${Fmt.date(c.notAfter)}"
                rows += "[$i] Key" to "${c.keyAlg} ${c.keySize}-bit, ${c.sigAlg}"
                if (i == 0) rows += "[0] SANs" to c.sans.joinToString(", ")
                rows += "[$i] SHA-256" to c.sha256
            }
            rows to (r.trusted && r.hostnameMatch && (r.daysLeft ?: -1) > 0)
        }
    }

    fun publicIp() = run("PUBLIC_IP", "public") { val m = NetTools.publicIp(); m.toList() to m.values.any { it != "unavailable" } }

    fun local() = run("", "") {
        val i = NetTools.localInfo(ctx)
        (listOf("Transport" to i.transport, "Interface" to (i.interfaceName ?: "—"), "Addresses" to i.addresses.joinToString("\n"),
            "Gateway" to i.gateway.joinToString(", ").ifBlank { "—" }, "DNS servers" to i.dns.joinToString(", ").ifBlank { "—" }) +
            i.interfaces.map { "Interface" to it }) to true
    }

    fun subnet(input: String) {
        try { output.value = SubnetCalc.calculate(input).rows; error.value = null } catch (e: Exception) { error.value = e.message ?: "Invalid input" }
    }

    fun cidr(start: String, end: String) {
        try { output.value = SubnetCalc.rangeToCidrs(start, end).mapIndexed { i, c -> "Block ${i + 1}" to c }; error.value = null }
        catch (e: Exception) { error.value = e.message ?: "Invalid range" }
    }
}

@HiltViewModel
class DiagnosticDetailViewModel @Inject constructor(private val db: AppDatabase) : ViewModel() {
    val diag = MutableStateFlow<DiagnosticEntity?>(null)
    fun load(id: Long) = viewModelScope.launch { diag.value = db.diagnostics().get(id) }
    fun delete(id: Long, done: () -> Unit) = viewModelScope.launch { db.diagnostics().delete(id); done() }
}
