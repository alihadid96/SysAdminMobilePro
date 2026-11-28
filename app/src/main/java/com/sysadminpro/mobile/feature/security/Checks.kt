package com.sysadminpro.mobile.feature.security

import com.sysadminpro.mobile.core.db.Severity
import com.sysadminpro.mobile.feature.network.DnsClient
import com.sysadminpro.mobile.feature.network.NetTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

@Serializable
data class CheckResult(
    val category: String,
    val title: String,
    val passed: Boolean,
    val severity: String,
    val detail: String,
    val recommendation: String = "",
)

object AssessmentTypes {
    const val SERVER = "Server configuration (SSH)"
    const val SSH_CONFIG = "SSH configuration review"
    const val FIREWALL = "Firewall configuration review"
    const val AUTH = "Authentication policy review"
    const val PATCH = "Patch status review"
    const val RDP = "RDP security review"
    const val TLS = "TLS/SSL security check"
    const val HEADERS = "Security headers analysis"
    const val DNS = "DNS security check"
    const val PORTS = "Port & service audit"
    val REMOTE = listOf(SERVER, SSH_CONFIG, FIREWALL, AUTH, PATCH)
    val NETWORK = listOf(RDP, TLS, HEADERS, DNS)
}

fun scoreOf(results: List<CheckResult>): Int {
    var score = 100
    results.filter { !it.passed }.forEach {
        score -= when (it.severity) { Severity.CRITICAL -> 25; Severity.HIGH -> 15; Severity.MEDIUM -> 8; Severity.LOW -> 3; else -> 0 }
    }
    return score.coerceIn(0, 100)
}

private fun pass(cat: String, title: String, detail: String) = CheckResult(cat, title, true, Severity.INFO, detail)
private fun fail(cat: String, title: String, sev: String, detail: String, rec: String) = CheckResult(cat, title, false, sev, detail, rec)

/** Analysers for command output collected over an authenticated SSH session (Linux hosts). */
object LinuxAnalyzers {

    val SSHD_CMD = "(sudo -n sshd -T 2>/dev/null || sshd -T 2>/dev/null || cat /etc/ssh/sshd_config /etc/ssh/sshd_config.d/*.conf 2>/dev/null)"
    val FIREWALL_CMD = "echo '##UFW'; (sudo -n ufw status 2>/dev/null || ufw status 2>/dev/null); echo '##FIREWALLD'; firewall-cmd --state 2>/dev/null; " +
        "echo '##NFT'; (sudo -n nft list ruleset 2>/dev/null | head -n 80); echo '##IPT'; (sudo -n iptables -S 2>/dev/null | head -n 80)"
    val AUTH_CMD = "echo '##LOGINDEFS'; grep -E '^(PASS_MAX_DAYS|PASS_MIN_DAYS|PASS_MIN_LEN|PASS_WARN_AGE|ENCRYPT_METHOD)' /etc/login.defs 2>/dev/null; " +
        "echo '##PWQ'; grep -vE '^\\s*(#|$)' /etc/security/pwquality.conf 2>/dev/null; echo '##UID0'; awk -F: '(\$3==0){print \$1}' /etc/passwd; " +
        "echo '##EMPTY'; (sudo -n awk -F: '(\$2==\"\"){print \$1}' /etc/shadow 2>/dev/null); echo '##FAILLOCK'; grep -lE 'pam_(faillock|tally2)' /etc/pam.d/* 2>/dev/null | head -n 3; " +
        "echo '##SUDO_NOPASSWD'; (sudo -n grep -rhE 'NOPASSWD' /etc/sudoers /etc/sudoers.d 2>/dev/null | grep -v '^#' | head -n 5)"
    val PATCH_CMD = "echo '##OS'; . /etc/os-release 2>/dev/null; echo \"\$PRETTY_NAME\"; uname -r; echo '##APT'; " +
        "(command -v apt >/dev/null && apt list --upgradable 2>/dev/null | grep -c upgradable); echo '##APTSEC'; " +
        "(command -v apt >/dev/null && apt list --upgradable 2>/dev/null | grep -ci security); echo '##DNF'; " +
        "(command -v dnf >/dev/null && dnf -q check-update 2>/dev/null | grep -cE '^[a-zA-Z0-9]'); echo '##DNFSEC'; " +
        "(command -v dnf >/dev/null && dnf -q updateinfo list --security 2>/dev/null | wc -l); echo '##REBOOT'; " +
        "([ -f /var/run/reboot-required ] && echo yes || echo no); echo '##AUTO'; " +
        "(systemctl is-enabled unattended-upgrades 2>/dev/null || systemctl is-enabled dnf-automatic.timer 2>/dev/null || echo none)"
    val SERVER_CMD = "echo '##LISTEN'; (ss -tulnH 2>/dev/null || netstat -tuln 2>/dev/null) | head -n 60; echo '##SELINUX'; getenforce 2>/dev/null; " +
        "echo '##APPARMOR'; (aa-enabled 2>/dev/null || cat /sys/module/apparmor/parameters/enabled 2>/dev/null); echo '##FAIL2BAN'; " +
        "(systemctl is-active fail2ban 2>/dev/null || echo inactive); echo '##TIMESYNC'; (timedatectl show -p NTPSynchronized --value 2>/dev/null || echo unknown); " +
        "echo '##WORLDWRITABLE'; (find /etc -xdev -type f -perm -0002 2>/dev/null | head -n 10); echo '##TELNET'; (command -v telnetd in.telnetd 2>/dev/null); " +
        "echo '##UPTIME'; uptime -p 2>/dev/null"

