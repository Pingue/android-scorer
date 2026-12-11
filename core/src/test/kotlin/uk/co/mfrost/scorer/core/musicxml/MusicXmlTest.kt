package uk.co.mfrost.scorer.core.musicxml

import uk.co.mfrost.scorer.core.TestScores
import uk.co.mfrost.scorer.core.model.Barline
import uk.co.mfrost.scorer.core.model.BeamMark
import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.Direction
import uk.co.mfrost.scorer.core.model.DirectionContent
import uk.co.mfrost.scorer.core.model.DurationType
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.Grouping
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.Lyric
import uk.co.mfrost.scorer.core.model.NoteDuration
import uk.co.mfrost.scorer.core.model.Pitch
import uk.co.mfrost.scorer.core.model.Placement
import uk.co.mfrost.scorer.core.model.Rest
import uk.co.mfrost.scorer.core.model.StemDirection
import uk.co.mfrost.scorer.core.model.Step
import uk.co.mfrost.scorer.core.model.Syllabic
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.model.Tuplet
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MusicXmlTest {

    @Test
    fun `reads header and part list`() {
        val score = TestScores.twoParts()
        assertEquals("Test Piece", score.title)
        assertEquals("A. Composer", score.composer)
        assertEquals(listOf("Flute", "Piano"), score.parts.map { it.name })
        assertEquals(73, score.parts[0].midiProgram)
        assertEquals(2, score.parts[1].staves)
        assertEquals(2, score.measureCount)
        assertEquals(96.0, score.tempoAt(1))
    }

    @Test
    fun `reads attributes`() {
        val piano = TestScores.twoParts().parts[1]
        val ctx = piano.contextAt(1)
        assertEquals(KeySignature(2), ctx.key)
        assertEquals(TimeSignature(3, 4), ctx.time)
        assertEquals(Clef.TREBLE, ctx.clef(1))
        assertEquals(Clef.BASS, ctx.clef(2))
    }

    @Test
    fun `reads notes chords ties and tuplets`() {
        val score = TestScores.twoParts()
        val flute = score.parts[0].measures[0].voices.single()
        assertEquals(4, flute.events.size)
        val last = flute.events.last() as Chord
        assertTrue(last.notes.single().tieStart)
        assertEquals(Pitch(Step.F, 1, 5), (flute.events[1] as Chord).notes.single().pitch)

        val rh = score.parts[1].measures[0].voice(1, 1)!!
        val chord = rh.events[0] as Chord
        assertEquals(listOf(Step.D, Step.F, Step.A), chord.notes.map { it.pitch.step })
        assertEquals(Tuplet.TRIPLET, rh.events[1].duration.tuplet)
        assertEquals(Fraction.of(3, 4), rh.length)

        val lh = score.parts[1].measures[0].voice(2, 5)!!
        assertEquals(NoteDuration(DurationType.HALF, 1), lh.events.single().duration)
    }

    @Test
    fun `forward becomes hidden rest and measure rests are recognised`() {
        val m2 = TestScores.twoParts().parts[1].measures[1]
        val rest = m2.voice(1, 1)!!.events.single() as Rest
        assertEquals(Fraction.of(3, 4), rest.measureLength)
        val lh = m2.voice(2, 5)!!
        assertTrue((lh.events[0] as Rest).hidden)
        assertEquals(Fraction.of(3, 4), lh.length)
        assertEquals(Barline.FINAL, m2.barline)
    }

    @Test
    fun `round trip preserves the model`() {
        val original = TestScores.twoParts()
        val written = MusicXmlWriter.write(original)
        val reread = MusicXmlReader.read(written.toByteArray())
        assertEquals(original, reread)
        // And writing again is stable.
        assertEquals(written, MusicXmlWriter.write(reread))
    }

    @Test
    fun `reads lyrics dynamics words stems and hand beams`() {
        val song = TestScores.song()
        assertEquals("", song.title)
        val m1 = song.parts[0].measures[0]
        val voice = m1.voices.single()
        val chords = voice.events.map { it as Chord }
        assertEquals(listOf("Hel", "lo", "my", "dar", "ling"), chords.map { it.lyrics.single().text })
        assertEquals(Syllabic.BEGIN, chords[0].lyrics.single().syllabic)
        assertTrue(chords.all { it.stem == StemDirection.UP })
        assertEquals(listOf(BeamMark.NONE, BeamMark.NONE, BeamMark.NONE, BeamMark.BEGIN, BeamMark.END), chords.map { it.beam })
        assertEquals(listOf(Grouping.Group(3, 4)), Grouping.beams(voice, TimeSignature(2, 4)))
        assertEquals(
            listOf(
                Direction(Fraction.ZERO, 1, Placement.ABOVE, DirectionContent.Words("Slowly, softly.", bold = true)),
                Direction(Fraction.ZERO, 1, Placement.ABOVE, DirectionContent.Dynamic("p")),
            ),
            m1.directions,
        )

        val m2 = song.parts[0].measures[1]
        assertEquals(Lyric("home", extend = true), (m2.voices.single().events.single() as Chord).lyrics.single())
        // Read after the half note, with an <offset> pulling it back to beat 2.
        assertEquals(listOf(Direction(Fraction.of(1, 4), 1, Placement.BELOW, DirectionContent.Dynamic("mf"))), m2.directions)
        assertEquals(null, m2.tempo)
    }

    @Test
    fun `round trip keeps lyrics directions and hand beams`() {
        val original = TestScores.song()
        val written = MusicXmlWriter.write(original)
        assertEquals(original, MusicXmlReader.read(written.toByteArray()))
        assertTrue("<metronome>" !in written, "no tempo unless the score sets one")
        assertTrue("<work>" !in written, "no title unless the score has one")
    }

    @Test
    fun `beams matching automatic beaming are not kept as marks`() {
        val reread = MusicXmlReader.read(MusicXmlWriter.write(TestScores.twoParts()).toByteArray())
        val chords = reread.parts.flatMap { p -> p.measures.flatMap { m -> m.voices.flatMap { it.events } } }.filterIsInstance<Chord>()
        assertTrue(chords.all { it.beam == null })
    }

    @Test
    fun `writer emits beams accidentals and tuplet brackets`() {
        val xml = MusicXmlWriter.write(TestScores.twoParts())
        assertTrue("<beam number=\"1\">begin</beam>" in xml)
        assertTrue("<tuplet type=\"start\" bracket=\"yes\"/>" in xml)
        // Every altered note in the fixture is in the key (D major), so none print an accidental.
        assertTrue("<accidental>" !in xml)
        assertTrue("<rest measure=\"yes\"/>" in xml)
        assertTrue("<tie type=\"stop\"/>" in xml)
    }

    @Test
    fun `reads compressed mxl`() {
        val xml = TestScores.resource("two-parts.musicxml")
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("META-INF/container.xml"))
                zip.write(
                    """<?xml version="1.0"?><container><rootfiles><rootfile full-path="score/piece.xml" media-type="application/vnd.recordare.musicxml+xml"/></rootfiles></container>"""
                        .toByteArray(),
                )
                zip.putNextEntry(ZipEntry("score/piece.xml"))
                zip.write(xml)
            }
        }.toByteArray()
        assertEquals(TestScores.twoParts(), MusicXmlReader.read(bytes))
    }

    @Test
    fun `rejects non musicxml`() {
        assertFailsWith<MusicXmlException> { MusicXmlReader.read("<html/>".toByteArray()) }
        assertFailsWith<MusicXmlException> { MusicXmlReader.read("not xml".toByteArray()) }
    }

    @Test
    fun `does not resolve external entities`() {
        val xml = """<?xml version="1.0"?>
            <!DOCTYPE score-partwise [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <score-partwise><work><work-title>&xxe;</work-title></work>
            <part-list><score-part id="P1"><part-name>X</part-name></score-part></part-list>
            <part id="P1"><measure number="1"/></part></score-partwise>"""
        val score = MusicXmlReader.read(xml.toByteArray())
        assertTrue("root:" !in score.title)
    }
}
