package uk.co.mfrost.scorer.core.edit

import uk.co.mfrost.scorer.core.TestScores
import uk.co.mfrost.scorer.core.model.Barline
import uk.co.mfrost.scorer.core.model.BeamMark
import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.DurationType
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.NoteDuration
import uk.co.mfrost.scorer.core.model.Pitch
import uk.co.mfrost.scorer.core.model.Rest
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.Step
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.model.Tuplet
import uk.co.mfrost.scorer.core.model.sum
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditsTest {

    private val q = NoteDuration(DurationType.QUARTER)
    private val h = NoteDuration(DurationType.HALF)
    private val e = NoteDuration(DurationType.EIGHTH)
    private val c5 = Pitch(Step.C, 0, 5)

    private fun at(measure: Int, onset: Fraction = Fraction.ZERO) = InputPosition(0, measure, 1, 1, onset)

    private fun Score.events(measure: Int) = parts[0].measures[measure].voice(1, 1)!!.events

    private fun Score.assertMeasuresFull() {
        for (part in parts) part.measures.forEachIndexed { i, m ->
            val len = m.length(part.contextAt(i).time)
            for (v in m.voices) assertEquals(len, v.events.map { it.length }.sum(), "measure $i voice ${v.number}")
        }
    }

    @Test
    fun `entering a quarter into an empty measure leaves beat aligned rests`() {
        val r = Edits.enterNote(TestScores.blank(), at(0), c5, q)!!
        val events = r.score.events(0)
        assertEquals(listOf(q, q, h), events.map { it.duration })
        assertTrue(events[0] is Chord && events[1] is Rest && events[2] is Rest)
        assertEquals(at(0, Fraction.of(1, 4)), r.cursor)
        assertEquals(EventAddress(0, 0, 1, 1, 0), r.selection)
        r.score.assertMeasuresFull()
    }

    @Test
    fun `entering over a longer note shortens it with a tie and fills the rest`() {
        var s = Edits.enterNote(TestScores.blank(), at(0), c5, NoteDuration(DurationType.WHOLE))!!.score
        s = Edits.enterNote(s, at(0, Fraction.of(1, 4)), Pitch(Step.D, 0, 5), q)!!.score
        val events = s.events(0)
        assertEquals(c5, (events[0] as Chord).notes.single().pitch)
        assertEquals(q, events[0].duration)
        assertEquals(Pitch(Step.D, 0, 5), (events[1] as Chord).notes.single().pitch)
        assertTrue(events.drop(2).all { it is Rest })
        s.assertMeasuresFull()
    }

    @Test
    fun `notes that cross the barline are shortened and the cursor moves on`() {
        val r = Edits.enterNote(TestScores.blank(), at(0, Fraction.of(3, 4)), c5, h)!!
        assertEquals(q, r.score.events(0).last().duration)
        assertEquals(at(1), r.cursor)
    }

    @Test
    fun `entering past the last measure appends one`() {
        val blank = TestScores.blank(measures = 1)
        val r = Edits.enterNote(blank, at(0), c5, NoteDuration(DurationType.WHOLE))!!
        assertEquals(2, r.score.measureCount)
        assertEquals(at(1), r.cursor)
        assertEquals(Barline.FINAL, r.score.parts[0].measures[1].barline)
        assertEquals(Barline.REGULAR, r.score.parts[0].measures[0].barline)
    }

    @Test
    fun `triplet entry creates a full group, later entries fill it`() {
        val t = NoteDuration(DurationType.EIGHTH, tuplet = Tuplet.TRIPLET)
        var r = Edits.enterNote(TestScores.blank(), at(0), c5, t)!!
        assertEquals(List(3) { t } + listOf(q, h), r.score.events(0).map { it.duration })
        r = Edits.enterNote(r.score, r.cursor!!, Pitch(Step.D, 0, 5), t)!!
        val events = r.score.events(0)
        assertTrue(events[1] is Chord && events[2] is Rest)
        r.score.assertMeasuresFull()
    }

    @Test
    fun `delete turns a note into a rest or removes one chord note`() {
        var s = Edits.enterNote(TestScores.blank(), at(0), c5, q)!!.score
        val addr = EventAddress(0, 0, 1, 1, 0)
        s = Edits.addToChord(s, addr, Pitch(Step.E, 0, 5))!!.score
        assertEquals(2, (s.eventAt(addr) as Chord).notes.size)
        s = Edits.delete(s, addr, noteIndex = 1)!!.score
        assertEquals(1, (s.eventAt(addr) as Chord).notes.size)
        s = Edits.delete(s, addr)!!.score
        assertTrue(s.eventAt(addr) is Rest)
        assertNull(Edits.delete(s, addr))
    }

    @Test
    fun `changing duration overwrites or refills`() {
        var s = Edits.enterNote(TestScores.blank(), at(0), c5, q)!!.score
        val addr = EventAddress(0, 0, 1, 1, 0)
        s = Edits.setDuration(s, addr, h)!!.score
        assertEquals(listOf(h, h), s.events(0).map { it.duration })
        s = Edits.setDuration(s, addr, e)!!.score
        assertEquals(e, s.events(0)[0].duration)
        s.assertMeasuresFull()
        s = Edits.toggleDot(s, addr)!!.score
        assertEquals(NoteDuration(DurationType.EIGHTH, 1), s.events(0)[0].duration)
        s.assertMeasuresFull()
    }

    @Test
    fun `transpose by step stays in key, by semitone respells`() {
        val key = TestScores.blank(key = KeySignature(1))
        var s = Edits.enterNote(key, at(0), Pitch(Step.E, 0, 5), q)!!.score
        val addr = EventAddress(0, 0, 1, 1, 0)
        s = Edits.transpose(s, addr, 1)!!.score
        assertEquals(Pitch(Step.F, 1, 5), (s.eventAt(addr) as Chord).notes.single().pitch)
        s = Edits.transpose(s, addr, -1, chromatic = true)!!.score
        assertEquals(Pitch(Step.F, 0, 5), (s.eventAt(addr) as Chord).notes.single().pitch)
        s = Edits.setAlter(s, addr, -1)!!.score
        assertEquals(Pitch(Step.F, -1, 5), (s.eventAt(addr) as Chord).notes.single().pitch)
    }

    @Test
    fun `insert and delete measures keep attributes`() {
        var s = TestScores.blank(measures = 3)
        s = Edits.insertMeasures(s, 0, 2)
        assertEquals(5, s.measureCount)
        assertEquals((1..5).map { "$it" }, s.parts[0].measures.map { it.number })
        // The new first measures don't carry the original first measure's attributes,
        // but deleting them hands those attributes back.
        val deleted = assertNotNull(Edits.deleteMeasures(s, 2, 2))
        assertEquals(4, deleted.measureCount)
        assertEquals(TimeSignature(4, 4), deleted.parts[0].measures[2].attributes?.time)
        assertNull(Edits.deleteMeasures(s, 0, 4))
    }

    @Test
    fun `changing time signature refits following measures`() {
        var s = Edits.enterNote(TestScores.blank(), at(0), c5, NoteDuration(DurationType.WHOLE))!!.score
        s = Edits.setTime(s, 0, TimeSignature(3, 4))
        s.assertMeasuresFull()
        assertEquals(NoteDuration(DurationType.HALF, 1), s.events(0).single().duration)
        assertEquals(Fraction.of(3, 4), (s.events(1).single() as Rest).measureLength)
    }

    @Test
    fun `history undoes and redoes`() {
        val h = History(1)
        h.push(2)
        h.push(3)
        assertEquals(2, h.undo())
        assertEquals(1, h.undo())
        assertNull(h.undo())
        assertEquals(2, h.redo())
        h.push(9)
        assertNull(h.redo())
        assertEquals(9, h.current)
    }

    @Test
    fun `templates transpose keys for transposing instruments`() {
        val clarinet = Templates.INSTRUMENTS.first { it.name.startsWith("Clarinet") }
        val s = Templates.newScore("t", "", listOf(clarinet), KeySignature(0), TimeSignature(4, 4), 100.0, 2)
        assertEquals(KeySignature(2), s.parts[0].contextAt(0).key)
        assertEquals(KeySignature(-1), Templates.transposeKey(KeySignature(0), 5))
        assertEquals(100.0, s.tempoAt(1))
    }

    @Test
    fun `changing a rhythm drops hand beams in that voice`() {
        val song = TestScores.song()
        assertEquals(BeamMark.BEGIN, (song.eventAt(EventAddress(0, 0, 1, 1, 3)) as Chord).beam)
        // Pitch changes keep the marks; rhythm changes return the voice to automatic beaming.
        val transposed = Edits.transpose(song, EventAddress(0, 0, 1, 1, 0), 1)!!.score
        assertEquals(BeamMark.BEGIN, (transposed.eventAt(EventAddress(0, 0, 1, 1, 3)) as Chord).beam)
        val edited = Edits.toggleDot(song, EventAddress(0, 0, 1, 1, 2))!!.score
        val chords = edited.parts[0].measures[0].voices.single().events.filterIsInstance<Chord>()
        assertTrue(chords.all { it.beam == null })
        assertEquals("Hel", chords.first().lyrics.single().text)
    }
}