    fun sections(out: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        var key = ""
        val sb = StringBuilder()
        out.lines().forEach { line ->
            if (line.startsWith("##")) { if (key.isNotEmpty()) map[key] = sb.toString().trim(); key = line.removePrefix("##").trim(); sb.setLength(0) }
            else sb.append(line).append('\n')
        }
        if (key.isNotEmpty()) map[key] = sb.toString().trim()
        return map
    }

    fun sshd(output: String): List<CheckResult> {
        val c = AssessmentTypes.SSH_CONFIG
        if (output.isBlank()) return listOf(fail(c, "sshd configuration readable", Severity.LOW, "Could not read sshd configuration (requires sudo -n or readable sshd_config).", "Grant read access or run the review with an account allowed to run 'sshd -T'."))
        val cfg = output.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { l -> l.split(Regex("\\s+"), 2).takeIf { it.size == 2 }?.let { it[0].lowercase() to it[1].trim() } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.first() }
        val r = mutableListOf<CheckResult>()
        val root = cfg["permitrootlogin"]?.lowercase() ?: "prohibit-password"
        r += if (root == "yes") fail(c, "Root login", Severity.HIGH, "PermitRootLogin $root", "Set 'PermitRootLogin no' (or prohibit-password) and use sudo.")
        else pass(c, "Root login", "PermitRootLogin $root")
        val pwAuth = cfg["passwordauthentication"]?.lowercase() ?: "yes"
        r += if (pwAuth == "yes") fail(c, "Password authentication", Severity.MEDIUM, "PasswordAuthentication yes", "Prefer key-based authentication: 'PasswordAuthentication no'.")
        else pass(c, "Password authentication", "PasswordAuthentication $pwAuth")
        r += if (cfg["permitemptypasswords"]?.lowercase() == "yes") fail(c, "Empty passwords", Severity.CRITICAL, "PermitEmptyPasswords yes", "Set 'PermitEmptyPasswords no'.")
        else pass(c, "Empty passwords", "PermitEmptyPasswords no")
        val tries = cfg["maxauthtries"]?.toIntOrNull() ?: 6
        r += if (tries > 4) fail(c, "MaxAuthTries", Severity.LOW, "MaxAuthTries $tries", "Set 'MaxAuthTries 3' or 4 to slow brute-force attempts.")
        else pass(c, "MaxAuthTries", "MaxAuthTries $tries")
        r += if (cfg["x11forwarding"]?.lowercase() == "yes") fail(c, "X11 forwarding", Severity.LOW, "X11Forwarding yes", "Disable X11Forwarding unless required.")
        else pass(c, "X11 forwarding", "X11Forwarding ${cfg["x11forwarding"] ?: "no"}")
        if (cfg["protocol"] == "1") r += fail(c, "SSH protocol 1", Severity.CRITICAL, "Protocol 1 enabled", "Use SSH protocol 2 only.")
        val weakCiphers = cfg["ciphers"]?.split(',')?.filter { it.contains("cbc") || it.contains("3des") || it.contains("arcfour") || it.contains("blowfish") }.orEmpty()
        r += if (weakCiphers.isNotEmpty()) fail(c, "Weak ciphers", Severity.MEDIUM, weakCiphers.joinToString(), "Remove CBC/3DES/RC4 ciphers; prefer chacha20-poly1305 and aes-gcm.")
        else pass(c, "Ciphers", cfg["ciphers"] ?: "defaults")
        val weakMacs = cfg["macs"]?.split(',')?.filter { it.contains("md5") || it.endsWith("-96") || it == "hmac-sha1" || it == "umac-64@openssh.com" }.orEmpty()
        r += if (weakMacs.isNotEmpty()) fail(c, "Weak MACs", Severity.MEDIUM, weakMacs.joinToString(), "Use ETM SHA-2 MACs (hmac-sha2-256-etm@openssh.com).")
        else pass(c, "MACs", cfg["macs"] ?: "defaults")
        val weakKex = cfg["kexalgorithms"]?.split(',')?.filter { it.contains("group1-sha1") || it.contains("group14-sha1") || it.contains("group-exchange-sha1") }.orEmpty()
        r += if (weakKex.isNotEmpty()) fail(c, "Weak key exchange", Severity.MEDIUM, weakKex.joinToString(), "Remove SHA-1 key exchange; prefer curve25519-sha256.")
        else pass(c, "Key exchange", cfg["kexalgorithms"] ?: "defaults")
        val alive = cfg["clientaliveinterval"]?.toIntOrNull() ?: 0
        r += if (alive == 0) fail(c, "Idle session timeout", Severity.LOW, "ClientAliveInterval 0", "Set ClientAliveInterval 300 and ClientAliveCountMax 2.")
        else pass(c, "Idle session timeout", "ClientAliveInterval $alive")
        val grace = cfg["logingracetime"]?.filter { it.isDigit() }?.toIntOrNull() ?: 120
        r += if (grace > 60) fail(c, "LoginGraceTime", Severity.LOW, "LoginGraceTime $grace", "Set LoginGraceTime 30–60.")
        else pass(c, "LoginGraceTime", "LoginGraceTime $grace")
        return r
    }

