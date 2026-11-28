package com.sysadminpro.mobile.proto.sftp

import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteResourceInfo
import net.schmizz.sshj.sftp.SFTPClient
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet

data class RemoteEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val isLink: Boolean,
    val size: Long,
    val mtime: Long,
    val permissions: String,
)

/** Cooperative pause/cancel flag checked between chunks. */
class TransferControl {
    @Volatile var paused = false
    @Volatile var cancelled = false
    val stopRequested get() = paused || cancelled
}

enum class TransferOutcome { COMPLETED, PAUSED, CANCELLED }

/** SFTP operations used by the file manager; resumable streaming transfers with progress callbacks. */
object SftpCore {
    private const val CHUNK = 64 * 1024

    fun list(sftp: SFTPClient, path: String, showHidden: Boolean): List<RemoteEntry> =
        sftp.ls(path).asSequence()
            .filter { showHidden || !it.name.startsWith(".") }
            .map { toEntry(sftp, it) }
            .sortedWith(compareByDescending<RemoteEntry> { it.isDir }.thenBy { it.name.lowercase() })
            .toList()

    private fun toEntry(sftp: SFTPClient, r: RemoteResourceInfo): RemoteEntry {
        val a = r.attributes
        val link = a.type == FileMode.Type.SYMLINK
        val dir = if (link) try { sftp.stat(r.path).type == FileMode.Type.DIRECTORY } catch (_: Exception) { false } else r.isDirectory
        return RemoteEntry(r.name, r.path, dir, link, a.size, a.mtime * 1000, permString(a.mode.permissionsMask, dir, link))
    }

    fun permString(mask: Int, dir: Boolean, link: Boolean): String {
        val chars = "rwxrwxrwx"
        val sb = StringBuilder(if (link) "l" else if (dir) "d" else "-")
        for (i in 0 until 9) sb.append(if (mask and (1 shl (8 - i)) != 0) chars[i] else '-')
        return sb.toString()
    }

    fun parent(path: String): String {
        val p = path.trimEnd('/')
        if (p.isEmpty() || !p.contains('/')) return "/"
        return p.substring(0, p.lastIndexOf('/')).ifEmpty { "/" }
    }

    fun join(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"

    /**
     * Streams [remotePath] starting at [offset] into [out]. Returns how the transfer stopped.
     * [progress] receives the absolute position after each chunk.
     */
    fun download(sftp: SFTPClient, remotePath: String, offset: Long, out: OutputStream, ctl: TransferControl, progress: (Long) -> Unit): TransferOutcome {
        sftp.open(remotePath, EnumSet.of(OpenMode.READ)).use { rf ->
            val inp = rf.ReadAheadRemoteFileInputStream(16, offset)
            val buf = ByteArray(CHUNK)
            var pos = offset
            try {
                while (true) {
                    if (ctl.cancelled) return TransferOutcome.CANCELLED
                    if (ctl.paused) return TransferOutcome.PAUSED
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    pos += n
                    progress(pos)
                }
                out.flush()
            } finally { try { inp.close() } catch (_: Exception) {} }
        }
        return TransferOutcome.COMPLETED
    }

    /** Uploads [input] (already positioned at [offset]) to [remotePath], appending from [offset] when resuming. */
    fun upload(sftp: SFTPClient, input: InputStream, remotePath: String, offset: Long, ctl: TransferControl, progress: (Long) -> Unit): TransferOutcome {
        val modes = if (offset > 0) EnumSet.of(OpenMode.WRITE, OpenMode.CREAT) else EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
        sftp.open(remotePath, modes).use { rf ->
            val out = rf.RemoteFileOutputStream(offset, 16)
            val buf = ByteArray(CHUNK)
            var pos = offset
            try {
                while (true) {
                    if (ctl.cancelled) return TransferOutcome.CANCELLED
                    if (ctl.paused) return TransferOutcome.PAUSED
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    pos += n
                    progress(pos)
                }
            } finally { out.close() }
        }
        return TransferOutcome.COMPLETED
    }

    /** Size of a remote file, or 0 if it does not exist. */
    fun remoteSize(sftp: SFTPClient, path: String): Long = try { sftp.stat(path).size } catch (_: Exception) { 0L }

    fun deleteRecursive(sftp: SFTPClient, path: String) {
        val st = sftp.lstat(path)
        if (st.type == FileMode.Type.DIRECTORY) {
            sftp.ls(path).forEach { deleteRecursive(sftp, it.path) }
            sftp.rmdir(path)
        } else sftp.rm(path)
    }
}
