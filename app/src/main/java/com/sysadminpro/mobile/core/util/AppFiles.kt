package com.sysadminpro.mobile.core.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppFiles(private val context: Context) {
    val root: File get() = File(context.filesDir, "workspace").apply { mkdirs() }

    fun folderDir(folderId: Long?): File =
        File(root, "folders/" + (folderId?.toString() ?: "global")).apply { mkdirs() }

    fun reportsDir(folderId: Long?) = File(folderDir(folderId), "reports").apply { mkdirs() }
    fun logsDir(folderId: Long?) = File(folderDir(folderId), "terminal_logs").apply { mkdirs() }
    fun brandingDir() = File(root, "branding").apply { mkdirs() }

    fun shareDir(): File = File(context.cacheDir, "share").apply { mkdirs() }

    fun clearShareDir() { shareDir().listFiles()?.forEach { it.deleteRecursively() } }

    fun uriFor(file: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)

    fun share(file: File, mime: String, title: String = "Share") {
        val uri = uriFor(file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun open(file: File, mime: String) {
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uriFor(file), mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { context.startActivity(view) } catch (e: Exception) { share(file, mime, "Open with") }
    }

    companion object {
        fun mimeFor(name: String): String = when (name.substringAfterLast('.').lowercase()) {
            "pdf" -> "application/pdf"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "csv" -> "text/csv"
            "json" -> "application/json"
            "html" -> "text/html"
            "zip" -> "application/zip"
            "txt", "log" -> "text/plain"
            else -> "application/octet-stream"
        }
        fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "file" }
        fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    }
}