    fun firewall(output: String): List<CheckResult> {
        val c = AssessmentTypes.FIREWALL
        val s = sections(output)
        val ufw = s["UFW"].orEmpty(); val fwd = s["FIREWALLD"].orEmpty(); val nft = s["NFT"].orEmpty(); val ipt = s["IPT"].orEmpty()
        val r = mutableListOf<CheckResult>()
        val ufwActive = ufw.contains("Status: active", true)
        val fwdActive = fwd.trim() == "running"
        val nftRules = nft.lines().count { it.trim().startsWith("ip ") || it.contains("drop") || it.contains("reject") || it.contains("accept") }
        val iptRules = ipt.lines().count { it.startsWith("-A") }
        val defaultDrop = ipt.contains("-P INPUT DROP") || nft.contains("policy drop")
        val active = ufwActive || fwdActive || nftRules > 0 || iptRules > 0
        val which = listOfNotNull("ufw".takeIf { ufwActive }, "firewalld".takeIf { fwdActive },
            "nftables ($nftRules rules)".takeIf { nftRules > 0 }, "iptables ($iptRules rules)".takeIf { iptRules > 0 }).joinToString()
        r += if (!active) fail(c, "Host firewall active", Severity.HIGH,
            if (ufw.isBlank() && nft.isBlank() && ipt.isBlank()) "No firewall detected (or not readable without sudo)." else "Firewall installed but inactive.",
            "Enable ufw/firewalld/nftables with a default-deny inbound policy.")
        else pass(c, "Host firewall active", which)
        if (active) {
            r += if (ufwActive && ufw.contains("deny (incoming)", true) || defaultDrop || fwdActive) pass(c, "Default-deny inbound", "Default inbound policy restricts traffic")
            else fail(c, "Default-deny inbound", Severity.MEDIUM, "Default INPUT policy appears to be ACCEPT", "Use a default-deny inbound policy and allow required services only.")
            val anyAll = ufw.lines().filter { it.contains("ALLOW", true) && it.contains("Anywhere") }.map { it.trim().split(Regex("\\s+")).first() }
            val risky = anyAll.filter { p -> listOf("23", "21", "3306", "5432", "6379", "27017", "9200", "445", "139", "3389").any { p.startsWith(it) } }
            if (risky.isNotEmpty()) r += fail(c, "Sensitive ports open to Anywhere", Severity.HIGH, risky.joinToString(), "Restrict database/admin ports to trusted source networks.")
        }
        return r
    }

