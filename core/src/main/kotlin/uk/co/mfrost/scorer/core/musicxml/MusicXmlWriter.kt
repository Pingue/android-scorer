package uk.co.mfrost.scorer.core.musicxml

import uk.co.mfrost.scorer.core.model.Accidentals
import uk.co.mfrost.scorer.core.model.Attributes
import uk.co.mfrost.scorer.core.model.Barline
import uk.co.mfrost.scorer.core.model.Chord
import uk.co.mfrost.scorer.core.model.Clef
import uk.co.mfrost.scorer.core.model.ClefSign
import uk.co.mfrost.scorer.core.model.Direction
import uk.co.mfrost.scorer.core.model.DirectionContent
import uk.co.mfrost.scorer.core.model.Fraction
import uk.co.mfrost.scorer.core.model.Grouping
import uk.co.mfrost.scorer.core.model.Measure
import uk.co.mfrost.scorer.core.model.Note
import uk.co.mfrost.scorer.core.model.NoteKey
import uk.co.mfrost.scorer.core.model.Part
import uk.co.mfrost.scorer.core.model.Placement
import uk.co.mfrost.scorer.core.model.Rest
import uk.co.mfrost.scorer.core.model.Score
import uk.co.mfrost.scorer.core.model.StemDirection
import uk.co.mfrost.scorer.core.model.TimeSignature
import uk.co.mfrost.scorer.core.model.TimeSymbol
import uk.co.mfrost.scorer.core.model.Voice

/**
 * Writes a [Score] as uncompressed MusicXML 4.0 (`score-partwise`), the
 * format the app stores and syncs. Beams, accidentals and tuplet brackets
 * are written out explicitly so other notation programs show the same thing
 * this app does.
 */
object MusicXmlWriter {

    const val SOFTWARE = "Scorer"

    fun write(score: Score): String {
        val divisions = divisionsFor(score)
        val x = Xml()
        x.raw("""<?xml version="1.0" encoding="UTF-8" standalone="no"?>""")
        x.raw("""<!DOCTYPE score-partwise PUBLIC "-//Recordare//DTD MusicXML 4.0 Partwise//EN" "http://www.musicxml.org/dtds/partwise.dtd">""")
        x.open("score-partwise", "version" to "4.0")
        if (score.title.isNotBlank()) {
            x.open("work")
            x.leaf("work-title", score.title)
            x.close()
        }
        x.open("identification")
        if (score.composer.isNotBlank()) x.leaf("creator", score.composer, "type" to "composer")
        x.open("encoding")
        x.leaf("software", SOFTWARE)
        x.close()
        x.close()

        x.open("part-list")
        score.parts.forEachIndexed { i, part -> writeScorePart(x, part, i) }
        x.close()

        score.parts.forEach { part -> writePart(x, score, part, divisions) }
        x.close()
        return x.toString()
    }

    /** Smallest divisions-per-quarter that makes every event's duration a whole number. */
    private fun divisionsFor(score: Score): Long {
        var d = 1L
        for (part in score.parts) for (m in part.measures) for (v in m.voices) for (e in v.events) {
            d = Fraction.lcm(d, (e.length * 4).den)
        }
        return d
    }

    private fun writeScorePart(x: Xml, part: Part, index: Int) {
        val id = part.id
        x.open("score-part", "id" to id)
        x.leaf("part-name", part.name)
        if (part.abbreviation.isNotBlank()) x.leaf("part-abbreviation", part.abbreviation)
        x.open("score-instrument", "id" to "$id-I1")
        x.leaf("instrument-name", part.name)
        x.close()
        x.open("midi-instrument", "id" to "$id-I1")
        x.leaf("midi-channel", "${midiChannelFor(index) + 1}")
        x.leaf("midi-program", "${part.midiProgram + 1}")
        x.close()
        x.close()
    }

    /** Skips channel 10 (index 9), which General MIDI reserves for percussion. */
    fun midiChannelFor(partIndex: Int): Int = (if (partIndex >= 9) partIndex + 1 else partIndex) % 16

