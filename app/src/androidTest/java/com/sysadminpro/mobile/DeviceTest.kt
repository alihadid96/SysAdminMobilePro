package com.sysadminpro.mobile

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasScrollAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sysadminpro.mobile.core.db.AppDatabase
import com.sysadminpro.mobile.core.db.AuthType
import com.sysadminpro.mobile.core.db.ConnType
import com.sysadminpro.mobile.core.db.ConnectionEntity
import com.sysadminpro.mobile.core.db.FolderEntity
import com.sysadminpro.mobile.core.db.TunnelRule
import com.sysadminpro.mobile.feature.files.TransferManager
import com.sysadminpro.mobile.feature.ssh.HostKeyPrompter
import com.sysadminpro.mobile.feature.ssh.SshManager
import com.sysadminpro.mobile.feature.ssh.SshState
import com.sysadminpro.mobile.feature.tunnels.TunnelManager
import com.sysadminpro.mobile.feature.tunnels.TunnelStatus
import com.sysadminpro.mobile.feature.vnc.VncManager
import com.sysadminpro.mobile.feature.vnc.VncState
import com.sysadminpro.mobile.proto.net.PortProbe
import com.sysadminpro.mobile.proto.net.PortState
import com.sysadminpro.mobile.proto.sftp.SftpCore
import com.sysadminpro.mobile.proto.sftp.TransferControl
import com.sysadminpro.mobile.proto.sftp.TransferOutcome
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket


/**
 * Runs on an Android emulator inside CI. 10.0.2.2 is the CI machine, where OpenSSH, mosh-server,
 * telnetd and a VNC server are running. Exercises the app's real singletons on ART.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val args = InstrumentationRegistry.getArguments()
    private val host = args.getString("serverHost") ?: "10.0.2.2"
    private val user = args.getString("sshUser") ?: "tester"
    private val pass = args.getString("sshPass") ?: "T3st-Pass!"
    private val e by lazy { EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<android.app.Application>(), com.sysadminpro.mobile.core.di.AppEntryPoint::class.java) }

    @Before fun acceptHostKeys() {
        Thread {
            while (true) { HostKeyPrompter.request.value?.result?.complete(true); Thread.sleep(100) }
        }.apply { isDaemon = true; start() }
    }

    private fun waitFor(ms: Long, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(150) }
        fail("Timed out: $what")
    }

    private fun profile(type: String, port: Int, extra: String = "{}"): ConnectionEntity = runBlocking {
        val db = e.db()
        val fid = db.folders().insert(FolderEntity(name = "CI ${System.nanoTime()}"))
        val c = ConnectionEntity(folderId = fid, type = type, name = "ci-$type", host = host, port = port, username = user,
            authType = AuthType.PASSWORD, extraJson = extra, loggingEnabled = false)
        c.copy(id = db.connections().insert(c))
    }

    @Test fun uiNavigatesExistingAndNewScreens() {
        fun tap(t: String) { compose.onAllNodesWithText(t).onFirst().performClick(); compose.waitForIdle() }
        fun exists(t: String) = compose.waitUntil(10_000) { compose.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty() }
        exists("Home")
        tap("Folders"); tap("Security"); tap("Settings")
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Keep screen awake"))
        exists("Keep screen awake")
        tap("Tools"); exists("Port test"); tap("Port test"); exists("Start test")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        tap("Home")
        compose.onAllNodesWithText("Connections").onFirst().performScrollTo().performClick(); compose.waitForIdle()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("live sessions", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun sshTerminalRunsHtopFullScreenOnDevice() {
        val c = profile(ConnType.SSH, 22)
        val s = e.ssh().open(c, pass)
        waitFor(30_000, "SSH connected (${s.state.value})") { s.state.value is SshState.Connected }
        s.emulator.resize(100, 30); s.resize(100, 30)
        s.write("htop\r".toByteArray())
        waitFor(20_000, "htop header") { s.emulator.screenText().contains("Load average") || s.emulator.screenText().contains("Tasks:") }
        waitFor(10_000, "htop bottom bar") { synchronized(s.emulator) { s.emulator.screen[29].text() }.contains("Quit") }
        s.write("q".toByteArray())
        val second = e.ssh().open(c, pass)
        waitFor(30_000, "second SSH session") { second.state.value is SshState.Connected }
        assertEquals(2, e.ssh().sessions.value.count { it.state.value is SshState.Connected })
        e.ssh().close(s); e.ssh().close(second)
    }

    @Test fun moshOnDevice() {
        val c = profile(ConnType.MOSH, 22)
        val s = e.ssh().open(c, pass)
        waitFor(40_000, "Mosh connected (${s.state.value} ${s.note.value})") { s.state.value is SshState.Connected }
        s.write("echo MOSH_ON_DEVICE_\$((40+2))\r".toByteArray())
        waitFor(20_000, "Mosh output") { s.emulator.screenText().contains("MOSH_ON_DEVICE_42") }
        s.mosh?.hop()
        s.write("echo ROAMED_\$((1+1))\r".toByteArray())
        waitFor(20_000, "Mosh output after hop") { s.emulator.screenText().contains("ROAMED_2") }
        e.ssh().close(s)
    }

    @Test fun telnetOnDevice() {
        val port = args.getString("telnetPort")?.toIntOrNull() ?: 2323
        val c = profile(ConnType.TELNET, port)
        val s = e.ssh().open(c, null)
        waitFor(20_000, "Telnet connected (${s.state.value})") { s.state.value is SshState.Connected }
        Thread.sleep(1500)
        s.write("echo TELNET_DEVICE_\$((3*3))\r".toByteArray())
        waitFor(15_000, "Telnet output") { s.emulator.screenText().contains("TELNET_DEVICE_9") }
        e.ssh().close(s)
    }

    @Test fun vncOnDevice() {
        val port = args.getString("vncPort")?.toIntOrNull() ?: 5908
        val c = profile(ConnType.VNC, port)
        val s = runBlocking { e.vnc().open(c, args.getString("vncPass") ?: "vncpass") }
        waitFor(30_000, "VNC connected (${s.state.value})") { s.state.value is VncState.Connected }
        waitFor(20_000, "framebuffer received") { s.client?.lastUpdateMs ?: 0 > 0 }
        val bmp = s.bitmap!!
        val px = bmp.getPixel(bmp.width / 2, bmp.height / 2)
        assertEquals("centre pixel", 0xFF336699.toInt(), px)
        // Touch and keyboard events arrive on the UI thread.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            s.client!!.pointer(1, 20, 20); s.client!!.pointer(0, 20, 20); s.client!!.key(true, 0x61); s.client!!.key(false, 0x61)
            s.client!!.clipboard("hello")
        }
        Thread.sleep(1500)
        assertTrue("VNC still connected after UI-thread input: ${s.state.value}", s.state.value is VncState.Connected)
        e.vnc().close(s)
    }

    @Test fun sftpOnDevice() {
        val c = profile(ConnType.SSH, 22)
        // Called on the main thread, exactly like the file manager screen (regression: NetworkOnMainThreadException).
        val conn = runBlocking(kotlinx.coroutines.Dispatchers.Main) { e.transfers().acquire(c, pass) }
        try {
            val sftp = conn.ssh.newSFTPClient()
            val data = ByteArray(5 * 1024 * 1024) { (it % 251).toByte() }
            val remote = "/tmp/device_upload.bin"
            assertEquals(TransferOutcome.COMPLETED, SftpCore.upload(sftp, ByteArrayInputStream(data), remote, 0, TransferControl()) {})
            assertEquals(data.size.toLong(), SftpCore.remoteSize(sftp, remote))
            val out = java.io.ByteArrayOutputStream()
            assertEquals(TransferOutcome.COMPLETED, SftpCore.download(sftp, remote, 0, out, TransferControl()) {})
            assertTrue(out.toByteArray().contentEquals(data))
            assertTrue(SftpCore.list(sftp, "/tmp", false).any { it.name == "device_upload.bin" })
            sftp.rm(remote); sftp.close()
        } finally { e.transfers().release(c.id) }
    }

    @Test fun tunnelsOnDevice() {
        val local = TunnelRule(type = TunnelRule.LOCAL, bindPort = 18022, destHost = "127.0.0.1", destPort = 22)
        val socks = TunnelRule(type = TunnelRule.DYNAMIC, bindPort = 18080)
        val c = profile(ConnType.SSH, 22)
        e.tunnels().start(c, listOf(local, socks), pass)
        waitFor(30_000, "tunnels active ${e.tunnels().group(c.id)?.states?.value}") {
            e.tunnels().group(c.id)?.states?.value?.let { m -> m[local.id]?.status == TunnelStatus.ACTIVE && m[socks.id]?.status == TunnelStatus.ACTIVE } == true
        }
        Socket("127.0.0.1", 18022).use { s -> s.soTimeout = 10000; assertTrue(String(ByteArray(7).also { s.getInputStream().read(it) }).startsWith("SSH-2.0")) }
        Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 18080))).use { s ->
            s.connect(InetSocketAddress.createUnresolved("localhost", 22), 10000); s.soTimeout = 10000
            assertTrue(String(ByteArray(7).also { s.getInputStream().read(it) }).startsWith("SSH-2.0"))
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { e.tunnels().stop(c.id, local.id); e.tunnels().stopAll(c.id) }
        Thread.sleep(1000)
    }

    @Test fun tcpProbeOnDevice() {
        val addr = InetAddress.getByName(host)
        assertEquals(PortState.OPEN, PortProbe.tcp(host, addr, 22, 3000).state)
    }
}
