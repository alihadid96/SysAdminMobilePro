package com.sysadminpro.mobile

import com.sysadminpro.mobile.feature.terminal.TerminalEmulator
import com.sysadminpro.mobile.proto.mosh.MoshBootstrap
import com.sysadminpro.mobile.proto.mosh.MoshClient
import com.sysadminpro.mobile.proto.net.PortProbe
import com.sysadminpro.mobile.proto.net.PortState
import com.sysadminpro.mobile.proto.net.ProxyStream
import com.sysadminpro.mobile.proto.net.Socks5Server
import com.sysadminpro.mobile.proto.sftp.SftpCore
import com.sysadminpro.mobile.proto.sftp.TransferControl
import com.sysadminpro.mobile.proto.sftp.TransferOutcome
import com.sysadminpro.mobile.proto.telnet.TelnetClient
import com.sysadminpro.mobile.proto.vnc.RfbAuthException
import com.sysadminpro.mobile.proto.vnc.RfbClient
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.forwarded.RemotePortForwarder
import net.schmizz.sshj.connection.channel.forwarded.SocketForwardingConnectListener
import net.schmizz.sshj.transport.verification.PromiscuousVerifier
import net.schmizz.sshj.userauth.password.PasswordUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Random

/**
 * Integration tests against real servers started by CI (sshd, mosh-server, busybox telnetd, x11vnc).
 * Each test is skipped when its server environment variable is absent.
 */
class IntegrationTest {
    private val host = System.getenv("TEST_SSH_HOST") ?: ""
    private val user = System.getenv("TEST_SSH_USER") ?: ""
    private val pass = System.getenv("TEST_SSH_PASS") ?: ""

    private fun ssh(): SSHClient {
        assumeTrue("TEST_SSH_HOST not set", host.isNotEmpty())
        val c = SSHClient(DefaultConfig())
        c.addHostKeyVerifier(PromiscuousVerifier())
        c.connect(host, 22)
        c.authPassword(user, pass)
        return c
    }