    private fun writePart(x: Xml, score: Score, part: Part, divisions: Long) {
        x.open("part", "id" to part.id)
        var tiedIn: Map<Int, Set<Int>> = emptyMap()
        part.measures.forEachIndexed { mi, measure ->
            val attrs = if (mi == 0) {
                // The first measure always states the full context.
                val ctx = part.contextAt(0)
                Attributes(ctx.key, ctx.time, ctx.clefs).merge(measure.attributes)
            } else {
                measure.attributes
            }
            val measureAttrs = mutableListOf("number" to measure.number)
            if (measure.implicit) measureAttrs += "implicit" to "yes"
            x.open("measure", *measureAttrs.toTypedArray())
            if (mi == 0 || (attrs != null && !attrs.isEmpty)) {
                writeAttributes(x, attrs ?: Attributes(), part, divisions, first = mi == 0)
            }
            // Only tempos the score sets are written; playback falls back to the default.
            if (measure.tempo != null && score.parts.first() === part) writeTempo(x, measure.tempo)
            for (d in measure.directions) writeDirection(x, d, part, divisions)

            val ctx = part.contextAt(mi)
            val accidentals = (1..part.staves).associateWith { s ->
                Accidentals.resolve(measure, s, ctx.key, tiedIn)
            }
            val voices = measure.voices.sortedWith(compareBy({ it.staff }, { it.number }))
            var position = Fraction.ZERO
            voices.forEach { voice ->
                if (position.isPositive) {
                    x.open("backup")
                    x.leaf("duration", "${toDivisions(position, divisions)}")
                    x.close()
                }
                position = writeVoice(x, part, voice, measure, ctx.time, divisions, accidentals[voice.staff].orEmpty(), tiedIn[voice.number].orEmpty())
            }
            when (measure.barline) {
                Barline.FINAL -> writeBarline(x, "light-heavy")
                Barline.DOUBLE -> writeBarline(x, "light-light")
                Barline.REGULAR -> Unit
            }
            x.close()
            tiedIn = Accidentals.tiesOut(measure)
        }
        x.close()
    }

    private fun writeBarline(x: Xml, style: String) {
        x.open("barline", "location" to "right")
        x.leaf("bar-style", style)
        x.close()
    }

    private fun writeTempo(x: Xml, bpm: Double) {
        val text = if (bpm == Math.floor(bpm)) "${bpm.toInt()}" else "$bpm"
        x.open("direction", "placement" to "above")
        x.open("direction-type")
        x.open("metronome")
        x.leaf("beat-unit", "quarter")
        x.leaf("per-minute", text)
        x.close()
        x.close()
        x.empty("sound", "tempo" to text)
        x.close()
    }

    /** Written at the start of the measure, so [Direction.offset] becomes the `<offset>`. */
    private fun writeDirection(x: Xml, d: Direction, part: Part, divisions: Long) {
        x.open("direction", "placement" to if (d.placement == Placement.ABOVE) "above" else "below")
        x.open("direction-type")
        when (val c = d.content) {
            is DirectionContent.Dynamic -> {
                x.open("dynamics")
                if (c.marking in STANDARD_DYNAMICS) x.empty(c.marking)
                else x.leaf("other-dynamics", c.marking)
                x.close()
            }
            is DirectionContent.Words -> {
                val attrs = mutableListOf<Pair<String, String>>()
                if (c.bold) attrs += "font-weight" to "bold"
                if (c.italic) attrs += "font-style" to "italic"
                x.leaf("words", c.text, *attrs.toTypedArray())
            }
        }
        x.close()
        if (d.offset.isPositive) x.leaf("offset", "${toDivisions(d.offset, divisions)}")
        if (part.staves > 1) x.leaf("staff", "${d.staff}")
        x.close()
    }

