package uk.co.mfrost.scorer.core

import uk.co.mfrost.scorer.core.edit.Templates
import uk.co.mfrost.scorer.core.model.KeySignature
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.musicxml.MusicXmlReader

object TestScores {
    fun resource(name: String): ByteArray =
        requireNotNull(TestScores::class.java.getResourceAsStream("/$name")) { "missing test resource $name" }.readBytes()

    fun twoParts(): Score = MusicXmlReader.read(resource("two-parts.musicxml"))

    /** One voice with lyrics, dynamics, words and hand-made beams (only the last two notes of measure 1 are beamed). */
    fun song(): Score = MusicXmlReader.read(resource("song.musicxml"))

    fun blank(
        measures: Int = 4,
        time: TimeSignature = TimeSignature(4, 4),
        key: KeySignature = KeySignature(0),
        instrument: String = "Flute",
    ): Score = Templates.newScore(
        title = "Blank",
        composer = "",
        instruments = listOf(Templates.INSTRUMENTS.first { it.name == instrument }),
        key = key,
        time = time,
        tempo = 120.0,
        measures = measures,
    )
}
