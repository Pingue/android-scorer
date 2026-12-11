package uk.co.mfrost.scorer.core.layout

import uk.co.mfrost.scorer.core.TestScores
import uk.co.mfrost.scorer.core.edit.EventAddress
import uk.co.mfrost.scorer.core.edit.Edits
import uk.co.mfrost.scorer.core.edit.InputPosition
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.DurationType
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.NoteDuration
import uk.co.mfrost.scorer.core.model.Pitch
import uk.co.mfrost.scorer.core.model.Step
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LayoutEngineTest {

    @Test
    fun `pitch to staff position`() {
        assertEquals(4f, LayoutEngine.yOf(Pitch(Step.E, 0, 4).diatonic, Clef.TREBLE))
        assertEquals(5f, LayoutEngine.yOf(Pitch(Step.C, 0, 4).diatonic, Clef.TREBLE))
        assertEquals(-1f, LayoutEngine.yOf(Pitch(Step.C, 0, 4).diatonic, Clef.BASS))
        assertEquals(2f, LayoutEngine.yOf(Pitch(Step.C, 0, 4).diatonic, Clef.ALTO))
    }

    @Test
    fun `key signature positions per clef`() {
        assertEquals(listOf(0f, 1.5f), LayoutEngine.keySignatureYs(KeySignature(2), Clef.TREBLE))
        assertEquals(listOf(1f, 2.5f), LayoutEngine.keySignatureYs(KeySignature(2), Clef.BASS))
        assertEquals(listOf(2f, 0.5f), LayoutEngine.keySignatureYs(KeySignature(-2), Clef.TREBLE))
        assertEquals(listOf(0.5f, 2f), LayoutEngine.keySignatureYs(KeySignature(2), Clef.ALTO))
    }

    @Test
    fun `spacing grows with duration`() {
        val e = LayoutEngine.spaceFor(Fraction.of(1, 8))
        val q = LayoutEngine.spaceFor(Fraction.of(1, 4))
        val h = LayoutEngine.spaceFor(Fraction.of(1, 2))
        assertTrue(e < q && q < h)
        assertEquals(3.5f, q, 0.01f)
    }

    @Test
    fun `wraps measures into systems that fit the width`() {
        val score = Edits.appendMeasures(TestScores.blank(measures = 4), 20)
        val narrow = LayoutEngine.layout(score, LayoutOptions(width = 60f))
        val wide = LayoutEngine.layout(score, LayoutOptions(width = 200f))
        assertTrue(narrow.systems.size > wide.systems.size)
        assertEquals(24, narrow.systems.sumOf { it.measures.size })
        for (system in narrow.systems.dropLast(1)) {
            assertTrue(system.measures.last().x1 <= 60f + 0.01f, "system overflows: ${system.measures.last().x1}")
            assertTrue(system.measures.last().x1 >= 58f, "system not justified: ${system.measures.last().x1}")
        }
        assertEquals(listOf(0), narrow.systems.map { it.firstMeasure }.take(1))
    }

    @Test
    fun `stacks staves of every part`() {
        val layout = LayoutEngine.layout(TestScores.twoParts(), LayoutOptions(width = 120f))
        val system = layout.systems.first()
        assertEquals(3, system.staves.size)
        val tops = system.staves.map { it.top }
        assertTrue(tops.zipWithNext().all { (a, b) -> b - a >= 9f })
        assertTrue(system.height > tops.last() + 4f)
        assertTrue(layout.header.prims.any { it is Prim.Text && it.text == "Test Piece" })
    }

    @Test
    fun `draws a notehead per note with tags`() {
        val score = TestScores.twoParts()
        val system = LayoutEngine.layout(score, LayoutOptions(width = 120f)).systems.first()
        val chordAddr = EventAddress(1, 0, 1, 1, 0)
        val heads = system.prims.filterIsInstance<Prim.Glyph>()
            .filter { it.tag?.address == chordAddr && it.char == Glyphs.NOTEHEAD_BLACK }
        assertEquals(3, heads.size)
        // Triplet "3" and beams are present.
        assertTrue(system.prims.any { it is Prim.Glyph && it.char == Glyphs.TUPLET_0 + 3 })
        assertTrue(system.prims.any { it is Prim.Beam })
    }

    @Test
    fun `hit testing finds notes and empty positions`() {
        val score = TestScores.twoParts()
        val system = LayoutEngine.layout(score, LayoutOptions(width = 120f)).systems.first()
        val flute = system.staves.first()
        val firstNote = system.hits.first { it.address == EventAddress(0, 0, 1, 1, 0) }
        val hit = assertNotNull(system.hitTest((firstNote.x0 + firstNote.x1) / 2, (firstNote.y0 + firstNote.y1) / 2))
        assertEquals(firstNote, hit.event)
        assertEquals(Pitch(Step.D, 0, 5).diatonic, hit.diatonic)

        // Tapping the bottom line of the flute staff in measure 2 means E4.
        val m2 = system.measures.first { it.index == 1 }
        val empty = assertNotNull(system.hitTest(m2.x1 - 0.5f, flute.top + 4f))
        assertEquals(1, empty.measure)
        assertEquals(Pitch(Step.E, 0, 4).diatonic, empty.diatonic)
    }

    @Test
    fun `stems flip around the middle line and chords get ledger lines`() {
        var score = TestScores.blank(measures = 1)
        val q = NoteDuration(DurationType.QUARTER)
        score = Edits.enterNote(score, InputPosition(0, 0, 1, 1, Fraction.ZERO), Pitch(Step.A, 0, 5), q)!!.score
        score = Edits.enterNote(score, InputPosition(0, 0, 1, 1, Fraction.of(1, 4)), Pitch(Step.E, 0, 4), q)!!.score
        val system = LayoutEngine.layout(score, LayoutOptions(width = 80f, showHeader = false)).systems.single()
        val top = system.staves.single().top
        val stems = system.prims.filterIsInstance<Prim.Line>().filter { it.tag != null && it.x1 == it.x2 }
        val high = stems.single { it.tag!!.address.event == 0 }
        val low = stems.single { it.tag!!.address.event == 1 }
        assertTrue(high.y2 > high.y1, "A5 stem should point down")
        assertTrue(low.y2 < low.y1, "E4 stem should point up")
        // A5 sits on the first ledger line above the staff.
        val ledgers = system.prims.filterIsInstance<Prim.Line>().filter { it.thickness == Glyphs.LEDGER_THICKNESS && it.y1 == it.y2 }
        assertEquals(listOf(top - 1f), ledgers.map { it.y1 })
    }
}
