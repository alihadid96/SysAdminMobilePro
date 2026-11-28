package com.sysadminpro.mobile.feature.network

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Http
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadminpro.mobile.core.util.Fmt
import com.sysadminpro.mobile.feature.reports.ReportKind
import com.sysadminpro.mobile.ui.components.AppTopBar
import com.sysadminpro.mobile.ui.components.ErrorText
import com.sysadminpro.mobile.ui.components.Field
import com.sysadminpro.mobile.ui.components.KeyValue
import com.sysadminpro.mobile.ui.components.ScrollColumn
import com.sysadminpro.mobile.ui.components.SectionCard
import com.sysadminpro.mobile.ui.components.SwitchRow
import com.sysadminpro.mobile.ui.nav.LocalNav
import com.sysadminpro.mobile.ui.nav.Routes
import com.sysadminpro.mobile.ui.theme.Mono
import com.sysadminpro.mobile.ui.theme.Offline
import com.sysadminpro.mobile.ui.theme.Online
import com.sysadminpro.mobile.ui.theme.Medium

private data class ToolItem(val title: String, val desc: String, val icon: ImageVector, val route: String)

@Composable
fun ToolsScreen() {
    val nav = LocalNav.current
    val tools = listOf(
        ToolItem("Ping", "IPv4/IPv6 latency & packet loss", Icons.Filled.NetworkPing, Routes.tool("tool/ping")),
        ToolItem("Traceroute", "Hop discovery with RTT per hop", Icons.Filled.Route, Routes.tool("tool/traceroute")),
        ToolItem("MTR", "Continuous hop-by-hop monitoring", Icons.Filled.Timeline, Routes.tool("tool/mtr")),
        ToolItem("DNS lookup", "A, AAAA, MX, TXT, CNAME, NS, PTR, CAA", Icons.Filled.Dns, Routes.tool("tool/dns")),
        ToolItem("Port test", "TCP & UDP, single ports, ranges and presets", Icons.Filled.Lan, Routes.tool("tool/ports")),
        ToolItem("HTTP/HTTPS test", "Status, timing and headers", Icons.Filled.Http, Routes.misc("http")),
        ToolItem("SSL certificate", "Chain, expiry, SANs, TLS versions", Icons.Filled.Lock, Routes.misc("ssl")),
        ToolItem("Public IP", "Your external IPv4 / IPv6", Icons.Filled.Public, Routes.misc("publicip")),
        ToolItem("Local network", "Interfaces, gateway, DNS", Icons.Filled.PhoneAndroid, Routes.misc("local")),
        ToolItem("Subnet calculator", "IPv4/IPv6 network, mask, hosts", Icons.Filled.Calculate, Routes.misc("subnet")),
        ToolItem("CIDR calculator", "IP range → CIDR blocks", Icons.Filled.Language, Routes.misc("cidr")),
    )
    Column {
        AppTopBar("Network tools", "Diagnostics run from this device")
        ScrollColumn {
            tools.forEach { t ->
                Card(Modifier.fillMaxWidth().clickable { nav.navigate(t.route) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(t.icon, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(14.dp))
                        Column { Text(t.title, style = MaterialTheme.typography.titleMedium); Text(t.desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            Text("Run diagnostics only against infrastructure you are authorized to test. Ping counts and intervals are capped for safety.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
private fun SavedBar(savedId: Long?, kind: String) {
    val nav = LocalNav.current
    if (savedId != null) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Result saved to history", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { nav.navigate(Routes.report(kind, diagId = savedId)) }) { Icon(Icons.AutoMirrored.Filled.Article, null); Spacer(Modifier.width(6.dp)); Text("Export PDF/CSV") }
    }
}

@Composable
private fun StartStop(running: Boolean, onStart: () -> Unit, onStop: () -> Unit) {
    if (running) Button(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop") }
    else Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Start") }
}

@Composable
fun PingScreen(initialTarget: String, folderId: Long, connId: Long, vm: PingViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    LaunchedEffect(Unit) { vm.bind(folderId, connId) }
    val s = vm.settings.value
    var target by remember { mutableStateOf(initialTarget) }
    var count by remember { mutableStateOf(s.pingCount.toString()) }
    var interval by remember { mutableStateOf(s.pingInterval.toString()) }
    var v6 by remember { mutableStateOf(false) }
    val running by vm.running.collectAsStateWithLifecycle()
    val stats by vm.stats.collectAsStateWithLifecycle()
    val replies by vm.replies.collectAsStateWithLifecycle()
    val lines by vm.lines.collectAsStateWithLifecycle()
    val saved by vm.savedId.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    Column {
        AppTopBar("Ping", onBack = { nav.popBackStack() })
        ScrollColumn {
            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(target, { target = it }, "Host or IP (IPv4/IPv6)", keyboard = KeyboardType.Uri)
                    Row {
                        Field(count, { count = it.filter { c -> c.isDigit() } }, "Count (max ${Limits.MAX_PING_COUNT})", Modifier.weight(1f), keyboard = KeyboardType.Number)
                        Spacer(Modifier.width(8.dp))
                        Field(interval, { interval = it }, "Interval s (min 0.2)", Modifier.weight(1f), keyboard = KeyboardType.Decimal)
                    }
                    SwitchRow("Force IPv6", null, v6) { v6 = it }
                    ErrorText(err)
                    StartStop(running, { vm.start(target, count.toIntOrNull() ?: 10, interval.toDoubleOrNull() ?: 1.0, v6) }, { vm.stop() })
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            SectionCard("Statistics") {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Stat("Sent", "${stats.sent}"); Stat("Received", "${stats.received}"); Stat("Loss", Fmt.pct(stats.lossPct))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Stat("Min", Fmt.ms(stats.minMs)); Stat("Avg", Fmt.ms(stats.avgMs)); Stat("Max", Fmt.ms(stats.maxMs))
                }
                if (replies.size > 1) { Spacer(Modifier.height(12.dp)); LatencyChart(replies.mapNotNull { it.timeMs }) }
            }
            SavedBar(saved, ReportKind.PING)
            SectionCard("Live output") {
                SelectionContainer { Column { lines.takeLast(60).forEach { Text(it, style = Mono) } } }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun LatencyChart(values: List<Double>) {
    val color = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        if (values.size < 2) return@Canvas
        val max = (values.maxOrNull() ?: 1.0).coerceAtLeast(1.0) * 1.15
        for (i in 0..3) { val y = size.height * i / 3; drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f) }
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / (values.size - 1)
            val y = size.height - (v / max * size.height).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 3f))
    }
}

@Composable
fun TracerouteScreen(initialTarget: String, folderId: Long, connId: Long, vm: TracerouteViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    LaunchedEffect(Unit) { vm.bind(folderId, connId) }
    var target by remember { mutableStateOf(initialTarget) }
    var maxHops by remember { mutableStateOf("30") }
    var v6 by remember { mutableStateOf(false) }
    var resolve by remember { mutableStateOf(true) }
    val running by vm.running.collectAsStateWithLifecycle()
    val hops by vm.hops.collectAsStateWithLifecycle()
    val saved by vm.savedId.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    Column {
        AppTopBar("Traceroute", onBack = { nav.popBackStack() })
        ScrollColumn {
            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(target, { target = it }, "Destination host or IP", keyboard = KeyboardType.Uri)
                    Field(maxHops, { maxHops = it.filter { c -> c.isDigit() } }, "Max hops (≤ ${Limits.MAX_HOPS})", keyboard = KeyboardType.Number)
                    SwitchRow("Force IPv6", null, v6) { v6 = it }
                    SwitchRow("Resolve hostnames", null, resolve) { resolve = it }
                    ErrorText(err)
                    StartStop(running, { vm.start(target, maxHops.toIntOrNull() ?: 30, v6, resolve) }, { vm.stop() })
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            SavedBar(saved, ReportKind.TRACEROUTE)
            if (hops.isNotEmpty()) SectionCard("Route") { RouteView(hops) }
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
fun RouteView(hops: List<Hop>) {
    val line = MaterialTheme.colorScheme.outline
    hops.forEachIndexed { i, h ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(28.dp).height(48.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    if (i > 0) drawLine(line, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height / 2), 3f)
                    if (i < hops.size - 1) drawLine(line, Offset(size.width / 2, size.height / 2), Offset(size.width / 2, size.height), 3f)
                }
                Box(Modifier.size(14.dp)) {
                    Canvas(Modifier.fillMaxSize()) { drawCircle(when { h.timedOut -> Offline; h.reached -> Online; else -> Color(0xFF22D3EE) }) }
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("${h.ttl}. ${h.ip ?: "* * *  (no reply)"}", style = Mono)
                if (h.hostname != null) Text(h.hostname, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(h.avg?.let { Fmt.ms(it) } ?: if (h.timedOut) "timeout" else "—", style = Mono,
                color = when { h.avg == null -> MaterialTheme.colorScheme.onSurfaceVariant; h.avg!! > 150 -> Offline; h.avg!! > 60 -> Medium; else -> Online })
        }
    }
}

@Composable
fun MtrScreen(initialTarget: String, folderId: Long, connId: Long, vm: MtrViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    LaunchedEffect(Unit) { vm.bind(folderId, connId) }
    var target by remember { mutableStateOf(initialTarget) }
    var rounds by remember { mutableStateOf("60") }
    var v6 by remember { mutableStateOf(false) }
    val running by vm.running.collectAsStateWithLifecycle()
    val table by vm.table.collectAsStateWithLifecycle()
    val r by vm.rounds.collectAsStateWithLifecycle()
    val saved by vm.savedId.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    Column {
        AppTopBar("MTR", if (running) "Round $r" else null, onBack = { nav.popBackStack() })
        ScrollColumn {
            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(target, { target = it }, "Destination host or IP", keyboard = KeyboardType.Uri)
                    Field(rounds, { rounds = it.filter { c -> c.isDigit() } }, "Rounds (1 per second, max ${Limits.MAX_MTR_ROUNDS})", keyboard = KeyboardType.Number)
                    SwitchRow("Force IPv6", null, v6) { v6 = it }
                    ErrorText(err)
                    StartStop(running, { vm.start(target, rounds.toIntOrNull() ?: 60, v6) }, { vm.stop() })
                }
            }
            SavedBar(saved, ReportKind.MTR)
            if (table.isNotEmpty()) SectionCard("Hops") {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Column {
                        MtrRow(listOf("#", "Host", "Loss%", "Snt", "Last", "Avg", "Best", "Wrst"), header = true)
                        table.forEach { h ->
                            MtrRow(listOf("${h.ttl}", (h.hostname ?: h.ip ?: "???").take(28), "%.1f".format(h.loss), "${h.sent}",
                                h.last?.let { "%.1f".format(it) } ?: "", h.avg?.let { "%.1f".format(it) } ?: "",
                                h.best?.let { "%.1f".format(it) } ?: "", h.worst?.let { "%.1f".format(it) } ?: ""), lossColor = h.loss)
                        }
                    }
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
private fun MtrRow(cells: List<String>, header: Boolean = false, lossColor: Double = 0.0) {
    val widths = listOf(28, 190, 56, 44, 56, 56, 56, 56)
    Row(Modifier.padding(vertical = 3.dp)) {
        cells.forEachIndexed { i, c ->
            Text(c, Modifier.width(widths[i].dp), style = Mono, maxLines = 1,
                color = when { header -> MaterialTheme.colorScheme.primary; i == 2 && lossColor > 20 -> Offline; i == 2 && lossColor > 0 -> Medium; else -> MaterialTheme.colorScheme.onSurface })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DnsScreen(initialTarget: String, folderId: Long, vm: DnsViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    LaunchedEffect(Unit) { vm.bind(folderId, 0) }
    var name by remember { mutableStateOf(initialTarget) }
    var server by remember { mutableStateOf("") }
    var types by remember { mutableStateOf(setOf("A", "AAAA")) }
    val results by vm.results.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    Column {
        AppTopBar("DNS tools", onBack = { nav.popBackStack() })
        ScrollColumn {
            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field(name, { name = it }, "Domain, or IP for reverse (PTR)", keyboard = KeyboardType.Uri)
                    Field(server, { server = it }, "DNS server (blank = ${vm.defaultServer()})", keyboard = KeyboardType.Uri)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("A", "AAAA", "MX", "TXT", "CNAME", "NS", "SOA", "PTR", "CAA", "SRV", "DNSKEY").forEach { t ->
                            FilterChip(t in types, { types = if (t in types) types - t else types + t }, { Text(t) })
                        }
                    }
                    ErrorText(err)
                    Button(onClick = { vm.lookup(name, types.toList().ifEmpty { listOf("A") }, server) }, enabled = !running, modifier = Modifier.fillMaxWidth()) { Text("Lookup") }
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            results.forEach { r ->
                SectionCard("${r.type} · ${r.query}") {
                    Text("${r.rcode} · ${r.server} · ${r.timeMs} ms${if (r.authenticated) " · DNSSEC validated" else ""}${if (r.truncated) " · TCP" else ""}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ErrorText(r.error)
                    if (r.answers.isEmpty() && r.error == null) Text("No records", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Column { r.answers.forEach { a -> Text("${a.type}  ${a.data}   (ttl ${a.ttl})", style = Mono) } } }
                }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
fun MiscToolScreen(kind: String, initialTarget: String, vm: MiscToolViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    var a by remember { mutableStateOf(initialTarget) }
    var b by remember { mutableStateOf("") }
    val out by vm.output.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val err by vm.error.collectAsStateWithLifecycle()
    val title = when (kind) { "port" -> "Port connectivity"; "http" -> "HTTP/HTTPS test"; "ssl" -> "SSL certificate checker"; "publicip" -> "Public IP"
        "local" -> "Local network"; "subnet" -> "Subnet calculator"; "cidr" -> "CIDR calculator"; else -> "Tool" }
    LaunchedEffect(kind) { if (kind == "local") vm.local(); if (kind == "publicip") vm.publicIp() }
    Column {
        AppTopBar(title, onBack = { nav.popBackStack() })
        ScrollColumn {
            if (kind !in listOf("publicip", "local")) SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (kind) {
                        "port" -> { Field(a, { a = it }, "Host", keyboard = KeyboardType.Uri); Field(b, { b = it }, "Ports, e.g. 22, 443, 3389", keyboard = KeyboardType.Number) }
                        "http" -> Field(a, { a = it }, "URL (https://…)", keyboard = KeyboardType.Uri)
                        "ssl" -> Field(a, { a = it }, "host[:port]", keyboard = KeyboardType.Uri)
                        "subnet" -> Field(a, { a = it }, "e.g. 10.20.30.40/22, 192.168.1.10/255.255.255.0 or 2001:db8::/48")
                        "cidr" -> { Field(a, { a = it }, "Start IPv4"); Field(b, { b = it }, "End IPv4") }
                        else -> {}
                    }
                    ErrorText(err)
                    Button(enabled = !running, modifier = Modifier.fillMaxWidth(), onClick = {
                        when (kind) { "port" -> vm.port(a, b); "http" -> vm.http(a); "ssl" -> vm.ssl(a); "subnet" -> vm.subnet(a); "cidr" -> vm.cidr(a, b); else -> {} }
                    }) { Text(if (kind in listOf("subnet", "cidr")) "Calculate" else "Run") }
                    if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else {
                ErrorText(err)
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = { if (kind == "local") vm.local() else vm.publicIp() }) { Text("Refresh") }
            }
            if (out.isNotEmpty()) SectionCard("Result") { SelectionContainer { Column { out.forEach { (k, v) -> KeyValue(k, v, mono = true) } } } }
            Spacer(Modifier.height(60.dp))
        }
    }
}

@Composable
fun DiagnosticDetailScreen(id: Long, vm: DiagnosticDetailViewModel = hiltViewModel()) {
    val nav = LocalNav.current
    LaunchedEffect(id) { vm.load(id) }
    val d by vm.diag.collectAsStateWithLifecycle()
    val json = remember { kotlinx.serialization.json.Json { ignoreUnknownKeys = true } }
    Column {
        AppTopBar(d?.let { "${it.tool} · ${it.target}" } ?: "Diagnostic", d?.let { Fmt.dateTime(it.createdAt) }, onBack = { nav.popBackStack() }) {
            IconButton(onClick = { vm.delete(id) { nav.popBackStack() } }) { Icon(Icons.Filled.Delete, "Delete") }
        }
        val diag = d ?: return@Column
        ScrollColumn {
            SectionCard("Summary") { Text(diag.summary) }
            val kind = when (diag.tool) { "PING" -> ReportKind.PING; "TRACEROUTE" -> ReportKind.TRACEROUTE; "MTR" -> ReportKind.MTR; "PORT" -> ReportKind.PORTS; else -> null }
            if (kind != null) OutlinedButton(onClick = { nav.navigate(Routes.report(kind, diagId = diag.id)) }) { Text("Export report") }
            when (diag.tool) {
                "PING" -> runCatching { json.decodeFromString(com.sysadminpro.mobile.feature.reports.PingResultJson.serializer(), diag.resultJson) }.getOrNull()?.let { p ->
                    SectionCard("Latency") { LatencyChart(p.replies.mapNotNull { it.timeMs }) }
                    SectionCard("Replies") { p.replies.forEach { Text("seq=${it.seq} time=${it.timeMs} ms ttl=${it.ttl}", style = Mono) } }
                }
                "TRACEROUTE" -> runCatching { json.decodeFromString(com.sysadminpro.mobile.feature.reports.TraceResultJson.serializer(), diag.resultJson) }.getOrNull()?.let { t ->
                    SectionCard("Route") { RouteView(t.hops) }
                }
                "MTR" -> runCatching { json.decodeFromString(com.sysadminpro.mobile.feature.reports.MtrResultJson.serializer(), diag.resultJson) }.getOrNull()?.let { m ->
                    SectionCard("Hops") { m.hops.forEach { h -> Text("${h.ttl}. ${h.hostname ?: h.ip ?: "???"}  loss ${"%.1f".format(h.loss)}%  avg ${Fmt.ms(h.avg)}", style = Mono) } }
                }
                else -> SectionCard("Raw result") { SelectionContainer { Text(diag.resultJson.take(20000), style = Mono) } }
            }
            Spacer(Modifier.height(60.dp))
        }
    }
}