    fun auth(output: String): List<CheckResult> {
        val c = AssessmentTypes.AUTH
        val s = sections(output)
        val r = mutableListOf<CheckResult>()
        val defs = s["LOGINDEFS"].orEmpty().lines().mapNotNull { l -> l.trim().split(Regex("\\s+")).takeIf { it.size >= 2 }?.let { it[0] to it[1] } }.toMap()
        val maxDays = defs["PASS_MAX_DAYS"]?.toIntOrNull() ?: 99999
        r += if (maxDays > 365) fail(c, "Password maximum age", Severity.LOW, "PASS_MAX_DAYS $maxDays", "Set PASS_MAX_DAYS per policy (e.g. 90–365) or enforce key-only access.")
        else pass(c, "Password maximum age", "PASS_MAX_DAYS $maxDays")
        val enc = defs["ENCRYPT_METHOD"] ?: ""
        if (enc.isNotEmpty() && enc.uppercase() !in listOf("SHA512", "YESCRYPT")) r += fail(c, "Password hashing", Severity.MEDIUM, "ENCRYPT_METHOD $enc", "Use SHA512 or yescrypt.")
        val pwq = s["PWQ"].orEmpty()
        val minlen = Regex("minlen\\s*=\\s*(\\d+)").find(pwq)?.groupValues?.get(1)?.toIntOrNull()
        r += if (minlen == null || minlen < 12) fail(c, "Password complexity", Severity.LOW, if (minlen == null) "pwquality minlen not set" else "minlen=$minlen", "Set minlen ≥ 12 in /etc/security/pwquality.conf.")
        else pass(c, "Password complexity", "minlen=$minlen")
        val uid0 = s["UID0"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() && it != "root" }
        r += if (uid0.isNotEmpty()) fail(c, "Extra UID 0 accounts", Severity.CRITICAL, uid0.joinToString(), "Remove or re-number non-root accounts with UID 0.")
        else pass(c, "UID 0 accounts", "Only root has UID 0")
        val empty = s["EMPTY"].orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (empty.isNotEmpty()) r += fail(c, "Accounts without password", Severity.CRITICAL, empty.joinToString(), "Lock these accounts: passwd -l <user>.")
        r += if (s["FAILLOCK"].orEmpty().isBlank()) fail(c, "Account lockout", Severity.MEDIUM, "No pam_faillock/pam_tally2 configuration found", "Configure pam_faillock (deny=5 unlock_time=900).")
        else pass(c, "Account lockout", "Lockout configured")
        val nopw = s["SUDO_NOPASSWD"].orEmpty().lines().filter { it.isNotBlank() }
        if (nopw.isNotEmpty()) r += fail(c, "Passwordless sudo", Severity.MEDIUM, nopw.joinToString(" | ").take(300), "Limit NOPASSWD rules to specific commands and service accounts.")
        return r
    }

