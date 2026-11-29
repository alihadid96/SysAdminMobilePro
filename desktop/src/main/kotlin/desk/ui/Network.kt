package desk.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sysadminpro.mobile.core.db.ActivityType
import com.sysadminpro.mobile.core.db.DiagnosticEntity
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.network.*
import com.sysadminpro.mobile.feature.reports.MtrResultJson
import com.sysadminpro.mobile.feature.reports.PingResultJson
import com.sysadminpro.mobile.feature.reports.TraceResultJson
import com.sysadminpro.mobile.proto.net.PortProbe
import com.sysadminpro.mobile.proto.net.PortState
import desk.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val json = Json { encodeDefaults = true }

private suspend fun saveDiag(tool: String, target: String, summary: String, resultJson: String, ok: Boolean, type: String) {
    Graph.db.diagnostics().insert(DiagnosticEntity(tool = tool, target = target, summary = summary, resultJson = resultJson, success = ok))
    Graph.activity.log(type, "$tool $target — $summary", status = if (ok) "SUCCESS" else "FAILURE", server = target)
}

private fun validHost(t: String): Boolean {
    val h = Fmt.cleanHost(t)
    return h.isNotBlank() && h.length <= 253 && h.matches(Regex("[A-Za-z0-9.:_%-]+"))
}

private val tools = listOf("Ping", "Traceroute", "MTR", "DNS", "Port test", "HTTP", "SSL/TLS", "IP info", "Subnet", "History")

@Composable
fun NetworkScreen() {
    var tool by remember { mutableStateOf(Nav.networkTool.value?.takeIf { it in tools } ?: tools[0]) }
    val wanted by Nav.networkTool.collectAsState()
    LaunchedEffect(wanted) { wanted?.takeIf { it in tools }?.let { tool = it }; Nav.networkTool.value = null }
    Page("Network tools", "Diagnostics run from this PC; results are saved for reports") {
        ScrollableTabRow(selectedTabIndex = tools.indexOf(tool), edgePadding = 0.dp, containerColor = MaterialTheme.colorScheme.background) {
            tools.forEach { t -> Tab(selected = t == tool, onClick = { tool = t }, text = { Text(t) }) }
        }
        Spacer(Modifier.height(12.dp))
        when (tool) {
            "Ping" -> PingTool()
            "Traceroute" -> TraceTool()
            "MTR" -> MtrTool()
            "DNS" -> DnsTool()
            "Port test" -> PortTool()
            "HTTP" -> HttpTool()
            "SSL/TLS" -> SslTool()
            "IP info" -> IpTool()
            "Subnet" -> SubnetTool()
            else -> DiagHistory()
        }
    }
}

@Composable
private fun TargetBar(target: String, onTarget: (String) -> Unit, running: Boolean, onRun: () -> Unit, onStop: (() -> Unit)? = null, label: String = "Host or IP", extra: @Composable RowScope.() -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Field(target, onTarget, label, Modifier.width(340.dp))
        extra()
        if (running && onStop != null) OutlinedButton(onClick = onStop) { Text("Stop") }
        else Button(enabled = !running && target.isNotBlank(), onClick = onRun) { Text(if (running) "Running…" else "Run") }
    }
}

