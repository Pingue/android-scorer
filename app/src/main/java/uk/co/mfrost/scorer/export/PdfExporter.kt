package uk.co.mfrost.scorer.export

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import uk.co.mfrost.scorer.core.layout.LayoutEngine
import uk.co.mfrost.scorer.core.layout.LayoutOptions
import uk.co.mfrost.scorer.core.layout.Pagination
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.render.ScoreRenderer
import java.io.ByteArrayOutputStream

/**
 * Renders a score to an A4 PDF with Android's [PdfDocument], reusing the
 * on-screen layout engine and renderer, so the PDF matches the editor
 * apart from page breaks and size.
 */
class PdfExporter(private val context: Context) {

    fun export(score: Score): ByteArray {
        val renderer = ScoreRenderer(context)
        val contentWidth = PAGE_WIDTH - 2 * MARGIN
        val layout = LayoutEngine.layout(score, LayoutOptions(contentWidth / STAFF_SPACE))
        val pageHeight = (PAGE_HEIGHT - 2 * MARGIN - FOOTER) / STAFF_SPACE
        val pages = Pagination.paginate(layout.header.height, layout.systems.map { it.height }, pageHeight)

        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = 9f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.SERIF
        }
        val doc = PdfDocument()
        try {
            pages.forEachIndexed { pageIndex, systems ->
                val page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH.toInt(), PAGE_HEIGHT.toInt(), pageIndex + 1).create())
                val canvas = page.canvas
                canvas.save()
                canvas.translate(MARGIN, MARGIN)
                var y = 0f
                if (pageIndex == 0) {
                    renderer.draw(canvas, layout.header.prims, STAFF_SPACE, Color.BLACK, Color.BLACK) { false }
                    y += layout.header.height
                }
                for (i in systems) {
                    val system = layout.systems[i]
                    canvas.save()
                    canvas.translate(0f, y * STAFF_SPACE)
                    renderer.draw(canvas, system.prims, STAFF_SPACE, Color.BLACK, Color.BLACK) { false }
                    canvas.restore()
                    y += system.height
                }
                canvas.restore()
                if (pages.size > 1) {
                    canvas.drawText("${pageIndex + 1} / ${pages.size}", PAGE_WIDTH / 2, PAGE_HEIGHT - MARGIN / 2, footerPaint)
                }
                doc.finishPage(page)
            }
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }

    private companion object {
        // A4 in PostScript points.
        const val PAGE_WIDTH = 595f
        const val PAGE_HEIGHT = 842f
        const val MARGIN = 36f
        const val FOOTER = 14f
        /** About 1.9 mm: a typical printed staff size. */
        const val STAFF_SPACE = 5.4f
    }
}