    fun patch(output: String): List<CheckResult> {
        val c = AssessmentTypes.PATCH
        val s = sections(output)
        val r = mutableListOf<CheckResult>()
        val os = s["OS"].orEmpty().lines().joinToString(" · ")
        r += pass(c, "Operating system", os.ifBlank { "unknown" })
        val pending = (s["APT"]?.trim()?.toIntOrNull() ?: 0) + (s["DNF"]?.trim()?.toIntOrNull() ?: 0)
        val security = (s["APTSEC"]?.trim()?.toIntOrNull() ?: 0) + (s["DNFSEC"]?.trim()?.toIntOrNull() ?: 0)
        r += when {
            security > 0 -> fail(c, "Security updates pending", Severity.HIGH, "$security security update(s), $pending total", "Apply security updates (apt upgrade / dnf update --security).")
            pending > 20 -> fail(c, "Updates pending", Severity.MEDIUM, "$pending package update(s) pending", "Schedule a patch window.")
            pending > 0 -> fail(c, "Updates pending", Severity.LOW, "$pending package update(s) pending", "Apply pending updates.")
            else -> pass(c, "Package updates", "No pending updates reported")
        }
        if (s["REBOOT"]?.trim() == "yes") r += fail(c, "Reboot required", Severity.MEDIUM, "/var/run/reboot-required present", "Reboot to load the patched kernel/libraries.")
        val auto = s["AUTO"]?.trim().orEmpty()
        r += if (auto == "enabled") pass(c, "Automatic security updates", "enabled")
        else fail(c, "Automatic security updates", Severity.LOW, auto.ifBlank { "not configured" }, "Enable unattended-upgrades or dnf-automatic for security patches.")
        return r
    }

    fun server(output: String): List<CheckResult> {
        val c = AssessmentTypes.SERVER
        val s = sections(output)
        val r = mutableListOf<CheckResult>()
        val listen = s["LISTEN"].orEmpty().lines().filter { it.isNotBlank() }
        val exposed = listen.filter { it.contains("0.0.0.0:") || it.contains("[::]:") || it.contains("*:") }
            .mapNotNull { Regex("(?:0\\.0\\.0\\.0|\\[::]|\\*):(\\d+)").find(it)?.groupValues?.get(1) }.distinct()
        r += pass(c, "Listening services", if (exposed.isEmpty()) "No wildcard listeners" else "Ports on all interfaces: ${exposed.joinToString()}")
        val risky = exposed.filter { it in setOf("23", "21", "512", "513", "514", "111", "2049", "6379", "27017", "9200", "11211") }
        if (risky.isNotEmpty()) r += fail(c, "Risky services listening on all interfaces", Severity.HIGH, risky.joinToString(), "Bind these services to localhost/private interfaces or disable them.")
        val selinux = s["SELINUX"]?.trim().orEmpty(); val aa = s["APPARMOR"]?.trim().orEmpty()
        r += if (selinux.equals("Enforcing", true) || aa.startsWith("Y") || aa.contains("Yes", true)) pass(c, "Mandatory access control", "SELinux=$selinux AppArmor=$aa")
        else fail(c, "Mandatory access control", Severity.LOW, "SELinux=${selinux.ifBlank { "n/a" }} AppArmor=${aa.ifBlank { "n/a" }}", "Enable SELinux (enforcing) or AppArmor profiles.")
        r += if (s["FAIL2BAN"]?.trim() == "active") pass(c, "Brute-force protection", "fail2ban active")
        else fail(c, "Brute-force protection", Severity.LOW, "fail2ban not active", "Install fail2ban or equivalent for SSH.")
        r += if (s["TIMESYNC"]?.trim() == "yes") pass(c, "Time synchronisation", "NTP synchronised")
        else fail(c, "Time synchronisation", Severity.LOW, "NTPSynchronized=${s["TIMESYNC"]?.trim()}", "Enable chrony/systemd-timesyncd for accurate logs and certificates.")
        val ww = s["WORLDWRITABLE"].orEmpty().lines().filter { it.isNotBlank() }
        if (ww.isNotEmpty()) r += fail(c, "World-writable files in /etc", Severity.HIGH, ww.joinToString(), "Remove world-write permission: chmod o-w <file>.")
        if (s["TELNET"].orEmpty().isNotBlank()) r += fail(c, "Telnet server installed", Severity.HIGH, s["TELNET"]!!.trim(), "Remove telnet server packages; use SSH.")
        return r
    }
}

/** Network-side checks that do not require credentials. */
object NetworkChecks {

