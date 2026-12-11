package uk.co.mfrost.scorer.core.layout

import kotlin.math.hypot
import kotlin.math.min

/**
 * The curve of a tie (or a tie between different pitches, which reads as a
 * slur): a crescent between two cubic Béziers. The bulge is measured
 * perpendicular to the line joining the two notes, so a tie that climbs or
 * falls still arches clearly instead of flattening into a diagonal line.
 * Ties between notes at different heights arch higher, like slurs.
 */
object TieGeometry {

    /** A cubic Bézier from (x0, y0) to (x3, y3) with control points 1 and 2. */
    data class Cubic(
        val x0: Float, val y0: Float,
        val x1: Float, val y1: Float,
        val x2: Float, val y2: Float,
        val x3: Float, val y3: Float,
    ) {
        fun pointAt(t: Float): Pair<Float, Float> {
            val u = 1 - t
            val a = u * u * u
            val b = 3 * u * u * t
            val c = 3 * u * t * t
            val d = t * t * t
            return (a * x0 + b * x1 + c * x2 + d * x3) to (a * y0 + b * y1 + c * y2 + d * y3)
        }
    }

    /** Outer edge first, then the inner edge (same ends, less bulge) that closes the crescent. */
    fun curves(arc: Prim.Arc): Pair<Cubic, Cubic> {
        val height = bulge(arc)
        return curve(arc, height) to curve(arc, height - MIDPOINT_THICKNESS)
    }

    /** Control-point offset in staff spaces; the apex sits at 3/4 of it. */
    internal fun bulge(arc: Prim.Arc): Float {
        val length = hypot(arc.x2 - arc.x1, arc.y2 - arc.y1)
        val sloped = kotlin.math.abs(arc.y2 - arc.y1) > FLAT_TOLERANCE
        return if (sloped) min(MAX_SLUR_BULGE, 0.6f + 0.2f * length) else min(MAX_TIE_BULGE, 0.35f + 0.1f * length)
    }

    private fun curve(arc: Prim.Arc, height: Float): Cubic {
        val dx = arc.x2 - arc.x1
        val dy = arc.y2 - arc.y1
        val length = hypot(dx, dy).coerceAtLeast(0.001f)
        // Unit normal pointing up the page (negative y) for an upward arc.
        var nx = dy / length
        var ny = -dx / length
        if (ny > 0f) {
            nx = -nx
            ny = -ny
        }
        if (!arc.up) {
            nx = -nx
            ny = -ny
        }
        return Cubic(
            arc.x1, arc.y1,
            arc.x1 + dx * 0.25f + nx * height, arc.y1 + dy * 0.25f + ny * height,
            arc.x1 + dx * 0.75f + nx * height, arc.y1 + dy * 0.75f + ny * height,
            arc.x2, arc.y2,
        )
    }

    private const val FLAT_TOLERANCE = 0.1f
    private const val MAX_TIE_BULGE = 1.6f
    private const val MAX_SLUR_BULGE = 2.5f
    /** Bravura's tieMidpointThickness. */
    private const val MIDPOINT_THICKNESS = 0.22f
}
