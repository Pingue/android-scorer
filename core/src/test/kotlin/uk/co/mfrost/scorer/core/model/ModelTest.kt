package uk.co.mfrost.scorer.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelTest {

    @Test
    fun `fractions normalise and compare exactly`() {
        assertEquals(Fraction.of(1, 2), Fraction.of(2, 4))
        assertEquals(Fraction.of(1, 4), Fraction.of(1, 12) * 3)
        assertEquals(Fraction.of(-1, 3), Fraction.of(1, -3))
        assert(Fraction.of(1, 3) < Fraction.of(1, 2))
    }

    @Test
    fun `durations include dots and tuplets`() {
        assertEquals(Fraction.of(3, 8), NoteDuration(DurationType.QUARTER, dots = 1).length)
        assertEquals(Fraction.of(7, 16), NoteDuration(DurationType.QUARTER, dots = 2).length)
        assertEquals(Fraction.of(1, 12), NoteDuration(DurationType.EIGHTH, tuplet = Tuplet.TRIPLET).length)
    }

    @Test
    fun `decompose prefers dotted values`() {
        assertEquals(listOf(NoteDuration(DurationType.HALF, 1)), NoteDuration.decompose(Fraction.of(3, 4)))
        assertEquals(
            listOf(NoteDuration(DurationType.HALF), NoteDuration(DurationType.SIXTEENTH)),
            NoteDuration.decompose(Fraction.of(9, 16)),
        )
        assertNull(NoteDuration.decompose(Fraction.of(1, 12)))
        assertEquals(
            listOf(NoteDuration(DurationType.EIGHTH, tuplet = Tuplet.TRIPLET)),
            NoteDuration.decomposeAllowingTriplets(Fraction.of(1, 12)),
        )
    }

    @Test
    fun `pitch numbering`() {
        assertEquals(60, Pitch(Step.C, 0, 4).midi)
        assertEquals(61, Pitch(Step.C, 1, 4).midi)
        assertEquals(28, Pitch(Step.C, 0, 4).diatonic)
        assertEquals(Pitch(Step.B, 0, 3), Pitch.fromDiatonic(27))
        assertEquals(Pitch(Step.F, 1, 4), Pitch.fromMidi(66))
        assertEquals(Pitch(Step.G, -1, 4), Pitch.fromMidi(66, preferFlats = true))
    }

    @Test
    fun `clef top lines`() {
        assertEquals(Pitch(Step.F, 0, 5).diatonic, Clef.TREBLE.topLineDiatonic)
        assertEquals(Pitch(Step.A, 0, 3).diatonic, Clef.BASS.topLineDiatonic)
        assertEquals(Pitch(Step.G, 0, 4).diatonic, Clef.ALTO.topLineDiatonic)
        assertEquals(Pitch(Step.F, 0, 4).diatonic, Clef.TREBLE_8VB.topLineDiatonic)
    }

    @Test
    fun `key signatures alter the right steps`() {
        val d = KeySignature(2)
        assertEquals(1, d.alterFor(Step.F))
        assertEquals(1, d.alterFor(Step.C))
        assertEquals(0, d.alterFor(Step.G))
        val bFlat = KeySignature(-2)
        assertEquals(-1, bFlat.alterFor(Step.B))
        assertEquals(-1, bFlat.alterFor(Step.E))
        assertEquals(0, bFlat.alterFor(Step.A))
        assertEquals("D major", d.name)
        assertEquals("G minor", KeySignature(-2, minor = true).name)
    }

    @Test
    fun `accidentals follow key and carry through the measure`() {
        val q = NoteDuration(DurationType.QUARTER)
        fun n(step: Step, alter: Int, tie: Boolean = false) = Chord(listOf(Note(Pitch(step, alter, 5), tie)), q)
        val measure = Measure(
            "1",
            voices = listOf(Voice(1, 1, listOf(n(Step.F, 1), n(Step.F, 0), n(Step.F, 0, tie = true), n(Step.F, 0)))),
        )
        val shown = Accidentals.resolve(measure, 1, KeySignature(1))
        // F# is in the key; the natural needs a sign once; the tied-over note never shows one.
        assertEquals(mapOf(NoteKey(1, 1, 0) to 0), shown)
    }

    @Test
    fun `beams group eighths by beat and break at rests`() {
        val e = NoteDuration(DurationType.EIGHTH)
        val c = Chord(listOf(Note(Pitch(Step.C, 0, 5))), e)
        val voice = Voice(1, 1, listOf(c, c, c, Rest(e), c, c, c, c))
        val groups = Grouping.beams(voice, TimeSignature(4, 4))
        assertEquals(listOf(Grouping.Group(0, 1), Grouping.Group(4, 5), Grouping.Group(6, 7)), groups)
        val compound = Grouping.beams(Voice(1, 1, List(6) { c }), TimeSignature(6, 8))
        assertEquals(listOf(Grouping.Group(0, 2), Grouping.Group(3, 5)), compound)
    }

    @Test
    fun `hand beam marks override automatic grouping`() {
        val e = NoteDuration(DurationType.EIGHTH)
        fun c(mark: BeamMark?) = Chord(listOf(Note(Pitch(Step.C, 0, 5))), e, beam = mark)
        // Marked: first two flagged, last two beamed across the beat. Unmarked chords still auto-beam.
        val voice = Voice(1, 1, listOf(c(BeamMark.NONE), c(BeamMark.NONE), c(BeamMark.BEGIN), c(BeamMark.END), c(null), c(null)))
        assertEquals(listOf(Grouping.Group(2, 3), Grouping.Group(4, 5)), Grouping.beams(voice, TimeSignature(3, 4)))
    }

    @Test
    fun `redundant beam marks are dropped`() {
        val e = NoteDuration(DurationType.EIGHTH)
        fun c(mark: BeamMark?) = Chord(listOf(Note(Pitch(Step.C, 0, 5))), e, beam = mark)
        val time = TimeSignature(2, 4)
        val same = Voice(1, 1, listOf(c(BeamMark.BEGIN), c(BeamMark.END), c(BeamMark.BEGIN), c(BeamMark.END)))
        assertTrue(Grouping.withoutRedundantBeams(same, time).events.all { (it as Chord).beam == null })
        val hand = Voice(1, 1, listOf(c(BeamMark.NONE), c(BeamMark.NONE), c(BeamMark.BEGIN), c(BeamMark.END)))
        assertEquals(hand, Grouping.withoutRedundantBeams(hand, time))
    }

    @Test
    fun `secondary beams use hooks for lone sixteenths`() {
        val dottedEighth = Chord(listOf(Note(Pitch(Step.C, 0, 5))), NoteDuration(DurationType.EIGHTH, 1))
        val sixteenth = Chord(listOf(Note(Pitch(Step.C, 0, 5))), NoteDuration(DurationType.SIXTEENTH))
        val events = listOf(dottedEighth, sixteenth)
        val kinds = Grouping.beamKinds(events, Grouping.Group(0, 1))
        assertEquals(listOf(Grouping.BeamKind.BEGIN, null), kinds[0])
        assertEquals(listOf(Grouping.BeamKind.END, Grouping.BeamKind.BACKWARD_HOOK), kinds[1])
    }

    @Test
    fun `tuplet groups close after normal notes worth`() {
        val t = NoteDuration(DurationType.EIGHTH, tuplet = Tuplet.TRIPLET)
        val tq = NoteDuration(DurationType.QUARTER, tuplet = Tuplet.TRIPLET)
        val c = Chord(listOf(Note(Pitch(Step.C, 0, 5))), t)
        val voice = Voice(1, 1, listOf(c, c, c, Chord(c.notes, tq), c, Rest(NoteDuration.QUARTER)))
        assertEquals(
            listOf(Grouping.TupletGroup(0, 2, Tuplet.TRIPLET), Grouping.TupletGroup(3, 4, Tuplet.TRIPLET)),
            Grouping.tuplets(voice),
        )
    }
}
