package uk.co.mfrost.scorer.core.edit

import uk.co.mfrost.scorer.core.model.Attributes
import uk.co.mfrost.scorer.core.model.Barline
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.Part
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.TimeSignature

/** An instrument offered when creating a score. Programs are 0-based General MIDI. */
data class Instrument(
    val name: String,
    val abbreviation: String,
    val clefs: List<Clef>,
    val midiProgram: Int,
    val transposeChromatic: Int = 0,
)

object Templates {

    val INSTRUMENTS = listOf(
        Instrument("Piano", "Pno.", listOf(Clef.TREBLE, Clef.BASS), 0),
        Instrument("Voice", "Vo.", listOf(Clef.TREBLE), 52),
        Instrument("Soprano", "S.", listOf(Clef.TREBLE), 52),
        Instrument("Alto", "A.", listOf(Clef.TREBLE), 52),
        Instrument("Tenor", "T.", listOf(Clef.TREBLE_8VB), 52),
        Instrument("Bass", "B.", listOf(Clef.BASS), 52),
        Instrument("Flute", "Fl.", listOf(Clef.TREBLE), 73),
        Instrument("Oboe", "Ob.", listOf(Clef.TREBLE), 68),
        Instrument("Clarinet in B♭", "Cl.", listOf(Clef.TREBLE), 71, transposeChromatic = -2),
        Instrument("Bassoon", "Bsn.", listOf(Clef.BASS), 70),
        Instrument("Alto Saxophone", "A. Sax.", listOf(Clef.TREBLE), 65, transposeChromatic = -9),
        Instrument("Trumpet in B♭", "Tpt.", listOf(Clef.TREBLE), 56, transposeChromatic = -2),
        Instrument("Horn in F", "Hn.", listOf(Clef.TREBLE), 60, transposeChromatic = -7),
        Instrument("Trombone", "Tbn.", listOf(Clef.BASS), 57),
        Instrument("Tuba", "Tba.", listOf(Clef.BASS), 58),
        Instrument("Violin", "Vln.", listOf(Clef.TREBLE), 40),
        Instrument("Viola", "Vla.", listOf(Clef.ALTO), 41),
        Instrument("Cello", "Vc.", listOf(Clef.BASS), 42),
        Instrument("Double Bass", "Db.", listOf(Clef.BASS), 43, transposeChromatic = -12),
        Instrument("Guitar", "Gtr.", listOf(Clef.TREBLE_8VB), 24, transposeChromatic = -12),
        Instrument("Bass Guitar", "B. Gtr.", listOf(Clef.BASS), 33, transposeChromatic = -12),
        Instrument("Organ", "Org.", listOf(Clef.TREBLE, Clef.BASS), 19),
    )

    /**
     * A blank score of [measures] empty measures. Transposing instruments get
     * their written key (e.g. D major for a B♭ clarinet in a C major score).
     */
    fun newScore(
        title: String,
        composer: String,
        instruments: List<Instrument>,
        key: KeySignature,
        time: TimeSignature,
        tempo: Double,
        measures: Int,
    ): Score {
        val parts = instruments.mapIndexed { i, inst ->
            val skeleton = Part(
                id = "P${i + 1}",
                name = inst.name,
                abbreviation = inst.abbreviation,
                staves = inst.clefs.size,
                midiProgram = inst.midiProgram,
                transposeChromatic = inst.transposeChromatic,
                measures = emptyList(),
            )
            val writtenKey = transposeKey(key, -inst.transposeChromatic)
            val ms = List(measures.coerceAtLeast(1)) { Edits.emptyMeasure(skeleton, time) }.toMutableList()
            ms[0] = ms[0].copy(
                attributes = Attributes(writtenKey, time, inst.clefs.mapIndexed { s, c -> s + 1 to c }.toMap()),
                tempo = tempo,
            )
            ms[ms.lastIndex] = ms.last().copy(barline = Barline.FINAL)
            skeleton.copy(measures = ms.mapIndexed { n, m -> m.copy(number = "${n + 1}") })
        }
        return Score(title = title, composer = composer, parts = parts)
    }

    /** Moves a key signature by [semitones], choosing the enharmonic with fewer accidentals. */
    fun transposeKey(key: KeySignature, semitones: Int): KeySignature {
        if (semitones % 12 == 0) return key
        // Each semitone is 7 steps round the circle of fifths.
        var fifths = key.fifths + semitones * 7
        fifths = Math.floorMod(fifths + 6, 12) - 6 // into -6..5
        return key.copy(fifths = fifths)
    }
}