    /** RDP X.224 negotiation probe: detects whether NLA (CredSSP) is enforced and TLS is offered. */
    suspend fun rdp(host: String, port: Int): List<CheckResult> = withContext(Dispatchers.IO) {
        val c = AssessmentTypes.RDP
        fun negotiate(requested: Int): Pair<String, Int> {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 6000); s.soTimeout = 6000
                val req = byteArrayOf(0x03, 0x00, 0x00, 0x13, 0x0e, 0xe0.toByte(), 0, 0, 0, 0, 0,
                    0x01, 0x00, 0x08, 0x00, (requested and 0xFF).toByte(), 0, 0, 0)
                s.getOutputStream().write(req)
                val inp = DataInputStream(s.getInputStream())
                val tpkt = ByteArray(4); inp.readFully(tpkt)
                val len = ((tpkt[2].toInt() and 0xFF) shl 8) or (tpkt[3].toInt() and 0xFF)
                val body = ByteArray((len - 4).coerceIn(0, 512)); inp.readFully(body)
                if (body.size < 7 + 8) return "LEGACY" to 0
                val type = body[7].toInt() and 0xFF
                val value = (body[11].toInt() and 0xFF) or ((body[12].toInt() and 0xFF) shl 8) or
                    ((body[13].toInt() and 0xFF) shl 16) or ((body[14].toInt() and 0xFF) shl 24)
                return (if (type == 0x02) "RSP" else if (type == 0x03) "FAIL" else "UNKNOWN") to value
            }
        }
        val r = mutableListOf<CheckResult>()
        try {
            val (t1, sel) = negotiate(0x0B) // SSL | HYBRID | HYBRID_EX
            r += pass(c, "RDP reachable", "$host:$port responded to X.224 negotiation")
            val proto = when (sel) { 0 -> "Standard RDP security"; 1 -> "TLS"; 2 -> "CredSSP (NLA)"; 8 -> "CredSSP + Early User Auth"; else -> "0x" + sel.toString(16) }
            if (t1 == "RSP") r += pass(c, "Strongest negotiated protocol", proto)
            val (t2, v2) = negotiate(0x00) // standard RDP security only
            r += when {
                t2 == "FAIL" && v2 == 5 -> pass(c, "Network Level Authentication enforced", "Server requires CredSSP (HYBRID_REQUIRED_BY_SERVER)")
                t2 == "FAIL" && v2 == 1 -> fail(c, "Network Level Authentication enforced", Severity.MEDIUM,
                    "Server requires TLS but accepts connections without NLA", "Enable 'Require user authentication for remote connections by using Network Level Authentication'.")
                t2 == "RSP" || t2 == "LEGACY" -> fail(c, "Network Level Authentication enforced", Severity.HIGH,
                    "Server accepts Standard RDP Security without NLA", "Require NLA and set the security layer to SSL/TLS (GPO: Remote Desktop Session Host → Security).")
                else -> fail(c, "Network Level Authentication enforced", Severity.LOW, "Inconclusive response ($t2 $v2)", "Verify NLA setting on the host.")
            }
            r += fail(c, "RDP exposure", Severity.MEDIUM, "RDP is reachable from this network", "Ensure RDP is not internet-facing; restrict to VPN/jump hosts or an RD Gateway.")
            if (sel == 0) r += fail(c, "Transport encryption", Severity.HIGH, "Server selected Standard RDP Security (no TLS)", "Set the RDP security layer to SSL/TLS.")
        } catch (e: Exception) {
            r += fail(c, "RDP reachable", Severity.INFO, "No RDP response: ${e.message ?: e.javaClass.simpleName}", "")
        }
        r
    }

    suspend fun tls(host: String, port: Int): List<CheckResult> {
        val c = AssessmentTypes.TLS
        val res = NetTools.sslCheck(host, port)
        val r = mutableListOf<CheckResult>()
        if (res.chain.isEmpty()) return listOf(fail(c, "TLS handshake", Severity.HIGH, res.error ?: res.trustError ?: "No certificate", "Verify the TLS service on $host:$port."))
        r += if (res.trusted) pass(c, "Certificate trust", "Chain validated by system trust store")
        else fail(c, "Certificate trust", Severity.HIGH, res.trustError ?: "Untrusted chain", "Install a certificate from a trusted CA and the full intermediate chain.")
        r += if (res.hostnameMatch) pass(c, "Hostname match", "Certificate covers $host")
        else fail(c, "Hostname match", Severity.HIGH, "Certificate does not cover $host", "Issue a certificate with the correct SAN entries.")
        val days = res.daysLeft ?: 0
        r += when {
            days < 0 -> fail(c, "Certificate expiry", Severity.CRITICAL, "Expired ${-days} days ago", "Renew the certificate immediately.")
            days < 14 -> fail(c, "Certificate expiry", Severity.HIGH, "Expires in $days days", "Renew the certificate now.")
            days < 30 -> fail(c, "Certificate expiry", Severity.MEDIUM, "Expires in $days days", "Plan renewal; automate with ACME.")
            else -> pass(c, "Certificate expiry", "Valid for $days more days")
        }
        val leaf = res.chain.first()
        r += if (leaf.keyAlg == "RSA" && leaf.keySize < 2048) fail(c, "Key strength", Severity.HIGH, "RSA ${leaf.keySize}-bit", "Use RSA ≥ 2048 or ECDSA P-256.")
        else pass(c, "Key strength", "${leaf.keyAlg} ${leaf.keySize}-bit")
        r += if (leaf.sigAlg.contains("SHA1", true) || leaf.sigAlg.contains("MD5", true)) fail(c, "Signature algorithm", Severity.HIGH, leaf.sigAlg, "Reissue with a SHA-256 signature.")
        else pass(c, "Signature algorithm", leaf.sigAlg)
        val old = res.protocolSupport.filter { (k, v) -> (k == "TLSv1" || k == "TLSv1.1") && v == "enabled" }.keys
        r += if (old.isNotEmpty()) fail(c, "Legacy TLS versions", Severity.MEDIUM, "${old.joinToString()} enabled", "Disable TLS 1.0/1.1; allow TLS 1.2 and 1.3 only.")
        else pass(c, "Legacy TLS versions", "TLS 1.0/1.1 disabled or not testable on this device")
        r += if (res.protocolSupport["TLSv1.3"] == "enabled") pass(c, "TLS 1.3", "Supported")
        else fail(c, "TLS 1.3", Severity.LOW, "Not supported (${res.protocolSupport["TLSv1.3"] ?: "unknown"})", "Enable TLS 1.3.")
        res.cipher?.let { ci ->
            r += if (ci.contains("RC4") || ci.contains("3DES") || ci.contains("NULL") || ci.contains("EXPORT")) fail(c, "Negotiated cipher", Severity.HIGH, ci, "Disable weak cipher suites.")
            else pass(c, "Negotiated cipher", ci)
        }
        return r
    }

    suspend fun headers(url: String): List<CheckResult> {
        val c = AssessmentTypes.HEADERS
        val res = NetTools.http(url)
        if (res.error != null) return listOf(fail(c, "HTTP request", Severity.INFO, res.error, ""))
        val h = res.headers.mapKeys { it.key.lowercase() }
        val https = res.url.startsWith("https")
        val r = mutableListOf<CheckResult>()
        r += pass(c, "Response", "HTTP ${res.status} ${res.message} in ${res.timeMs} ms")
        if (!https) {
            r += if (res.status in 300..399 && res.redirect?.startsWith("https") == true) pass(c, "HTTPS redirect", "Redirects to ${res.redirect}")
            else fail(c, "HTTPS redirect", Severity.MEDIUM, "Plain HTTP served without redirect", "Redirect all HTTP traffic to HTTPS.")
        }
        fun need(name: String, sev: String, rec: String, ok: (String) -> Boolean = { true }) {
            val v = h[name]
            r += if (v != null && ok(v)) pass(c, name, v.take(200)) else fail(c, name, sev, v?.let { "Weak value: $it" } ?: "Missing", rec)
        }
        if (https) need("strict-transport-security", Severity.MEDIUM, "Add 'Strict-Transport-Security: max-age=31536000; includeSubDomains'.") {
            (Regex("max-age=(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() ?: 0) >= 15552000 }
        need("content-security-policy", Severity.MEDIUM, "Define a Content-Security-Policy restricting script sources.")
        need("x-content-type-options", Severity.LOW, "Add 'X-Content-Type-Options: nosniff'.") { it.contains("nosniff", true) }
        if (h["content-security-policy"]?.contains("frame-ancestors") != true)
            need("x-frame-options", Severity.LOW, "Add 'X-Frame-Options: DENY' or CSP frame-ancestors.") { it.uppercase() in listOf("DENY", "SAMEORIGIN") }
        need("referrer-policy", Severity.LOW, "Add 'Referrer-Policy: strict-origin-when-cross-origin'.")
        need("permissions-policy", Severity.LOW, "Add a Permissions-Policy limiting browser features.")
        h["server"]?.let { if (it.any { ch -> ch.isDigit() }) r += fail(c, "Server version disclosure", Severity.LOW, it, "Hide version numbers in the Server header.") }
        h["x-powered-by"]?.let { r += fail(c, "X-Powered-By disclosure", Severity.LOW, it, "Remove the X-Powered-By header.") }
        h["set-cookie"]?.let { ck ->
            val issues = listOfNotNull("Secure".takeIf { https && !ck.contains("secure", true) }, "HttpOnly".takeIf { !ck.contains("httponly", true) },
                "SameSite".takeIf { !ck.contains("samesite", true) })
            r += if (issues.isEmpty()) pass(c, "Cookie flags", "Secure, HttpOnly, SameSite present")
            else fail(c, "Cookie flags", Severity.MEDIUM, "Missing: ${issues.joinToString()}", "Set Secure, HttpOnly and SameSite on session cookies.")
        }
        return r
    }

    suspend fun dns(domain: String, server: String): List<CheckResult> {
        val c = AssessmentTypes.DNS
        val d = domain.trim().trimEnd('.')
        val r = mutableListOf<CheckResult>()
        val txt = DnsClient.query(d, "TXT", server)
        val spf = txt.answers.map { it.data }.filter { it.startsWith("v=spf1") }
        r += when {
            spf.isEmpty() -> fail(c, "SPF record", Severity.MEDIUM, "No SPF record", "Publish an SPF record ending in -all or ~all.")
            spf.size > 1 -> fail(c, "SPF record", Severity.MEDIUM, "Multiple SPF records", "Merge into a single SPF record.")
            spf[0].contains("+all") -> fail(c, "SPF record", Severity.HIGH, spf[0], "Never use +all; end with -all.")
            spf[0].contains("?all") -> fail(c, "SPF record", Severity.LOW, spf[0], "Use -all or ~all instead of ?all.")
            else -> pass(c, "SPF record", spf[0])
        }
        val dmarc = DnsClient.query("_dmarc.$d", "TXT", server).answers.map { it.data }.firstOrNull { it.startsWith("v=DMARC1") }
        r += when {
            dmarc == null -> fail(c, "DMARC policy", Severity.MEDIUM, "No DMARC record", "Publish _dmarc TXT with p=quarantine or p=reject.")
            dmarc.contains("p=none") -> fail(c, "DMARC policy", Severity.LOW, dmarc, "Move DMARC to p=quarantine or p=reject after monitoring.")
            else -> pass(c, "DMARC policy", dmarc)
        }
        val caa = DnsClient.query(d, "CAA", server)
        r += if (caa.answers.any { it.type == "CAA" }) pass(c, "CAA record", caa.answers.filter { it.type == "CAA" }.joinToString { it.data })
        else fail(c, "CAA record", Severity.LOW, "No CAA record", "Publish CAA records to restrict which CAs may issue certificates.")
        val key = DnsClient.query(d, "DNSKEY", server, dnssec = true)
        val a = DnsClient.query(d, "A", server, dnssec = true)
        r += when {
            key.answers.any { it.type == "DNSKEY" } && a.authenticated -> pass(c, "DNSSEC", "Signed zone, validated (AD flag) by $server")
            key.answers.any { it.type == "DNSKEY" } -> fail(c, "DNSSEC", Severity.LOW, "DNSKEY present but resolver $server did not validate (AD=0)", "Verify the DS record at the registrar.")
            else -> fail(c, "DNSSEC", Severity.LOW, "Zone is not signed", "Consider enabling DNSSEC.")
        }
        val ns = DnsClient.query(d, "NS", server)
        val nsCount = ns.answers.count { it.type == "NS" }
        r += if (nsCount >= 2) pass(c, "Name server redundancy", "$nsCount NS records")
        else fail(c, "Name server redundancy", Severity.LOW, "$nsCount NS record(s)", "Use at least two name servers on separate networks.")
        return r
    }
}