    private fun writeAttributes(x: Xml, a: Attributes, part: Part, divisions: Long, first: Boolean) {
        x.open("attributes")
        if (first) x.leaf("divisions", "$divisions")
        a.key?.let {
            x.open("key")
            x.leaf("fifths", "${it.fifths}")
            x.leaf("mode", if (it.minor) "minor" else "major")
            x.close()
        }
        a.time?.let {
            val symbol = when (it.symbol) {
                TimeSymbol.COMMON -> arrayOf("symbol" to "common")
                TimeSymbol.CUT -> arrayOf("symbol" to "cut")
                TimeSymbol.NORMAL -> emptyArray()
            }
            x.open("time", *symbol)
            x.leaf("beats", "${it.beats}")
            x.leaf("beat-type", "${it.beatType}")
            x.close()
        }
        if (first && part.staves > 1) x.leaf("staves", "${part.staves}")
        for ((staff, clef) in a.clefs.toSortedMap()) writeClef(x, staff, clef, part.staves > 1)
        if (first && part.transposeChromatic != 0) {
            x.open("transpose")
            x.leaf("diatonic", "${diatonicFor(part.transposeChromatic)}")
            x.leaf("chromatic", "${part.transposeChromatic}")
            x.close()
        }
        x.close()
    }

    /** Diatonic steps matching a chromatic transposition, for the common cases (e.g. -2 → -1, -9 → -5). */
    private fun diatonicFor(chromatic: Int): Int {
        val steps = intArrayOf(0, 1, 1, 2, 2, 3, 3, 4, 5, 5, 6, 6)
        val octaves = Math.floorDiv(chromatic, 12)
        return octaves * 7 + steps[Math.floorMod(chromatic, 12)]
    }

    private fun writeClef(x: Xml, staff: Int, clef: Clef, numbered: Boolean) {
        if (numbered) x.open("clef", "number" to "$staff") else x.open("clef")
        x.leaf(
            "sign",
            when (clef.sign) {
                ClefSign.G -> "G"
                ClefSign.F -> "F"
                ClefSign.C -> "C"
                ClefSign.PERCUSSION -> "percussion"
            },
        )
        if (clef.sign != ClefSign.PERCUSSION) x.leaf("line", "${clef.line}")
        if (clef.octaveChange != 0) x.leaf("clef-octave-change", "${clef.octaveChange}")
        x.close()
    }

    private fun writeVoice(
        x: Xml,
        part: Part,
        voice: Voice,
        measure: Measure,
        time: TimeSignature,
        divisions: Long,
        accidentals: Map<NoteKey, Int>,
        tiedIn: Set<Int>,
    ): Fraction {
        val beamKinds = HashMap<Int, List<Grouping.BeamKind?>>()
        Grouping.beams(voice, time).forEach { beamKinds.putAll(Grouping.beamKinds(voice.events, it)) }
        val tupletStarts = HashMap<Int, Grouping.TupletGroup>()
        val tupletStops = HashSet<Int>()
        Grouping.tuplets(voice).forEach {
            tupletStarts[it.first] = it
            tupletStops += it.last
        }

        var tiedFromPrevious = tiedIn
        voice.events.forEachIndexed { ei, event ->
            val notes: List<Note?> = if (event is Chord) event.notes else listOf(null)
            notes.forEachIndexed { ni, note ->
                val tieStop = note != null && note.pitch.midi in tiedFromPrevious
                x.open("note", *(if (event is Rest && event.hidden) arrayOf("print-object" to "no") else emptyArray()))
                if (ni > 0) x.empty("chord")
                if (note == null) {
                    if (event is Rest && event.measureLength != null) x.empty("rest", "measure" to "yes") else x.empty("rest")
                } else {
                    x.open("pitch")
                    x.leaf("step", note.pitch.step.name)
                    if (note.pitch.alter != 0) x.leaf("alter", "${note.pitch.alter}")
                    x.leaf("octave", "${note.pitch.octave}")
                    x.close()
                }
                x.leaf("duration", "${toDivisions(event.length, divisions)}")
                if (tieStop) x.empty("tie", "type" to "stop")
                if (note?.tieStart == true) x.empty("tie", "type" to "start")
                x.leaf("voice", "${voice.number}")
                if (!(event is Rest && event.measureLength != null)) {
                    x.leaf("type", event.duration.type.musicXml)
                    repeat(event.duration.dots) { x.empty("dot") }
                }
                if (note != null) {
                    accidentals[NoteKey(voice.number, ei, ni)]?.let {
                        x.leaf("accidental", accidentalName(it))
                    }
                }
                event.duration.tuplet?.let {
                    x.open("time-modification")
                    x.leaf("actual-notes", "${it.actual}")
                    x.leaf("normal-notes", "${it.normal}")
                    x.close()
                }
                (event as? Chord)?.stem?.let { x.leaf("stem", if (it == StemDirection.UP) "up" else "down") }
                if (part.staves > 1) x.leaf("staff", "${voice.staff}")
                if (ni == 0) {
                    beamKinds[ei]?.forEachIndexed { level, kind ->
                        if (kind != null) x.leaf("beam", kind.musicXml, "number" to "${level + 1}")
                    }
                }
                writeNotations(x, note, tieStop, ni == 0 && ei in tupletStarts, ni == 0 && ei in tupletStops)
                if (ni == 0 && event is Chord) {
                    for (l in event.lyrics) {
                        x.open("lyric", "number" to "${l.number}")
                        x.leaf("syllabic", l.syllabic.musicXml)
                        x.leaf("text", l.text)
                        if (l.extend) x.empty("extend")
                        x.close()
                    }
                }
                x.close()
            }
            tiedFromPrevious = if (event is Chord) event.notes.filter { it.tieStart }.map { it.pitch.midi }.toSet() else emptySet()
        }
        // Keep the measure's voice length consistent even if this voice is short.
        val missing = measure.length(time) - voice.length
        if (missing.isPositive && voice.events.isNotEmpty()) {
            x.open("forward")
            x.leaf("duration", "${toDivisions(missing, divisions)}")
            x.close()
            return voice.length + missing
        }
        return voice.length
    }

