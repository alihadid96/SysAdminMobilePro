@file:Suppress("unused")
package android.graphics.pdf

import android.graphics.Canvas
import android.graphics.PdfFonts
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import java.io.OutputStream

/** Desktop stand-in for android.graphics.pdf.PdfDocument on Apache PDFBox. */
class PdfDocument {
    private val doc = PDDocument().also { PdfFonts.begin(it) }

    class PageInfo private constructor(val width: Int, val height: Int, val number: Int) {
        class Builder(private val w: Int, private val h: Int, private val n: Int) { fun create() = PageInfo(w, h, n) }
    }

    inner class Page internal constructor(info: PageInfo) {
        internal val stream: PDPageContentStream
        val canvas: Canvas
        init {
            val page = PDPage(PDRectangle(info.width.toFloat(), info.height.toFloat()))
            doc.addPage(page)
            stream = PDPageContentStream(doc, page)
            canvas = Canvas(stream, info.height.toFloat())
        }
    }

    fun startPage(info: PageInfo) = Page(info)
    fun finishPage(page: Page) = page.stream.close()
    fun writeTo(out: OutputStream) = doc.save(out)
    fun close() = doc.close()
}
