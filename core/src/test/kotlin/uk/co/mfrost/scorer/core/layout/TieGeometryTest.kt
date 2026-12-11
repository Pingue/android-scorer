package uk.co.mfrost.scorer.core.layout

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TieGeometryTest {

    /** Largest distance of the curve from the straight line between its ends. */
    private fun sag(c: TieGeometry.Cubic): Float {
        val dx = c.x3 - c.x0
        val dy = c.y3 - c.y0
        val len = hypot(dx, dy)
        return (0..20).maxOf { i ->
            val (x, y) = c.pointAt(i / 20f)
            abs((x - c.x0) * dy - (y - c.y0) * dx) / len
        }
    }

    @Test
    fun `flat ties arch the requested way and are symmetric`() {
        val (up, _) = TieGeometry.curves(Prim.Arc(0f, 3f, 5f, 3f, up = true))
        val (down, _) = TieGeometry.curves(Prim.Arc(0f, 3f, 5f, 3f, up = false))
        assertTrue(up.pointAt(0.5f).second < 3f)
        assertTrue(down.pointAt(0.5f).second > 3f)
        assertEquals(2.5f, up.pointAt(0.5f).first, 0.001f)
    }

    @Test
    fun `ties between different heights still arch clearly`() {
        // The case from the screenshot: a short tie climbing two staff spaces.
        val (outer, inner) = TieGeometry.curves(Prim.Arc(0f, 4f, 3f, 2f, up = true))
        assertTrue(sag(outer) >= 0.8f, "sag ${sag(outer)}")
        // The arch is on the upper side of the line between the notes.
        val (mx, my) = outer.pointAt(0.5f)
        assertTrue(my < 3f && mx < 1.5f)
        // The inner edge is a little flatter, giving the tie its thickness.
        assertTrue(sag(inner) < sag(outer))
        assertEquals(outer.x3, inner.x3)
        assertEquals(outer.y0, inner.y0)
    }

    @Test
    fun `sloped ties arch more than flat ones of the same length`() {
        val flat = TieGeometry.bulge(Prim.Arc(0f, 3f, 5f, 3f, up = true))
        val sloped = TieGeometry.bulge(Prim.Arc(0f, 3f, 4f, 0f, up = true))
        assertTrue(sloped > flat)
    }
}
