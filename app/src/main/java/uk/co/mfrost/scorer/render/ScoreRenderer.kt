package uk.co.mfrost.scorer.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import uk.co.mfrost.scorer.R
import uk.co.mfrost.scorer.core.layout.Prim
import uk.co.mfrost.scorer.core.layout.Tag
import kotlin.math.hypot
import kotlin.math.min

/**
 * Draws [Prim]s from the core layout engine onto an Android [Canvas], using
 * the bundled Bravura (SMuFL) font for music symbols. [space] is the size of
 * one staff space in pixels; every layout coordinate is multiplied by it.
 */
class ScoreRenderer(context: Context) {

    private val music: Typeface = ResourcesCompat.getFont(context, R.font.bravura) ?: Typeface.DEFAULT
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = music }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.BUTT }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SERIF }
    private val path = Path()

    fun draw(
        canvas: Canvas,
        prims: List<Prim>,
        space: Float,
        ink: Int,
        highlight: Int,
        isSelected: (Tag?) -> Boolean,
    ) {
        for (p in prims) {
            val color = if (p.tag != null && isSelected(p.tag)) highlight else ink
            when (p) {
                is Prim.Glyph -> {
                    glyphPaint.color = color
                    glyphPaint.textSize = 4f * space * p.scale
                    canvas.drawText(p.char.toString(), p.x * space, p.y * space, glyphPaint)
                }
                is Prim.Line -> {
                    linePaint.color = color
                    linePaint.strokeWidth = p.thickness * space
                    canvas.drawLine(p.x1 * space, p.y1 * space, p.x2 * space, p.y2 * space, linePaint)
                }
                is Prim.Beam -> {
                    val h = p.thickness * space / 2
                    fillPaint.color = color
                    path.reset()
                    path.moveTo(p.x1 * space, p.y1 * space - h)
                    path.lineTo(p.x2 * space, p.y2 * space - h)
                    path.lineTo(p.x2 * space, p.y2 * space + h)
                    path.lineTo(p.x1 * space, p.y1 * space + h)
                    path.close()
                    canvas.drawPath(path, fillPaint)
                }
                is Prim.Arc -> drawTie(canvas, p, space, color)
                is Prim.Text -> {
                    textPaint.color = color
                    textPaint.textSize = p.size * space
                    textPaint.typeface = Typeface.create(
                        Typeface.SERIF,
                        when {
                            p.bold && p.italic -> Typeface.BOLD_ITALIC
                            p.bold -> Typeface.BOLD
                            p.italic -> Typeface.ITALIC
                            else -> Typeface.NORMAL
                        },
                    )
                    textPaint.textAlign = when (p.align) {
                        Prim.Align.LEFT -> Paint.Align.LEFT
                        Prim.Align.CENTER -> Paint.Align.CENTER
                        Prim.Align.RIGHT -> Paint.Align.RIGHT
                    }
                    canvas.drawText(p.text, p.x * space, p.y * space, textPaint)
                }
            }
        }
    }

    /** A tie: a crescent filled between two quadratic curves, thicker in the middle. */
    private fun drawTie(canvas: Canvas, p: Prim.Arc, space: Float, color: Int) {
        val length = hypot(p.x2 - p.x1, p.y2 - p.y1)
        val bulge = min(1.4f, 0.35f + length * 0.08f) * if (p.up) -1f else 1f
        val mx = (p.x1 + p.x2) / 2 * space
        val my = (p.y1 + p.y2) / 2 * space
        fillPaint.color = color
        path.reset()
        path.moveTo(p.x1 * space, p.y1 * space)
        path.quadTo(mx, my + bulge * space, p.x2 * space, p.y2 * space)
        path.quadTo(mx, my + (bulge - TIE_THICKNESS * if (p.up) -1f else 1f) * space, p.x1 * space, p.y1 * space)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    private companion object {
        const val TIE_THICKNESS = 0.3f
    }
}
