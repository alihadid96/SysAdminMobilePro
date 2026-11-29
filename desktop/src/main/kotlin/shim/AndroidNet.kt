@file:Suppress("unused")
package android.net

import java.io.File
import java.net.URI

/** Desktop stand-in for android.net.Uri backed by files. */
class Uri private constructor(private val raw: String) {
    val file: File get() = if (raw.startsWith("file:")) File(URI(raw)) else File(raw)
    val lastPathSegment: String? get() = file.name
    override fun toString() = raw
    override fun equals(other: Any?) = other is Uri && other.raw == raw
    override fun hashCode() = raw.hashCode()
    companion object {
        fun parse(s: String) = Uri(s)
        fun fromFile(f: File) = Uri(f.absoluteFile.toURI().toString())
    }
}
