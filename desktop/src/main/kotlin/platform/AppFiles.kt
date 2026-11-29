package com.sysadminpro.mobile.core.util

import java.awt.Desktop
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Workspace layout on Windows: %APPDATA%\SysAdminPro\workspace\folder_<id>\{reports,terminal_logs}. */
class AppFiles(private val base: File = AppPaths.home) {
    val root: File get() = File(base, "workspace").apply { mkdirs() }

    fun folderDir(folderId: Long?): File = File(root, if (folderId == null) "global" else "folder_$folderId").apply { mkdirs() }
    fun reportsDir(folderId: Long?) = File(folderDir(folderId), "reports").apply { mkdirs() }
    fun logsDir(folderId: Long?) = File(folderDir(folderId), "terminal_logs").apply { mkdirs() }
    fun brandingDir() = File(root, "branding").apply { mkdirs() }
    fun shareDir(): File = File(base, "export").apply { mkdirs() }
    fun clearShareDir() { shareDir().listFiles()?.forEach { it.deleteRecursively() } }

    /** Opens a file with its default Windows application. */
    fun open(file: File) { try { Desktop.getDesktop().open(file) } catch (_: Exception) {} }

    /** Shows the file selected in Explorer. */
    fun reveal(file: File) {
        try {
            if (AppPaths.isWindows) ProcessBuilder("explorer.exe", "/select,", file.absolutePath).start()
            else Desktop.getDesktop().open(file.parentFile)
        } catch (_: Exception) {}
    }

    companion object {
        fun mimeFor(name: String): String = when (name.substringAfterLast('.').lowercase()) {
            "pdf" -> "application/pdf"; "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "csv" -> "text/csv"; "json" -> "application/json"; "html" -> "text/html"; "zip" -> "application/zip"
            "log", "txt" -> "text/plain"; else -> "application/octet-stream"
        }
        fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "file" }
        fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    }
}
