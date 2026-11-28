package com.sysadminpro.mobile.proto

import java.io.ByteArrayOutputStream

/** Minimal protobuf (proto2 wire format) writer/reader used by the Mosh transport. */
object Pb {
    const val VARINT = 0
    const val LEN = 2

    class Writer {
        val out = ByteArrayOutputStream()
        fun varint(v: Long): Writer {
            var x = v
            while (true) {
                if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return this }
                out.write(((x and 0x7F) or 0x80).toInt())
                x = x ushr 7
            }
        }
        fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())
        fun uint(field: Int, v: Long) = tag(field, VARINT).varint(v)
        fun int32(field: Int, v: Int) = tag(field, VARINT).varint(v.toLong())
        fun bytes(field: Int, data: ByteArray): Writer { tag(field, LEN).varint(data.size.toLong()); out.write(data); return this }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    class Field(val number: Int, val wire: Int, val varint: Long, val data: ByteArray?)

    /** Parses all top-level fields of a message (VARINT, LEN, I32, I64 supported). */
    fun parse(buf: ByteArray, start: Int = 0, end: Int = buf.size): List<Field> {
        val fields = ArrayList<Field>()
        var p = start
        fun readVarint(): Long {
            var shift = 0; var result = 0L
            while (true) {
                if (p >= end) throw IllegalArgumentException("Truncated varint")
                val b = buf[p++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                if (shift > 63) throw IllegalArgumentException("Varint too long")
            }
        }
        while (p < end) {
            val key = readVarint()
            val num = (key ushr 3).toInt(); val wire = (key and 7).toInt()
            when (wire) {
                VARINT -> fields += Field(num, wire, readVarint(), null)
                LEN -> {
                    val len = readVarint().toInt()
                    if (len < 0 || p + len > end) throw IllegalArgumentException("Truncated field")
                    fields += Field(num, wire, 0, buf.copyOfRange(p, p + len)); p += len
                }
                1 -> { p += 8; if (p > end) throw IllegalArgumentException("Truncated") }
                5 -> { p += 4; if (p > end) throw IllegalArgumentException("Truncated") }
                else -> throw IllegalArgumentException("Unsupported wire type $wire")
            }
        }
        return fields
    }
}