@Composable
private fun PingTool() {
    val scope = rememberCoroutineScope()
    val s = Graph.settings.value
    var target by remember { mutableStateOf("") }
    var count by remember { mutableStateOf(s.pingCount) }
    var v6 by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(listOf<String>()) }
    var replies by remember { mutableStateOf(listOf<PingReply>()) }
    var stats by remember { mutableStateOf(PingStats()) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    TargetBar(target, { target = it }, running, onRun = {
        if (!validHost(target)) { error = "Enter a valid hostname or IP address"; return@TargetBar }
        error = null; lines = emptyList(); replies = emptyList(); stats = PingStats()
        val t = Fmt.cleanHost(target); val interval = s.pingInterval
        job = scope.launch {
            running = true
            var sent = 0
            try {
                NetTools.ping(t, count, interval, 2, v6 || NetTools.isIpv6Literal(t)).collect { e ->
                    when (e) {
                        is PingEvent.Line -> { lines = (lines + e.text).takeLast(500); if (e.text.contains("icmp_seq") || e.text.contains("seq=")) sent++ }
                        is PingEvent.Reply -> { replies = replies + e.reply; stats = PingStats.from(replies, maxOf(sent, replies.size)) }
                        is PingEvent.Done -> {}
                    }
                }
            } catch (_: Exception) {}
            finally {
                val st = PingStats.from(replies, maxOf(replies.size, minOf(count, maxOf(sent, lines.size))))
                stats = st; running = false
                withContext(NonCancellable) {
                    saveDiag("PING", t, "${st.received}/${st.sent} replies, ${Fmt.pct(st.lossPct)} loss, avg ${Fmt.ms(st.avgMs)}",
                        json.encodeToString(PingResultJson(st, replies, count, interval)), st.received > 0, ActivityType.PING)
                }
            }
        }
    }, onStop = { job?.cancel() }) {
        IntField(count, { count = it.coerceIn(1, 1000) }, "Count", Modifier.width(100.dp))
        FilterChip(v6, { v6 = !v6 }, label = { Text("IPv6") })
    }
    ErrorText(error)
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf("Sent" to "${stats.sent}", "Received" to "${stats.received}", "Loss" to Fmt.pct(stats.lossPct), "Min" to Fmt.ms(stats.minMs),
            "Avg" to Fmt.ms(stats.avgMs), "Max" to Fmt.ms(stats.maxMs), "Jitter" to Fmt.ms(stats.stdDevMs)).forEach { (k, v) ->
            Panel(Modifier.width(120.dp)) { Text(k, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(v, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
    Spacer(Modifier.height(10.dp))
    OutputBox(lines)
}

@Composable
private fun OutputBox(lines: List<String>, modifier: Modifier = Modifier.fillMaxSize()) {
    Panel(modifier) {
        SelectionContainer {
            LazyColumn { items(lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp) } }
        }
    }
}

@Composable
private fun TraceTool() {
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var hops by remember { mutableStateOf(listOf<Hop>()) }
    var resolve by remember { mutableStateOf(true) }
    var job by remember { mutableStateOf<Job?>(null) }
    TargetBar(target, { target = it }, running, onRun = {
        if (!validHost(target)) return@TargetBar
        val t = Fmt.cleanHost(target); hops = emptyList()
        job = scope.launch {
            running = true
            try { NetTools.traceroute(t, 30, NetTools.isIpv6Literal(t), resolve).collect { hops = hops + it } } catch (_: Exception) {}
            finally {
                running = false
                val reached = hops.any { it.reached }
                withContext(NonCancellable) {
                    saveDiag("TRACEROUTE", t, "${hops.size} hops, ${if (reached) "destination reached" else "destination not reached"}, ${hops.count { it.timedOut }} timeout(s)",
                        json.encodeToString(TraceResultJson(hops)), reached, ActivityType.TRACEROUTE)
                }
            }
        }
    }, onStop = { job?.cancel() }) { FilterChip(resolve, { resolve = !resolve }, label = { Text("Resolve names") }) }
    Spacer(Modifier.height(10.dp))
    Table(listOf("#" to 50, "Address" to 200, "Hostname" to 300, "RTT" to 220),
        hops.map { h -> listOf("${h.ttl}", h.ip ?: "*", h.hostname ?: "", if (h.timedOut) "timeout" else h.rttMs.joinToString("  ") { Fmt.ms(it) }) })
}

@Composable
private fun MtrTool() {
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf("") }
    var rounds by remember { mutableStateOf(10) }
    var running by remember { mutableStateOf(false) }
    var table by remember { mutableStateOf(listOf<MtrHop>()) }
    var job by remember { mutableStateOf<Job?>(null) }
    TargetBar(target, { target = it }, running, onRun = {
        if (!validHost(target)) return@TargetBar
        val t = Fmt.cleanHost(target); table = emptyList()
        job = scope.launch {
            running = true
            try { NetTools.mtr(t, 30, NetTools.isIpv6Literal(t), 1000, rounds).collect { table = it } } catch (_: Exception) {}
            finally {
                running = false
                if (table.any { it.sent > 0 }) withContext(NonCancellable) {
                    val last = table.lastOrNull(); val r = table.maxOf { it.sent }
                    saveDiag("MTR", t, "${table.size} hops, $r rounds, final hop loss ${Fmt.pct(last?.loss ?: 100.0)}, avg ${Fmt.ms(last?.avg)}",
                        json.encodeToString(MtrResultJson(table, r)), (last?.received ?: 0) > 0, ActivityType.MTR)
                }
            }
        }
    }, onStop = { job?.cancel() }) { IntField(rounds, { rounds = it.coerceIn(1, 1000) }, "Rounds", Modifier.width(100.dp)) }
    Spacer(Modifier.height(10.dp))
    Table(listOf("#" to 40, "Host" to 320, "Loss" to 80, "Sent" to 60, "Last" to 90, "Avg" to 90, "Best" to 90, "Worst" to 90),
        table.map { h -> listOf("${h.ttl}", listOfNotNull(h.hostname, h.ip).distinct().joinToString(" ").ifBlank { "???" }, Fmt.pct(h.loss), "${h.sent}",
            Fmt.ms(h.last), Fmt.ms(h.avg), Fmt.ms(h.best), Fmt.ms(h.worst)) })
}

@Composable
private fun Table(cols: List<Pair<String, Int>>, rows: List<List<String>>, modifier: Modifier = Modifier.fillMaxSize()) {
    Panel(modifier) {
        Row { cols.forEach { (h, w) -> Text(h, Modifier.width(w.dp), fontWeight = FontWeight.SemiBold, fontSize = 13.sp) } }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        SelectionContainer {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(rows) { r -> Row { r.forEachIndexed { i, v -> Text(v, Modifier.width((cols.getOrNull(i)?.second ?: 100).dp), fontSize = 13.sp, fontFamily = FontFamily.Monospace) } } }
            }
        }
    }
}

@Composable
private fun DnsTool() {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var types by remember { mutableStateOf(setOf("A", "AAAA")) }
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf(listOf<DnsResponse>()) }
    val all = listOf("A", "AAAA", "CNAME", "MX", "NS", "TXT", "SOA", "PTR", "SRV", "CAA", "DS", "DNSKEY")
    val defaultServer = remember { Graph.settings.value.dnsServer.ifBlank { runCatching { NetTools.systemDns(Graph.context).firstOrNull() }.getOrNull() ?: "1.1.1.1" } }
    TargetBar(name, { name = it }, running, label = "Domain or IP", onRun = {
        scope.launch {
            running = true
            val srv = server.ifBlank { defaultServer }
            val out = types.toList().map { DnsClient.query(name.trim(), it, srv) }
            results = out; running = false
            saveDiag("DNS", name.trim(), "${types.joinToString("/")} via $srv: ${out.sumOf { it.answers.size }} record(s)", json.encodeToString(out), out.any { it.rcode == "NOERROR" }, ActivityType.DNS)
        }
    }) { Field(server, { server = it }, "Server (default $defaultServer)", Modifier.width(240.dp)) }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        all.forEach { t -> FilterChip(t in types, { types = if (t in types) types - t else types + t }, label = { Text(t, softWrap = false) }) }
    }
    Spacer(Modifier.height(10.dp))
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        results.forEach { r ->
            Panel(Modifier.fillMaxWidth(), title = "${r.type} — ${r.rcode}${if (r.authenticated) " · DNSSEC validated" else ""} · ${r.timeMs} ms · ${r.server}") {
                if (r.error != null) ErrorText(r.error)
                if (r.answers.isEmpty() && r.error == null) Text("No records", color = MaterialTheme.colorScheme.onSurfaceVariant)
                KV(r.answers.map { "${it.type}  ttl ${it.ttl}" to it.data }, keyWidth = 140, mono = true)
                if (r.authority.isNotEmpty()) { Spacer(Modifier.height(6.dp)); Text("Authority", fontSize = 12.sp); KV(r.authority.map { it.type to it.data }, 140, true) }
            }
        }
    }
}

