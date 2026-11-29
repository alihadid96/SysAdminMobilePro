@file:Suppress("unused", "MemberVisibilityCanBePrivate")
package android.graphics

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/*
 * Desktop stand-ins for the small part of android.graphics used by the shared PDF report renderer,
 * implemented on Apache PDFBox. Coordinates follow Android (origin top-left, y down).
 */

object Color {
    const val WHITE = -0x1
    const val BLACK = -0x1000000
    fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

class Typeface private constructor(val bold: Boolean) {
    companion object {
        const val NORMAL = 0; const val BOLD = 1
        val SANS_SERIF = Typeface(false)
        val DEFAULT = Typeface(false)
        val DEFAULT_BOLD = Typeface(true)
        fun create(family: Typeface?, style: Int) = Typeface(style and BOLD != 0)
    }
}

class Paint() {
    var textSize = 12f
    var typeface: Typeface = Typeface.DEFAULT
    var color = Color.BLACK
    var strokeWidth = 1f
    var isAntiAlias = true

    constructor(flags: Int) : this()
    constructor(other: Paint) : this() { textSize = other.textSize; typeface = other.typeface; color = other.color; strokeWidth = other.strokeWidth }

    fun measureText(s: String): Float = PdfFonts.width(PdfFonts.font(typeface.bold), s, textSize)

    companion object { const val ANTI_ALIAS_FLAG = 1 }
}

class RectF(val left: Float, val top: Float, val right: Float, val bottom: Float)

class Bitmap(val image: BufferedImage) {
    val width get() = image.width
    val height get() = image.height
}

object BitmapFactory {
    fun decodeFile(path: String): Bitmap? = try { ImageIO.read(File(path))?.let { Bitmap(it) } } catch (_: Exception) { null }
}

/** Fonts for the PDF being written: Windows TrueType fonts (Unicode) when present, else the standard Helvetica. */
object PdfFonts {
    @Volatile internal var doc: PDDocument? = null
    private var regular: PDFont? = null
    private var bold: PDFont? = null
    private val fallbackRegular = PDType1Font(Standard14Fonts.FontName.HELVETICA)
    private val fallbackBold = PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)

    internal fun begin(d: PDDocument) {
        doc = d
        val dir = File(System.getenv("WINDIR") ?: "C:\\Windows", "Fonts")
        regular = listOf("segoeui.ttf", "arial.ttf", "tahoma.ttf").map { File(dir, it) }.firstOrNull { it.exists() }?.let { runCatching { PDType0Font.load(d, it) }.getOrNull() }
        bold = listOf("segoeuib.ttf", "arialbd.ttf", "tahomabd.ttf").map { File(dir, it) }.firstOrNull { it.exists() }?.let { runCatching { PDType0Font.load(d, it) }.getOrNull() }
    }

    fun font(isBold: Boolean): PDFont = (if (isBold) bold else regular) ?: if (isBold) fallbackBold else fallbackRegular

    /** Replaces characters the font cannot encode so PDF generation never fails on unusual text. */
    fun safe(font: PDFont, s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i); val ch = String(Character.toChars(cp))
            sb.append(try { font.encode(ch); ch } catch (_: Exception) { if (cp == 0x2192) "->" else "?" })
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    fun width(font: PDFont, s: String, size: Float): Float = try { font.getStringWidth(safe(font, s)) / 1000f * size } catch (_: Exception) { s.length * size * 0.5f }
}

class Canvas internal constructor(private val cs: PDPageContentStream, private val pageH: Float) {
    private fun setFill(c: Int) = cs.setNonStrokingColor(java.awt.Color((c shr 16) and 255, (c shr 8) and 255, c and 255))
    private fun setStroke(c: Int) = cs.setStrokingColor(java.awt.Color((c shr 16) and 255, (c shr 8) and 255, c and 255))

    fun drawText(text: String, x: Float, y: Float, paint: Paint) {
        if (text.isEmpty()) return
        val font = PdfFonts.font(paint.typeface.bold)
        setFill(paint.color)
        cs.beginText(); cs.setFont(font, paint.textSize); cs.newLineAtOffset(x, pageH - y); cs.showText(PdfFonts.safe(font, text)); cs.endText()
    }

    fun drawRect(l: Float, t: Float, r: Float, b: Float, paint: Paint) {
        setFill(paint.color); cs.addRect(l, pageH - b, r - l, b - t); cs.fill()
    }

    fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) {
        val l = rect.left; val r = rect.right; val t = pageH - rect.top; val b = pageH - rect.bottom
        val k = 0.5523f * rx
        setFill(paint.color)
        cs.moveTo(l + rx, b); cs.lineTo(r - rx, b); cs.curveTo(r - rx + k, b, r, b + ry - k, r, b + ry)
        cs.lineTo(r, t - ry); cs.curveTo(r, t - ry + k, r - rx + k, t, r - rx, t)
        cs.lineTo(l + rx, t); cs.curveTo(l + rx - k, t, l, t - ry + k, l, t - ry)
        cs.lineTo(l, b + ry); cs.curveTo(l, b + ry - k, l + rx - k, b, l + rx, b)
        cs.closePath(); cs.fill()
    }

    fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float, paint: Paint) {
        setStroke(paint.color); cs.setLineWidth(paint.strokeWidth); cs.moveTo(x1, pageH - y1); cs.lineTo(x2, pageH - y2); cs.stroke()
    }

    fun drawBitmap(bmp: Bitmap, src: Any?, dst: RectF, paint: Paint?) {
        val d = PdfFonts.doc ?: return
        val img = LosslessFactory.createFromImage(d, bmp.image)
        cs.drawImage(img, dst.left, pageH - dst.bottom, dst.right - dst.left, dst.bottom - dst.top)
    }
}

