@file:Suppress("unused")
package android.content

import android.net.Uri
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Desktop stand-in for android.content.Context: only what the shared managers use (file streams via file: URIs). */
open class Context {
    val contentResolver = ContentResolver()
}

class ContentResolver {
    fun openInputStream(uri: Uri): InputStream? = FileInputStream(uri.file)
    fun openOutputStream(uri: Uri, mode: String = "w"): OutputStream? = FileOutputStream(uri.file, mode.contains('a'))
}