    private fun waitFor(timeoutMs: Long, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(100) }
        fail("Timed out waiting for $what")
    }

    // ------------------------------------------------------------------ SSH / terminal

    private class Shell(val c: SSHClient, cols: Int, rows: Int) {
        val emu = TerminalEmulator(cols, rows)
        val session = c.startSession()
        val shell: net.schmizz.sshj.connection.channel.direct.Session.Shell
        init {
            session.allocatePTY("xterm-256color", cols, rows, 0, 0, emptyMap())
            shell = session.startShell()
            emu.onResponse = { send(String(it)) }
            Thread {
                val buf = ByteArray(16384)
                try { while (true) { val n = shell.inputStream.read(buf); if (n < 0) break; emu.append(buf, n) } } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }
        }
        fun send(s: String) { synchronized(this) { shell.outputStream.write(s.toByteArray()); shell.outputStream.flush() } }
        fun screen() = emu.screenText()
        fun row(y: Int) = synchronized(emu) { emu.screen[y].text() }
        fun resize(cols: Int, rows: Int) { emu.resize(cols, rows); shell.changeWindowDimensions(cols, rows, 0, 0) }
    }

    @Test fun multipleSimultaneousSshSessions() {
        val a = ssh(); val b = ssh()
        val sa = Shell(a, 80, 24); val sb = Shell(b, 80, 24)
        sa.send("echo SESSION_A_\$((40+2))\r"); sb.send("echo SESSION_B_\$((50+5))\r")
        waitFor(10000, "session A output") { sa.screen().contains("SESSION_A_42") }
        waitFor(10000, "session B output") { sb.screen().contains("SESSION_B_55") }
        assertTrue(!sa.screen().contains("SESSION_B_55"))
        a.disconnect()
        sb.send("echo STILL_ALIVE\r")
        waitFor(10000, "session B survives closing A") { sb.screen().contains("STILL_ALIVE") }
        b.disconnect()
    }

    @Test fun encryptedPrivateKeyAuthentication() {
        val keyPath = System.getenv("TEST_SSH_KEY") ?: ""
        assumeTrue(keyPath.isNotEmpty())
        val c = SSHClient(DefaultConfig())
        c.addHostKeyVerifier(PromiscuousVerifier())
        c.connect(host, 22)
        val kp = c.loadKeys(File(keyPath).readText(), null, PasswordUtils.createOneOff(System.getenv("TEST_SSH_KEY_PASS")!!.toCharArray()))
        c.authPublickey(user, kp)
        assertTrue(c.isAuthenticated)
        c.disconnect()
    }

    @Test fun htopFillsTheWholeScreenAndFollowsResize() {
        val c = ssh()
        val s = Shell(c, 100, 30)
        s.send("htop\r")
        waitFor(15000, "htop header") { s.screen().contains("Load average") || s.screen().contains("Tasks:") }
        waitFor(10000, "htop function bar on last row") { s.row(29).contains("Quit") }
        s.resize(130, 40)
        waitFor(10000, "htop redrawn at 130x40") { s.row(39).contains("Quit") }
        assertTrue("htop uses the alternate screen", s.emu.isAltScreen)
        s.send("q")
        waitFor(10000, "htop exit") { !s.emu.isAltScreen }
        c.disconnect()
    }

    @Test fun vimEditsAFile() {
        val c = ssh()
        val s = Shell(c, 90, 28)
        s.send("rm -f /tmp/vimtest.txt; vim -u NONE -N /tmp/vimtest.txt\r")
        waitFor(10000, "vim started") { s.emu.isAltScreen }
        s.send("iHello from SysAdmin\u001b:wq\r")
        waitFor(10000, "vim exit") { !s.emu.isAltScreen }
        s.send("cat /tmp/vimtest.txt; echo END\r")
        waitFor(10000, "file content") { s.screen().contains("Hello from SysAdmin") && s.screen().contains("END") }
        c.disconnect()
    }

    @Test fun nanoAndLessRender() {
        val c = ssh()
        val s = Shell(c, 80, 24)
        s.send("seq 1 500 > /tmp/seq.txt; less /tmp/seq.txt\r")
        waitFor(10000, "less first page") { s.row(0).trim() == "1" }
        s.send(" ")
        waitFor(10000, "less next page") { !s.screen().lines().any { it.trim() == "1" } }
        s.send("q")
        s.send("nano /tmp/nano.txt\r")
        waitFor(10000, "nano title bar") { s.row(0).contains("nano", true) || s.row(0).contains("GNU", true) }
        waitFor(5000, "nano shortcuts on bottom rows") { s.row(23).contains("^X") || s.row(22).contains("^X") }
        s.send("\u0018") // ^X
        c.disconnect()
    }

    @Test fun tmuxStatusBarAndResize() {
        val c = ssh()
        val s = Shell(c, 100, 30)
        s.send("tmux -f /dev/null new -s cits\r")
        waitFor(15000, "tmux status bar on last row") { s.row(29).contains("[cits]") }
        s.send("echo INSIDE_TMUX\r")
        waitFor(10000, "command inside tmux") { s.screen().contains("INSIDE_TMUX") }
        s.resize(120, 36)
        waitFor(10000, "tmux status bar after resize") { s.row(35).contains("[cits]") }
        s.send("exit\r")
        c.disconnect()
    }

    @Test fun mouseReportingForMc() {
        val e = TerminalEmulator(80, 24)
        e.append("\u001b[?1000h\u001b[?1006h".toByteArray())
        assertEquals("\u001b[<0;5;3M", e.encodeMouse(0, 4, 2, true))
        assertEquals("\u001b[<64;1;1M", e.encodeMouse(64, 0, 0, true))
        e.append("\u001b[?1006l".toByteArray())
        assertEquals("\u001b[M" + 32.toChar() + 37.toChar() + 35.toChar(), e.encodeMouse(0, 4, 2, true))
    }

    @Test fun wideCharactersOccupyTwoCells() {
        val e = TerminalEmulator(10, 2)
        e.append("a中b".toByteArray())
        assertEquals(4, e.cursorX)
        assertEquals("a中b", e.screenText())
    }

    // ------------------------------------------------------------------ SFTP

    @Test fun sftpLargeFileUploadDownloadWithPauseResume() {
        val c = ssh()
        val sftp = c.newSFTPClient()
        val size = 48L * 1024 * 1024
        val local = File.createTempFile("big", ".bin").apply { deleteOnExit() }
        FileOutputStream(local).use { o -> val r = Random(7); val b = ByteArray(1 shl 20); repeat((size shr 20).toInt()) { r.nextBytes(b); o.write(b) } }
        val remote = "/tmp/sysadmin_sftp_test.bin"

        // Upload, pausing half way, then resume from the remote size.
        val ctl = TransferControl()
        val first = FileInputStream(local).use { inp ->
            SftpCore.upload(sftp, inp, remote, 0, ctl) { pos -> if (pos >= size / 2) ctl.paused = true }
        }
        assertEquals(TransferOutcome.PAUSED, first)
        val resumeAt = SftpCore.remoteSize(sftp, remote)
        assertTrue("partial upload present ($resumeAt)", resumeAt in 1 until size)
        val second = FileInputStream(local).use { inp -> var left = resumeAt; while (left > 0) { val k = inp.skip(left); if (k <= 0) break; left -= k }; SftpCore.upload(sftp, inp, remote, resumeAt, TransferControl()) {} }
        assertEquals(TransferOutcome.COMPLETED, second)
        assertEquals(size, SftpCore.remoteSize(sftp, remote))

        // Download with pause/resume (append to the partial local file).
        val back = File.createTempFile("back", ".bin").apply { deleteOnExit() }
        val dctl = TransferControl()
        FileOutputStream(back).use { o -> SftpCore.download(sftp, remote, 0, o, dctl) { if (it >= size / 3) dctl.paused = true } }
        val have = back.length()
        FileOutputStream(back, true).use { o -> assertEquals(TransferOutcome.COMPLETED, SftpCore.download(sftp, remote, have, o, TransferControl()) {}) }
        assertEquals(sha(local), sha(back))

        // Directory operations
        val dir = "/tmp/sysadmin_dir_test"
        try { SftpCore.deleteRecursive(sftp, dir) } catch (_: Exception) {}
        sftp.mkdir(dir); sftp.rename(remote, "$dir/moved.bin")
        assertTrue(SftpCore.list(sftp, dir, false).any { it.name == "moved.bin" && it.size == size })
        SftpCore.deleteRecursive(sftp, dir)
        sftp.close(); c.disconnect()
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------------ Port forwarding

    private fun echoServer(): ServerSocket {
        val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (true) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                Thread { try { s.getInputStream().copyTo(s.getOutputStream()) } catch (_: Exception) {} ; s.close() }.start()
            }
        }.apply { isDaemon = true; start() }
        return ss
    }

    private fun roundTrip(sock: Socket, msg: String): String {
        sock.soTimeout = 10000
        sock.getOutputStream().write(msg.toByteArray()); sock.getOutputStream().flush()
        val buf = ByteArray(msg.length); var got = 0
        while (got < buf.size) { val n = sock.getInputStream().read(buf, got, buf.size - got); if (n < 0) break; got += n }
        return String(buf, 0, got)
    }

    @Test fun localPortForwarding() {
        val echo = echoServer()
        val c = ssh()
        val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val fwd = c.newLocalPortForwarder(Parameters("127.0.0.1", ss.localPort, "127.0.0.1", echo.localPort), ss)
        Thread { try { fwd.listen() } catch (_: Exception) {} }.apply { isDaemon = true; start() }
        Socket("127.0.0.1", ss.localPort).use { assertEquals("hello-local", roundTrip(it, "hello-local")) }
        fwd.close(); c.disconnect(); echo.close()
    }

    @Test fun remotePortForwarding() {
        val echo = echoServer()
        val c = ssh()
        val remotePort = 20000 + Random().nextInt(20000)
        c.remotePortForwarder.bind(RemotePortForwarder.Forward("127.0.0.1", remotePort),
            SocketForwardingConnectListener(InetSocketAddress("127.0.0.1", echo.localPort)))
        // The SSH server is this machine, so the remote listener is reachable locally.
        Socket("127.0.0.1", remotePort).use { assertEquals("hello-remote", roundTrip(it, "hello-remote")) }
        c.disconnect(); echo.close()
    }

    @Test fun dynamicSocks5Forwarding() {
        val echo = echoServer()
        val c = ssh()
        val socks = Socks5Server("127.0.0.1", 0) { h, p ->
            val ch = c.newDirectConnection(h, p)
            object : ProxyStream {
                override val input: InputStream = ch.inputStream
                override val output: OutputStream = ch.outputStream
                override fun close() = ch.close()
            }
        }
        socks.start()
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socks.boundPort))
        Socket(proxy).use { s -> s.connect(InetSocketAddress("127.0.0.1", echo.localPort), 10000); assertEquals("hello-socks", roundTrip(s, "hello-socks")) }
        // domain-name CONNECT (remote DNS)
        Socket(proxy).use { s -> s.connect(InetSocketAddress.createUnresolved("localhost", echo.localPort), 10000); assertEquals("dns-ok", roundTrip(s, "dns-ok")) }
        assertTrue(socks.total.get() >= 2)
        socks.stop(); c.disconnect(); echo.close()
    }

    // ------------------------------------------------------------------ Port testing

    @Test fun tcpAndUdpPortProbes() {
        val lo = InetAddress.getByName("127.0.0.1")
        val open = ServerSocket(0, 5, lo)
        assertEquals(PortState.OPEN, PortProbe.tcp("127.0.0.1", lo, open.localPort, 2000).state)
        val closedPort = ServerSocket(0, 5, lo).let { val p = it.localPort; it.close(); p }
        assertEquals(PortState.CLOSED, PortProbe.tcp("127.0.0.1", lo, closedPort, 2000).state)

        val udp = DatagramSocket(InetSocketAddress(lo, 0))
        Thread { val b = ByteArray(1500); while (true) { val p = DatagramPacket(b, b.size); try { udp.receive(p) } catch (_: Exception) { break }; udp.send(DatagramPacket("pong".toByteArray(), 4, p.socketAddress)) } }
            .apply { isDaemon = true; start() }
        val udpOpen = PortProbe.udp("127.0.0.1", lo, udp.localPort, 1000)
        assertEquals("UDP open: ${udpOpen.detail}", PortState.OPEN, udpOpen.state)
        val udpClosed = DatagramSocket(0, lo).let { val p = it.localPort; it.close(); p }
        assertEquals(PortState.CLOSED, PortProbe.udp("127.0.0.1", lo, udpClosed, 1000).state)
        assertEquals(listOf(20, 21, 22, 80), PortProbe.parsePorts("20-22, 80"))
        open.close(); udp.close()
    }

    // ------------------------------------------------------------------ Telnet

    @Test fun telnetSessionWithNaws() {
        val port = System.getenv("TEST_TELNET_PORT")?.toIntOrNull()
        assumeTrue(port != null)
        val t = TelnetClient("127.0.0.1", port!!, cols = 101, rows = 33)
        val emu = TerminalEmulator(101, 33)
        t.onData = { b, n -> emu.append(b, n) }
        t.connect(); t.start()
        Thread.sleep(1500)
        t.send("stty size; echo TELNET_\$((6*7))\r".toByteArray())
        waitFor(10000, "telnet output") { emu.screenText().contains("TELNET_42") }
        assertTrue("NAWS negotiated: ${emu.screenText()}", emu.screenText().contains("33 101"))
        t.resize(120, 40)
        Thread.sleep(500)
        t.send("stty size\r".toByteArray())
        waitFor(10000, "NAWS resize") { emu.screenText().contains("40 120") }
        t.close()
    }

    // ------------------------------------------------------------------ VNC

    @Test fun vncPasswordAuthAndFramebuffer() {
        val port = System.getenv("TEST_VNC_PORT")?.toIntOrNull()
        assumeTrue(port != null)
        val v = RfbClient("127.0.0.1", port!!)

        var frames = 0
        v.onFrameComplete = { frames++ }
        try { v.connect(System.getenv("TEST_VNC_PASS")) } catch (e: java.net.ConnectException) { fail("connect 127.0.0.1:$port: ${e.message}") }
        assertTrue(v.width > 0 && v.height > 0)
        Thread { v.run() }.apply { isDaemon = true; start() }
        waitFor(15000, "first VNC frame") { frames > 0 }
        // xsetroot -solid '#336699' was set on the X display by CI.
        val px = v.pixels[(v.height / 2) * v.width + v.width / 2]
        assertEquals("centre pixel colour", 0xFF336699.toInt(), px)
        v.pointer(1, 10, 10); v.pointer(0, 10, 10); v.key(true, 0x61); v.key(false, 0x61)
        // Remote resolution change (ExtendedDesktopSize), supported by TigerVNC.
        waitFor(5000, "ExtendedDesktopSize announced") { v.supportsResize }
        v.setDesktopSize(800, 600)
        waitFor(10000, "remote resolution 800x600 (status ${v.lastResizeStatus}, now ${v.width}x${v.height})") { v.width == 800 && v.height == 600 }
        Thread.sleep(500)
        assertTrue(v.isOpen())
        v.close()
        // Wrong password must be rejected (checked last: TigerVNC blacklists hosts after failures).
        try { RfbClient("127.0.0.1", port).connect("wrongpw"); fail("bad password accepted") } catch (e: RfbAuthException) { /* expected */ }
    }

    // ------------------------------------------------------------------ Mosh

    @Test fun moshSessionSurvivesSocketChange() {
        assumeTrue(System.getenv("TEST_MOSH") == "1")
        val c = ssh()
        val session = c.startSession()
        val cmd = session.exec(MoshBootstrap.buildCommand("", ""))
        val out = ByteArrayOutputStream()
        val deadline = System.currentTimeMillis() + 15000
        val buf = ByteArray(4096)
        var info: com.sysadminpro.mobile.proto.mosh.MoshConnectInfo? = null
        while (info == null && System.currentTimeMillis() < deadline) {
            val avail = cmd.inputStream.available() + cmd.errorStream.available()
            if (avail == 0) { Thread.sleep(100); if (!cmd.isOpen) break; continue }
            if (cmd.inputStream.available() > 0) out.write(buf, 0, cmd.inputStream.read(buf))
            if (cmd.errorStream.available() > 0) out.write(buf, 0, cmd.errorStream.read(buf))
            info = try { MoshBootstrap.parse(out.toString(), null) } catch (_: Exception) { null }
        }
        if (info == null) info = MoshBootstrap.parse(out.toString() + cmd.inputStream.readBytes().decodeToString(), cmd.exitStatus)
        session.close()
        c.disconnect() // Mosh must keep working without the SSH connection.

        val m = MoshClient(InetAddress.getByName(host), info!!.port, info.key, 100, 30)
        m.start()
        m.sendKeys("echo MOSH_\$((20+3))\r".toByteArray())
        waitFor(15000, "mosh output") { m.latestState().screenText().contains("MOSH_23") }
        m.hop() // simulate a network change (new source port)
        m.sendKeys("echo AFTER_HOP_\$((30+3))\r".toByteArray())
        waitFor(15000, "mosh output after roaming") { m.latestState().screenText().contains("AFTER_HOP_33") }
        m.resize(120, 40)
        m.sendKeys("stty size\r".toByteArray())
        waitFor(15000, "mosh resize") { m.latestState().screenText().contains("40 120") }
        m.sendKeys("exit\r".toByteArray())
        waitFor(15000, "mosh session end") { m.closedReason != null }
    }

    @Test fun moshMissingServerIsReported() {
        try { MoshBootstrap.parse("bash: mosh-server: command not found\n", 127); fail() }
        catch (e: IllegalStateException) { assertTrue(e.message!!.contains("not installed")) }
    }
}