    private fun writeNotations(x: Xml, note: Note?, tieStop: Boolean, tupletStart: Boolean, tupletStop: Boolean) {
        val tieStart = note?.tieStart == true
        if (!tieStop && !tieStart && !tupletStart && !tupletStop) return
        x.open("notations")
        if (tieStop) x.empty("tied", "type" to "stop")
        if (tieStart) x.empty("tied", "type" to "start")
        if (tupletStart) x.empty("tuplet", "type" to "start", "bracket" to "yes")
        if (tupletStop) x.empty("tuplet", "type" to "stop")
        x.close()
    }

    private fun accidentalName(alter: Int) = when (alter) {
        -2 -> "flat-flat"
        -1 -> "flat"
        1 -> "sharp"
        2 -> "double-sharp"
        else -> "natural"
    }

    /** The dynamics MusicXML has an element for; anything else is written as `<other-dynamics>`. */
    private val STANDARD_DYNAMICS = setOf(
        "p", "pp", "ppp", "pppp", "ppppp", "pppppp", "f", "ff", "fff", "ffff", "fffff", "ffffff",
        "mp", "mf", "sf", "sfp", "sfpp", "fp", "rf", "rfz", "sfz", "sffz", "fz", "n", "pf", "sfzp",
    )

    private fun toDivisions(length: Fraction, divisions: Long): Long {
        val f = length * 4 * Fraction.of(divisions, 1)
        return f.num / f.den
    }

    /** Minimal pretty-printing XML builder; escapes text and attribute values. */
    private class Xml {
        private val sb = StringBuilder()
        private val stack = ArrayDeque<String>()

        fun raw(s: String) {
            sb.append(s).append('\n')
        }

        fun open(tag: String, vararg attrs: Pair<String, String>) {
            indent()
            sb.append('<').append(tag).appendAttrs(attrs).append(">\n")
            stack.addLast(tag)
        }

        fun close() {
            val tag = stack.removeLast()
            indent()
            sb.append("</").append(tag).append(">\n")
        }

        fun leaf(tag: String, text: String, vararg attrs: Pair<String, String>) {
            indent()
            sb.append('<').append(tag).appendAttrs(attrs).append('>')
                .append(escape(text)).append("</").append(tag).append(">\n")
        }

        fun empty(tag: String, vararg attrs: Pair<String, String>) {
            indent()
            sb.append('<').append(tag).appendAttrs(attrs).append("/>\n")
        }

        private fun indent() {
            repeat(stack.size) { sb.append("  ") }
        }

        private fun StringBuilder.appendAttrs(attrs: Array<out Pair<String, String>>): StringBuilder {
            for ((k, v) in attrs) append(' ').append(k).append("=\"").append(escape(v)).append('"')
            return this
        }

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        override fun toString() = sb.toString()
    }
}