@Composable
private fun PortTool() {
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var spec by remember { mutableStateOf("22,80,443,3389") }
    var udp by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf(listOf<List<String>>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    TargetBar(host, { host = it }, running, onRun = {
        if (!validHost(host)) { error = "Enter a valid hostname or IP"; return@TargetBar }
        val ports = try { PortProbe.parsePorts(spec) } catch (e: Exception) { error = e.message; return@TargetBar }
        error = null; rows = emptyList()
        job = scope.launch {
            running = true
            val h = Fmt.cleanHost(host)
            try {
                val addr = withContext(Dispatchers.IO) { PortProbe.resolve(h) }
                val sem = Semaphore(32)
                val res = coroutineScope {
                    ports.map { p -> async(Dispatchers.IO) { sem.withPermit { if (udp) PortProbe.udp(h, addr, p, 1500) else PortProbe.tcp(h, addr, p, 2500) } } }.awaitAll()
                }.sortedBy { it.port }
                rows = res.map { r -> listOf("${r.protocol} ${r.port}", r.state.label, r.timeMs?.let { "$it ms" } ?: "—", r.service, r.detail) }
                val open = res.count { it.state == PortState.OPEN }
                saveDiag("PORT", h, "$open of ${res.size} ${if (udp) "UDP" else "TCP"} port(s) open",
                    json.encodeToString(res.map { listOf("${it.protocol} ${it.port}", it.state.label, it.service, it.detail) }), open > 0, ActivityType.NETWORK_TOOL)
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            running = false
        }
    }, onStop = { job?.cancel(); running = false }) {
        Field(spec, { spec = it }, "Ports (22,80,8000-8100)", Modifier.width(260.dp))
        FilterChip(udp, { udp = !udp }, label = { Text("UDP") })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
        PortProbe.presets.forEach { (k, v) -> AssistChip(onClick = { spec = v.joinToString(","); udp = k.startsWith("UDP") }, label = { Text(k) }) }
    }
    ErrorText(error)
    Text("Only test hosts you are authorised to test.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    Table(listOf("Port" to 100, "State" to 120, "Time" to 90, "Service" to 140, "Detail" to 480), rows)
}

@Composable
private fun KvTool(label: String, placeholder: String, initial: String = "", run: suspend (String) -> Pair<List<Pair<String, String>>, Boolean>, tool: String) {
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(initial) }
    var running by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var error by remember { mutableStateOf<String?>(null) }
    TargetBar(target, { target = it }, running, label = label, onRun = {
        scope.launch {
            running = true; error = null
            try {
                val (r, ok) = run(target.trim())
                rows = r
                if (tool.isNotEmpty()) saveDiag(tool, target.trim(), r.take(3).joinToString(", ") { "${it.first}: ${it.second}" }.take(200),
                    json.encodeToString(r.map { listOf(it.first, it.second) }), ok, ActivityType.NETWORK_TOOL)
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
            running = false
        }
    })
    Text(placeholder, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    ErrorText(error)
    Spacer(Modifier.height(8.dp))
    Panel(Modifier.fillMaxWidth().weightless()) { Column(Modifier.verticalScroll(rememberScrollState())) { KV(rows, 220) } }
}

private fun Modifier.weightless() = this

@Composable
private fun HttpTool() = KvTool("URL", "Fetches the URL and shows status, timing, TLS cipher and response headers.", "https://", run = { url ->
    val r = NetTools.http(url)
    if (r.error != null) listOf("Error" to r.error, "Time" to "${r.timeMs} ms") to false
    else (listOf("URL" to r.url, "Status" to "${r.status} ${r.message}", "Time" to "${r.timeMs} ms") +
        listOfNotNull(r.redirect?.let { "Redirect" to it }, r.cipher?.let { "TLS cipher" to it }) + r.headers.map { it.key to it.value }) to (r.status in 200..399)
}, tool = "HTTP")

@Composable
private fun SslTool() = KvTool("host[:port]", "Certificate chain, trust, hostname match, expiry and supported TLS versions.", run = { hp ->
    val host = hp.substringBefore(':').removePrefix("https://").substringBefore('/')
    val port = hp.substringAfter(':', "443").substringBefore('/').toIntOrNull() ?: 443
    val r = NetTools.sslCheck(host, port)
    val rows = mutableListOf<Pair<String, String>>()
    if (r.error != null && r.chain.isEmpty()) return@KvTool listOf("Error" to r.error) to false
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
}, tool = "SSL")

@Composable
private fun IpTool() {
    val scope = rememberCoroutineScope()
    var local by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var public by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        local = withContext(Dispatchers.IO) {
            val i = NetTools.localInfo(Graph.context)
            listOf("Connection" to i.transport, "Interface" to (i.interfaceName ?: "—"), "Addresses" to i.addresses.joinToString("\n"),
                "Gateway" to i.gateway.joinToString(", ").ifBlank { "—" }, "DNS servers" to i.dns.joinToString(", ").ifBlank { "—" }) +
                i.interfaces.map { "Interface" to it }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(Modifier.weight(1f), title = "This PC") { KV(local, 160) }
        Panel(Modifier.weight(1f), title = "Public IP", trailing = {
            Button(enabled = !busy, onClick = {
                scope.launch {
                    busy = true
                    val m = NetTools.publicIp(); public = m.toList(); busy = false
                    saveDiag("PUBLIC_IP", "public", m.toList().take(3).joinToString(", ") { "${it.first}: ${it.second}" }, json.encodeToString(m), m.values.any { it != "unavailable" }, ActivityType.NETWORK_TOOL)
                }
            }) { Text(if (busy) "Looking up…" else "Look up") }
        }) { if (public.isEmpty()) Text("Queries public IP services over HTTPS.", color = MaterialTheme.colorScheme.onSurfaceVariant) else KV(public, 160) }
    }
}

@Composable
private fun SubnetTool() {
    var input by remember { mutableStateOf("192.168.1.0/24") }
    var start by remember { mutableStateOf("") }
    var end by remember { mutableStateOf("") }
    val rows = remember(input) { runCatching { SubnetCalc.calculate(input).rows }.getOrElse { listOf("Error" to (it.message ?: "Invalid input")) } }
    val cidrs = remember(start, end) { if (start.isBlank() || end.isBlank()) emptyList() else runCatching { SubnetCalc.rangeToCidrs(start, end).mapIndexed { i, c -> "Block ${i + 1}" to c } }.getOrElse { listOf("Error" to (it.message ?: "Invalid range")) } }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(Modifier.weight(1f), title = "Subnet calculator (IPv4 / IPv6)") {
            Field(input, { input = it }, "Address/prefix or address + mask", Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp)); KV(rows, 180, true)
        }
        Panel(Modifier.weight(1f), title = "Range → CIDR blocks") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(start, { start = it }, "First address", Modifier.weight(1f)); Field(end, { end = it }, "Last address", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp)); KV(cidrs, 120, true)
        }
    }
}

@Composable
private fun DiagHistory() {
    val scope = rememberCoroutineScope()
    val list by Graph.db.diagnostics().observeRecent(300).collectAsState(emptyList())
    if (list.isEmpty()) Empty("No saved diagnostics yet.")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(list, key = { it.id }) { d ->
            Panel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Dot(if (d.success) C.ok else C.bad)
                    Badge(d.tool, C.primary)
                    Column(Modifier.weight(1f)) {
                        Text(d.target, fontWeight = FontWeight.Medium)
                        Text(d.summary, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(Fmt.dateTime(d.createdAt), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { scope.launch { Graph.db.diagnostics().delete(d.id) } }) { Text("Delete") }
                }
            }
        }
    }
}
